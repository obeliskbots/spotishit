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
package com.music.spotui.extensions

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.music.spotui.AppUse
import com.music.spotui.auto.CarDevice
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.BundleInstaller
import com.music.spotui.plugin.host.bundle.BundleRepository
import com.music.spotui.plugin.host.bundle.CatalogIndex
import com.music.spotui.plugin.host.bundle.ExtensionCatalogClient
import com.music.spotui.plugin.host.bundle.ListenerSites
import com.music.spotui.plugin.host.bundle.TrustedExtensionKeys
import com.music.spotui.plugin.host.bundle.VerifiedCatalog
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.LyricsSwitches
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.update.AppNotice
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Production [ExtensionStore] backed by [PluginHost], [BundleRepository], [BundleInstaller],
 * and [ExtensionCatalogClient].
 *
 * Merges three sources into [state]:
 * 1. The extension catalog (discoverable sandboxed bundles, verified via `extensions.json.sig`
 *    and cached with its signature for offline re-verification).
 * 2. Installed sandboxed `.sxt` bundles running in isolated `:extN` slots.
 * 3. Separately installed APK and Dangerous Mode plugins (shown under Advanced).
 *
 * The store decides when the catalog is read and the lists are built again. The catalog itself is
 * [CatalogStore], the rows of the lists come from [ExtensionListings], and [ExtensionInstaller] and
 * [ExternalInstalls] put new extensions on the device.
 */
