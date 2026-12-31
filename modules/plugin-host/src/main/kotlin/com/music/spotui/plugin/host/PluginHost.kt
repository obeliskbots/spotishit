/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.plugin.host

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.bundle.BundleDiscoverySource
import com.music.spotui.plugin.host.bundle.BundleRepository
import com.music.spotui.plugin.host.bundle.CompositePluginDiscoverySource
import com.music.spotui.plugin.host.bundle.CompositePluginServiceConnector
import com.music.spotui.plugin.host.bundle.ExtensionSlotManager
import com.music.spotui.plugin.host.bundle.ListenerSites
import com.music.spotui.plugin.host.callback.MediaCacheWarmer
import com.music.spotui.plugin.host.callback.ServiceAccessTokenBroker
import com.music.spotui.plugin.api.dangerous.SpotishitDangerousHost
import com.music.spotui.plugin.api.dangerous.WebPlaybackCoordinator
import com.music.spotui.plugin.host.binding.AndroidPluginServiceConnector
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.binding.SignInMemory
import com.music.spotui.plugin.host.callback.PlaybackControlDelegate
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.callback.PluginCallbackListener
import com.music.spotui.plugin.host.conditions.AndroidDeviceConditionsProvider
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.dangerous.AndroidDangerousClassLoaderFactory
import com.music.spotui.plugin.host.dangerous.DangerousModeLoader
import com.music.spotui.plugin.host.dangerous.DangerousPluginLifecycle
import com.music.spotui.plugin.host.dangerous.DangerousProviderRegistrationLifecycle
import com.music.spotui.plugin.host.dangerous.DangerousWebPlaybackCoordinator
import com.music.spotui.plugin.host.dangerous.SharedPreferencesDangerousSwitchStorage
import com.music.spotui.plugin.host.discovery.AndroidPluginDiscoverySource
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.PackageChangeMonitor
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.dispatch.PluginDispatcher
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File

/**
 * Top-level coordinator assembling discovery, trust/consent, lazy binding, capability dispatch,
 * Media3 stream bridging, playback observer fan-out, device conditions, and Dangerous Mode loading.
 *
 * Applications should hold an instance in their DI graph (for example `Application` scope) and
 * call [start] on initialization and [close] on teardown. No static `Context` references are kept.
 */
class PluginHost(
    context: Context,
    builtInProviders: List<BuiltInProvider> = emptyList(),
    playbackControlDelegate: PlaybackControlDelegate? = null,
    private val callbackListener: PluginCallbackListener = object : PluginCallbackListener {},
    dangerousHostProvider: (() -> SpotishitDangerousHost)? = null,
    dangerousPluginLifecycle: DangerousPluginLifecycle = object : DangerousPluginLifecycle {
        override fun onLoaded(plugin: com.music.spotui.plugin.host.dangerous.LoadedDangerousPlugin) = Unit
        override fun onUnloading(plugin: com.music.spotui.plugin.host.dangerous.LoadedDangerousPlugin) = Unit
    },
    timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
    hostLocaleProvider: () -> String = { "en-US" },
    hostAppVersionProvider: () -> String = { "1.0.0" },
    allowMeteredPrefetch: Boolean = false,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    tokenBroker: ServiceAccessTokenBroker? = null,
    mediaCacheWarmer: MediaCacheWarmer? = null,
    metadataResolver: (suspend (TrackDescriptor) -> TrackDescriptor?)? = null,
    allowBatterySaverPrefetch: Boolean = false,
    preloadEnabled: Boolean = true,
    appDataSaver: () -> Boolean = { false },
) : Closeable {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val lock = Any()
    private var started = false

    val compatibilityChecker = ApiCompatibilityChecker()
    val bundleRepository = BundleRepository(File(appContext.filesDir, "extensions"), onNew = { ListenerSites.clear(appContext, it) })
    val slotManager = ExtensionSlotManager(appContext)
    val discoverySource = AndroidPluginDiscoverySource(appContext, compatibilityChecker)
    val bundleDiscoverySource = BundleDiscoverySource(bundleRepository, compatibilityChecker)
    val catalog = PluginCatalog(CompositePluginDiscoverySource(listOf(discoverySource, bundleDiscoverySource)))
    val packageMonitor = PackageChangeMonitor(appContext)
    val trustStore = PluginTrustStore(appContext)
    val orderingStore = ProviderOrderingStore(appContext)
    val deviceConditions = AndroidDeviceConditionsProvider(
        appContext, allowMeteredPrefetch, allowBatterySaverPrefetch, preloadEnabled, appDataSaver,
    )
    val observerFanOut = PlaybackObserverFanOut()

    private val internalCallbackListener = object : PluginCallbackListener {
        override fun onStatusChanged(pluginId: String, status: PluginStatus) {
            val signedInNow = status.authenticated &&
                bindingManager.getLatestStatus(pluginId)?.authenticated != true
            bindingManager.recordStatus(pluginId, status)
            if (signedInNow) dispatcher.forgetTrackMisses(pluginId)
            callbackListener.onStatusChanged(pluginId, status)
        }

        override fun onSettingsChanged(pluginId: String) {
            callbackListener.onSettingsChanged(pluginId)
        }

        override fun onErrorReported(pluginId: String, error: PluginError) {
            callbackListener.onErrorReported(pluginId, error)
        }

        override fun onToastRequested(pluginId: String, message: String) {
            callbackListener.onToastRequested(pluginId, message)
        }

        override fun onTrackOverrideChanged(pluginId: String, track: TrackDescriptor) {
            callbackListener.onTrackOverrideChanged(pluginId, track)
        }
    }

    val bindingManager: PluginBindingManager = PluginBindingManager(
        connector = CompositePluginServiceConnector(
            apkConnector = AndroidPluginServiceConnector(appContext),
            bundleRepository = bundleRepository,
            slotManager = slotManager,
        ),
        trustStore = trustStore,
        observerFanOut = observerFanOut,
        deviceConditionsProvider = deviceConditions,
        timeoutConfig = timeoutConfig,
        compatibilityChecker = compatibilityChecker,
        playbackControlDelegate = playbackControlDelegate,
        callbackListener = internalCallbackListener,
        hostLocaleProvider = hostLocaleProvider,
        hostAppVersionProvider = hostAppVersionProvider,
        tokenBroker = tokenBroker,
        cacheWarmer = mediaCacheWarmer,
    )

    val registry = ProviderRegistry(
        catalog = catalog,
        trustStore = trustStore,
        orderingStore = orderingStore,
        builtInProviders = builtInProviders,
        cachedInfoProvider = { pluginId -> bindingManager.getCachedPluginInfo(pluginId) },
        dangerousModeLoadedProvider = { pluginId ->
            // The loader's map is keyed by package name, which can differ from the plugin id.
            dangerousLoader?.loadedPlugins?.value?.values?.any { it.plugin.pluginId == pluginId } == true
        },
        cooldownFile = File(appContext.noBackupFilesDir, "plugin-rate-limits.txt"),
    )

    /** The last sign-in state each extension reported, kept for the time before its process starts. */
    private val signInMemory = SignInMemory(File(appContext.noBackupFilesDir, "plugin-signed-in.txt"))

    /**
     * Whether [pluginId] is signed in by its current status or, before it has given one in this app
     * session, by the last one it gave. Null when it never reported a status.
     */
    fun reportsSignedIn(pluginId: String): Boolean? =
        bindingManager.getLatestStatus(pluginId)?.authenticated ?: signInMemory.lastKnown(pluginId)

    val dispatcher = PluginDispatcher(
        registry = registry,
        bindingManager = bindingManager,
        trustStore = trustStore,
        catalog = catalog,
        deviceConditionsProvider = deviceConditions,
        timeoutConfig = timeoutConfig,
        metadataResolver = metadataResolver,
        prefetchRangeBytes = if (mediaCacheWarmer == null) 0 else 512 * 1024L,
        statusProvider = { pluginId -> bindingManager.getLatestStatus(pluginId) },
        hasStoredAuthProvider = { pluginId ->
            bundleRepository.storageBrokerFor(pluginId)
                .getString(ExtensionStorage.KEY_AUTH_COOKIES, null)
                ?.isNotBlank() == true ||
                // Without stored cookies, the extension's last reported state decides. One that has
                // not reported any yet is asked, so its own answer settles it.
                signInMemory.lastKnown(pluginId) != false
        },
        missCacheFile = File(appContext.cacheDir, "plugin-track-misses.txt"),
        listenerSites = { pluginId -> ListenerSites.hosts(appContext, pluginId) },
        refusesLocal = { host -> com.music.spotui.plugin.host.bundle.LocalNetworkAccess.refuses(appContext, host) },
        sourceTimings = com.music.spotui.plugin.host.dispatch.SourceTimings(File(appContext.noBackupFilesDir, "source-timings.json")),
        extensionFiles = { pluginId, bytes -> bundleRepository.storageBrokerFor(pluginId).filesUpTo(bytes) },
    ).also { slotManager.mayFetchRest = it::mayFetchRest }

    /**
     * Bridges extension streams for playback. A pipe or a file the extension is still writing
     * holds a lease on the bound session until the stream no longer needs the extension, so the
     * idle window cannot close the producer in the middle of a song. The call that returned the
     * stream hands its hold over to the bridge, so no idle close can run in between. Extensions
     * that are not bound (built-in providers, or a session that has already ended) take no lease.
     */
    val streamBridge = PluginStreamBridge(
        introCache = mediaCacheWarmer as? HostIntroCache,
        producerLease = { pluginId, stream, maxHoldMs ->
            bindingManager.adoptProducerLease(pluginId, stream, maxHoldMs)
        },
    )

    val dangerousLoader: DangerousModeLoader? = dangerousHostProvider?.let { provider ->
        val wrappedHostProvider = {
            val host = provider()
            val webPlaybackCoordinator = DangerousWebPlaybackCoordinator(
                delegate = host.getWebPlaybackCoordinator(),
                catalog = catalog,
                registry = registry,
            )
            object : SpotishitDangerousHost by host {
                override fun getWebPlaybackCoordinator(): WebPlaybackCoordinator = webPlaybackCoordinator
            }
        }
        DangerousModeLoader(
            trustStore = trustStore,
            classLoaderFactory = AndroidDangerousClassLoaderFactory(appContext),
            hostProvider = wrappedHostProvider,
            switchStorage = SharedPreferencesDangerousSwitchStorage(appContext),
            lifecycle = DangerousProviderRegistrationLifecycle(registry, dangerousPluginLifecycle),
        )
    }

    /**
     * Performs initial discovery, reconciles stored certificate pins, attaches approved
     * Dangerous Mode plugins (if configured), and starts event-driven package and device
     * condition monitors.
     */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }

        deviceConditions.start()
        refreshDiscoveryAndReconcile()
        loadApprovedDangerousPlugins()

        scope.launch(Dispatchers.IO) {
            bindingManager.latestStatuses.collect { signInMemory.update(it) }
        }

        packageMonitor.start()
        scope.launch {
            packageMonitor.events.collect { event ->
                val discovered = refreshDiscoveryAndReconcile()
                if (event.action == Intent.ACTION_PACKAGE_REMOVED && !event.replacing) {
                    bindingManager.unbindPackage(event.packageName)
                } else {
                    val pkgPlugins = discovered.filter { it.packageName == event.packageName }
                    val stillEnabled = pkgPlugins.any { trustStore.isPluginEnabled(it) }
                    if (!stillEnabled) {
                        bindingManager.unbindPackage(event.packageName)
                    }
                    dangerousLoader?.checkRestartRequired(discovered)
                    loadApprovedDangerousPlugins()
                }
            }
        }
    }

    /** Builds a package-targeted picker intent for a currently enabled and approved plugin. */
    fun createPickerIntent(pluginId: String, track: TrackDescriptor): Intent? {
        val plugin = catalog.findById(pluginId) ?: return null
        val action = plugin.pickerActivityAction ?: return null
        if (!trustStore.isPluginEnabled(plugin) ||
            trustStore.approvedCapabilitiesFor(plugin) and PluginContract.Capability.CAP_PICKER_ACTIVITY == 0
        ) return null

        return Intent(action).setPackage(plugin.packageName)
            .putExtra(PluginContract.ExtraKeys.EXTRA_PICKER_TRACK, track)
            .putExtra(PluginContract.ExtraKeys.EXTRA_PICKER_PLUGIN_ID, pluginId)
    }

    /** Applies a picker result to the track supplied by the original host launch. */
    fun handlePickerResult(pluginId: String, track: TrackDescriptor, resultCode: Int, data: Intent?): Boolean {
        if (resultCode != Activity.RESULT_OK ||
            data?.getBooleanExtra(PluginContract.ExtraKeys.EXTRA_PICKER_OVERRIDE_CHANGED, false) != true ||
            data.getStringExtra(PluginContract.ExtraKeys.EXTRA_PICKER_PLUGIN_ID) != pluginId ||
            createPickerIntent(pluginId, track) == null
        ) return false

        callbackListener.onTrackOverrideChanged(pluginId, track)
        return true
    }

    /** Refreshes [catalog] and revokes approvals for any package whose certificate changed. */
    fun refreshDiscoveryAndReconcile() = catalog.refresh().also { discovered ->
        trustStore.reconcileWithDiscovered(discovered)
    }

    /** Loads all discovered plugins that hold explicit Dangerous Mode approval. */
    fun loadApprovedDangerousPlugins() {
        val loader = dangerousLoader ?: return
        for (plugin in catalog.plugins.value) {
            if (plugin.requestsInProcessExecution && trustStore.isDangerousModeApproved(plugin)) {
                loader.loadIfApproved(plugin)
            }
        }
    }

    /** Releases monitors, unbinds active plugin services, and detaches loaded dangerous entries. */
    override fun close() {
        packageMonitor.close()
        deviceConditions.close()
        dangerousLoader?.close()
        bindingManager.close()
        observerFanOut.close()
        scope.cancel()
    }
}