class BundleExtensionStore internal constructor(
    context: Context,
    private val hostProvider: () -> PluginHost? = { SpotishitPlugins.host },
    trustedKeysProvider: () -> Set<String> = { TrustedExtensionKeys.OFFICIAL_KEYS },
    trustedCatalogKeysProvider: () -> Set<String> = { TrustedExtensionKeys.CATALOG_KEYS },
    private val clockMs: () -> Long = System::currentTimeMillis,
    catalogFetcher: (String, Set<String>) -> VerifiedCatalog = { url, keys ->
        ExtensionCatalogClient.fetchAndVerifyHttps(url = url, catalogKeys = keys)
    },
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
    /** Whether Top charts counts are fetched and the installed list is reported (off in unit tests). */
    private val chartsEnabled: Boolean = true,
    /** The extensions of other developers, or null to leave them out (as in most unit tests). */
    private val finder: ExtensionFinder? =
        if (chartsEnabled) ExtensionFinder(File(context.filesDir, "extensions-found.json"), clockMs) else null,
) : ExtensionStore {

    private val appContext = context.applicationContext
    private val preferences = ExtensionPreferences(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshMutex = Mutex()

    private val catalogs = CatalogStore(
        appContext, preferences, trustedKeysProvider, trustedCatalogKeysProvider, clockMs, catalogFetcher,
    )
    private val conditions = ExtensionConditions()
    private val accounts = ExtensionAccounts(appContext, catalogs)
    private val listings = ExtensionListings(appContext, catalogs, conditions, accounts, finder, chartsEnabled)
    private val installer = ExtensionInstaller(
        appContext, hostProvider, preferences, catalogs, conditions, finder, scope, ::publishNow, ::refreshCatalog,
    )
    private val externalInstalls =
        ExternalInstalls(appContext, hostProvider, preferences, catalogs, installer, ::refreshCatalog)

    private val _state = MutableStateFlow(
        ExtensionsState(
            discover = PREVIEW_CATALOG,
            autoUpdate = preferences.autoUpdate,
            developerMode = preferences.developerMode,
            allowHostAccounts = preferences.allowHostAccounts,
        ),
    )
    override val state: StateFlow<ExtensionsState> = _state.asStateFlow()

    override val externalInstallState: StateFlow<ExternalInstallState?> = externalInstalls.state

    @Volatile
    private var catalogStatus: CatalogStatus = CatalogStatus.Idle

    /**
     * Counts the builds of the lists. Several threads can build them at the same time, and one that
     * began earlier must not replace the result of a later one.
     */
    private val builds = AtomicLong()

    /** The number of the build that is shown. Guarded by [builds]. */
    private var shownBuild = 0L

    init {
        ExtensionSignInActivity.onAuthUpdated = { _ ->
            publishNow()
        }
        val host = hostProvider()
        // The cached catalog is read and its signature checked off the main thread: the store is
        // created while the first screen is composed, and the check takes seconds on slow phones.
        // Holding the refresh lock makes a catalog refresh wait for this load. One that was quicker
        // has the newest catalog already.
        scope.launch {
            refreshMutex.withLock {
                if (catalogs.current == null) catalogs.useKept()
                finder?.load()
                if (host != null) {
                    reconcileRevocations(host, catalogs.current)
                    installer.updateFromAppCopies(host)
                }
            }
            publishNow()
        }
        if (host != null) {
            scope.launch { publishChanges(host) }
        } else {
            publishNow()
        }
        if (finder != null) AppUse.whenUsed { scope.launch { checkDaily() } }
    }

    /** The script packages whose update waits for the music to stop. */
    private val waitingForRest = ConcurrentHashMap.newKeySet<String>()

    /** Looks for newer versions once a day, also when the listener does not open the store. */
    private suspend fun checkDaily() {
        delay(AFTER_START_MS)
        if (abs(clockMs() - preferences.lastFetchMs) < AUTO_UPDATE_INTERVAL_MS) return
        loadCatalog(force = false)
        readRepositories(everything = false)
    }

    /** Reads what other developers offer, only for the installed ones unless [everything] is set, and updates those. */
    private suspend fun readRepositories(everything: Boolean) {
        val finder = finder ?: return
        finder.refresh(OrpheonRuntime.installedPackages(), everything)
        publishNow()
        if (!preferences.autoUpdate || !mayUpdateNow()) return
        for (pkg in OrpheonRuntime.installedPackages()) {
            val newer = finder.updateFor(pkg) ?: continue
            // The listener is asked about a version that wants more, once they tap Update.
            if (!newer.manifest.asksMoreThan(pkg.manifest)) updateAtRest(newer.id)
        }
    }

    /** Updates the script package [id] once no music plays, because its script starts again with that. */
    private suspend fun updateAtRest(id: String) {
        if (!waitingForRest.add(id)) return
        try {
            while (OrpheonRuntime.playingOrAsked()) delay(AT_REST_CHECK_MS)
            // Meanwhile the listener may have removed this one or updated it.
            val pkg = OrpheonRuntime.packageForId(id) ?: return
            val newer = catalogs.newerEntry(pkg) != null || finder?.updateFor(pkg) != null
            if (newer && !conditions.inFlight.containsKey(id)) installer.installOrUpdate(id, isUpdate = true)
        } finally {
            waitingForRest.remove(id)
        }
    }

    /** Builds the lists again whenever the plugins, their approvals or their statuses change. */
    private suspend fun publishChanges(host: PluginHost) {
        combine(
            host.catalog.plugins,
            host.trustStore.records,
            host.bindingManager.latestStatuses,
            OrpheonRuntime.revision,
        ) { plugins, _, statuses, _ ->
            plugins to statuses
        }.conflate().collect { (plugins, statuses) ->
            publish(host, plugins, statuses)
            // Binding statuses change on every extension lookup. Each rebuild reads the
            // installed bundles from disk, so bursts are merged: while nothing observes
            // the list (the Extensions screen is closed) it is rebuilt at most every few
            // seconds, otherwise a few times per second.
            delay(if (_state.subscriptionCount.value > 0) PUBLISH_INTERVAL_VISIBLE_MS else PUBLISH_INTERVAL_HIDDEN_MS)
        }
    }

    // Leaving the page does not end a load that has begun, or the store would stay on "loading".
    override suspend fun refreshCatalog(force: Boolean) {
        scope.launch { readRepositories(everything = true) }
        withContext(NonCancellable) { loadCatalog(force) }
    }

    private suspend fun loadCatalog(force: Boolean) = refreshMutex.withLock {
        val localFile = catalogs.findLocalFile()
        if (!force && localFile == null && catalogs.isFresh()) {
            publishNow()
            refreshCharts(force = false)
            return@withLock
        }

        // Stale-while-revalidate: keep publishing any cached catalog entries while refreshing.
        catalogStatus = CatalogStatus.Loading
        publishNow()
        refreshCharts(force)
        withContext(Dispatchers.IO) { runCatching { catalogs.load(localFile) } }.fold(
            onSuccess = { index ->
                catalogs.current = index
                catalogStatus = CatalogStatus.Idle
                hostProvider()?.let { reconcileRevocations(it, index) }
                publishNow()
                updateFromCatalog(index)
            },
            onFailure = { error ->
                Log.w(TAG, "Failed to fetch extension catalog: ${error.message}")
                if (catalogs.current == null) {
                    catalogs.useKept()
                }
                hostProvider()?.let { reconcileRevocations(it, catalogs.current) }
                catalogStatus = CatalogStatus.Offline(
                    error.message?.takeIf { it.isNotBlank() } ?: "Couldn't load the list.",
                )
                publishNow()
            },
        )
    }

    /** Fetches the Top charts, which follow the install counts of the last 30 days. */
    private fun refreshCharts(force: Boolean) {
        if (chartsEnabled) ExtensionCharts.refresh(appContext, force) { publishNow() }
    }

    override suspend fun downloads(origin: String?): Long? =
        ExtensionRepository.namedIn(origin)?.let { finder?.downloads(it) }

    override suspend fun install(id: String): Boolean {
        val found = finder?.found?.firstOrNull { it.id == id }
        if (found != null && state.value.found.any { it.id == id }) {
            externalInstalls.openFound(found)
            return false
        }
        return runToCompletion { announced(installer.installOrUpdate(id, isUpdate = false)) }
    }

    override suspend fun update(id: String) {
        val pkg = if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) OrpheonRuntime.packageForId(id) else null
        val newer = pkg?.let { finder?.updateFor(it) }
        if (newer != null && newer.manifest.asksMoreThan(pkg.manifest)) {
            externalInstalls.openFound(newer)
            return
        }
        runToCompletion {
            // An update that runs already is waited for. One of several that are updated in turn may be gone
            // by then, or be up to date.
            val phase = state.map { now -> now.installed.firstOrNull { it.id == id }?.phase }
                .first { it !is ExtensionPhase.Updating && it !is ExtensionPhase.Installing }
            if (phase != null && phase != ExtensionPhase.Installed) announced(installer.installOrUpdate(id, isUpdate = true))
        }
    }

    /** Shows [problem], the reason why what the listener asked for failed. Returns whether there is none. */
    private fun announced(problem: String?): Boolean {
        if (problem == null) return true
        AppNotice.error(problem)
        return false
    }

    /**
     * Runs a user-started install or update to the end. The screens start these in their own
     * coroutine scopes; leaving the screen, or the release of the hidden main screen, would otherwise
     * cancel the work part-way, after the bundle may already be on disk, and leave the extension shown
     * as installing. The hidden main screen is also kept while the work runs, so the result notice
     * still appears.
     */
    private suspend fun <T> runToCompletion(block: suspend () -> T): T {
        HiddenUiRelease.hold("extension install")
        try {
            return withContext(NonCancellable) { block() }
        } finally {
            HiddenUiRelease.unhold("extension install")
        }
    }

    override suspend fun uninstall(id: String) {
        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            OrpheonRuntime.remove(id)
            publishNow()
            return
        }
        val host = hostProvider() ?: return
        val bundle = host.bundleRepository.findInstalled(id)
        if (bundle != null) {
            // The approval is revoked before the session is released. A bind that starts or waits
            // during the release then fails its approval check instead of loading the extension
            // that is being removed.
            host.trustStore.revokeApproval(bundle.packageName)
            host.bindingManager.unbind(id)
            host.bindingManager.clearStatus(id)
            withContext(Dispatchers.IO) {
                host.bundleRepository.uninstall(id)
                // Servers the listener added for the extension go with it.
                ListenerSites.clear(appContext, id)
                host.refreshDiscoveryAndReconcile()
            }
            conditions.revoked.remove(id)
            conditions.inFlight.remove(id)
            Log.i(TAG, "Uninstalled sandboxed extension $id")
            publishNow()
            return
        }
        val plugin = host.catalog.findById(id) ?: return
        switchOff(host, plugin)
    }

    /** Disables [plugin] before its session is released, so that it is not bound again meanwhile. */
    private suspend fun switchOff(host: PluginHost, plugin: DiscoveredPlugin) {
        host.trustStore.setEnabled(plugin.packageName, false)
        LyricsSwitches.extensionChanged(plugin.pluginId)
        host.bindingManager.unbind(plugin.pluginId)
        publishNow()
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        if (id.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
            if (enabled && conditions.revoked.containsKey(id)) return
            OrpheonRuntime.setEnabled(id, enabled)
            LyricsSwitches.extensionChanged(id)
            publishNow()
            return
        }
        val host = hostProvider() ?: return
        val plugin = host.catalog.findById(id) ?: return
        if (enabled && catalogs.isRevoked(host, id)) {
            conditions.revoked[id] = REVOKED_STATUS_MESSAGE
            switchOff(host, plugin)
            return
        }
        val approval = host.trustStore.approvalStateFor(plugin)
        if (approval != PluginApprovalState.APPROVED_ENABLED && approval != PluginApprovalState.APPROVED_DISABLED) return
        if (enabled) {
            host.trustStore.setEnabled(plugin.packageName, true)
            LyricsSwitches.extensionChanged(id)
            publishNow()
        } else {
            switchOff(host, plugin)
        }
    }

    override suspend fun setAutoUpdate(enabled: Boolean) {
        preferences.autoUpdate = enabled
        publishNow()
    }

    override suspend fun setDeveloperMode(enabled: Boolean) {
        preferences.developerMode = enabled
        publishNow()
    }

    override suspend fun setAllowHostAccounts(enabled: Boolean) {
        preferences.allowHostAccounts = enabled
        publishNow()
    }

    override suspend fun openExternalAddress(address: String) {
        // One that was found is known with its release.
        val page = ExtensionRepository.of(address)?.page
        val found = finder?.found?.firstOrNull { it.repository.page.equals(page, ignoreCase = true) }
        if (found != null) externalInstalls.openFound(found) else externalInstalls.openAddress(address)
    }

    override suspend fun openExternalPackage(file: File, displayName: String) = externalInstalls.openPackage(file, displayName)

    override suspend fun openExternalExtensionLink(id: String) = externalInstalls.openLink(id)

    override suspend fun openExternalBundleFile(file: File, displayName: String?, deleteFileOnDismiss: Boolean) =
        externalInstalls.openFile(file, displayName, deleteFileOnDismiss)

    override fun reportExternalInstallFailure(name: String?, reason: String) =
        externalInstalls.reportFailure(name, reason)

    override suspend fun confirmExternalInstall() = externalInstalls.confirm()

    override fun dismissExternalInstall() = externalInstalls.dismiss()

    override fun startSignIn(id: String): Boolean = hostProvider()?.let { accounts.signIn(it, id) } ?: false

    override suspend fun signOut(id: String) {
        val host = hostProvider() ?: return
        host.bundleRepository.findInstalled(id) ?: return
        accounts.signOut(host, id)
        publishNow()
    }

    /**
     * Installs the newer versions that [index] lists, once a day while the network is not metered.
     * One that fails is tried again the next day; the installed version stays, so nothing is shown.
     */
    private fun updateFromCatalog(index: CatalogIndex) {
        val host = hostProvider() ?: return
        if (!preferences.autoUpdate) return
        val now = clockMs()
        // Also due when the last run lies ahead, after the phone's clock was set back.
        if (abs(now - preferences.lastAutoUpdateMs) < AUTO_UPDATE_INTERVAL_MS) return
        if (!mayUpdateNow()) return
        val officialKeys = catalogs.officialKeys(index)
        val updatable = host.bundleRepository.listInstalled().filter { installed ->
            val entry = index.extensions.firstOrNull { it.id == installed.manifest.id } ?: return@filter false
            val targetVersion = catalogs.preferredAppCopy(entry.id, index)?.version ?: entry.version
            entry.isAvailable && targetVersion.isNotBlank() &&
                targetVersion != installed.activeVersion &&
                !isNewerVersion(installed.activeVersion, targetVersion) &&
                index.isEntryValid(entry, officialKeys)
        }
        val packages = OrpheonRuntime.installedPackages().filter { catalogs.newerEntry(it) != null }
        preferences.lastAutoUpdateMs = now
        if (updatable.isEmpty() && packages.isEmpty()) return
        scope.launch {
            for (bundle in updatable) {
                val id = bundle.manifest.id
                // Meanwhile the listener may have removed this one or updated it.
                if (conditions.inFlight.containsKey(id) || host.bundleRepository.findInstalled(id)?.activeVersion != bundle.activeVersion) continue
                installer.installOrUpdate(id, isUpdate = true)
            }
            for (pkg in packages) updateAtRest(OrpheonRuntime.PROVIDER_PREFIX + pkg.manifest.id)
        }
    }

    /** Whether extensions may update by themselves. In a car they may always: it seldom has Wi-Fi, and they are small. */
    private fun mayUpdateNow(): Boolean {
        if (CarDevice.isCar(appContext)) return true
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return !cm.isActiveNetworkMetered
    }

    /** Switches off the installed extensions that [catalog] revokes, and forgets the ones it no longer does. */
    private fun reconcileRevocations(host: PluginHost, catalog: CatalogIndex?) {
        if (catalog == null) return
        val revokedIds = mutableSetOf<String>()
        for (bundle in host.bundleRepository.listInstalled()) {
            val id = bundle.manifest.id
            if (!catalog.isBundleRevoked(bundle.signerKeyHex, bundle.bundleSha256)) continue
            revokedIds += id
            conditions.revoked[id] = REVOKED_STATUS_MESSAGE
            if (host.trustStore.getRecord(bundle.packageName)?.enabled == true) {
                host.trustStore.setEnabled(bundle.packageName, false)
                scope.launch { host.bindingManager.unbind(id) }
                Log.w(TAG, "Disabled revoked extension $id (key=${bundle.signerKeyHex.take(12)}...)")
            }
        }
        for (pkg in OrpheonRuntime.installedPackages()) {
            val id = OrpheonRuntime.PROVIDER_PREFIX + pkg.manifest.id
            if (id !in catalog.revoked.ids) continue
            revokedIds += id
            conditions.revoked[id] = REVOKED_STATUS_MESSAGE
            if (OrpheonRuntime.isEnabled(id)) OrpheonRuntime.setEnabled(id, false)
        }
        conditions.revoked.keys.retainAll(revokedIds)
    }

    private fun publishNow() {
        val host = hostProvider()
        if (host != null) {
            publish(host, host.catalog.plugins.value, host.bindingManager.latestStatuses.value)
        } else {
            val build = builds.incrementAndGet()
            val discover = listings.discoverWithoutHost(compatibilityChecker)
            show(build) { it.copy(discover = discover) }
        }
    }

    private fun publish(host: PluginHost, plugins: List<DiscoveredPlugin>, statuses: Map<String, PluginStatus>) {
        val build = builds.incrementAndGet()
        val bundles = host.bundleRepository.listInstalled()
        val lists = listings.all(host, plugins, bundles, statuses)
        // Counts this installation's extensions in the store's Top charts (see ExtensionCharts).
        if (chartsEnabled) ExtensionCharts.noteInstalled(appContext, lists.installed.map { it.id })
        val working = lists.installed
            .filter { it.kind == ExtensionKind.Sandboxed && it.enabled && it.phase !is ExtensionPhase.Broken }
            .mapTo(mutableSetOf()) { it.id }
        ExtensionOverlays.reconcile(appContext, host, bundles) { id -> id in working }
        show(build) { lists }
    }

    /**
     * Shows the lists of [build] with the present settings and the state of the catalog, unless a
     * later build is shown already.
     */
    private fun show(build: Long, lists: (shown: ExtensionsState) -> ExtensionsState) {
        synchronized(builds) {
            if (build < shownBuild) return
            shownBuild = build
            _state.value = lists(_state.value).copy(
                catalogStatus = catalogStatus,
                autoUpdate = preferences.autoUpdate,
                developerMode = preferences.developerMode,
                allowHostAccounts = preferences.allowHostAccounts,
            )
        }
    }

    private companion object {
        const val TAG = "BundleExtensionStore"
        const val PUBLISH_INTERVAL_VISIBLE_MS = 250L
        const val PUBLISH_INTERVAL_HIDDEN_MS = 5_000L
        const val AUTO_UPDATE_INTERVAL_MS = 24L * 60L * 60L * 1_000L
        const val AFTER_START_MS = 30_000L
        const val AT_REST_CHECK_MS = 60_000L
        const val REVOKED_STATUS_MESSAGE = "Disabled: this extension was revoked"
    }
}
