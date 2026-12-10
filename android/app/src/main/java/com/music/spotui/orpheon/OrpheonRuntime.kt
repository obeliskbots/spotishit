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
package com.music.spotui.orpheon

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PluginRoutes
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the installed Orpheon extensions for the lifetime of the app.
 *
 * [initialize] imports any package waiting in the inbox folders, then registers one
 * [OrpheonProvider] per enabled extension with the plugin host. [refresh] repeats that step after
 * an install, removal or enable change. The registered providers participate directly in
 * Spotishit's Extensions screen, Play/Download order, prefetch/intro caching, and track
 * verification.
 */
object OrpheonRuntime {

    private const val TAG = "Orpheon"
    const val PROVIDER_PREFIX = "orpheon."

    private var appContext: Context? = null
    private var host: PluginHost? = null
    private var introCache: HostIntroCache? = null
    private var store: OrpheonPackageStore? = null
    private var settings: OrpheonSettingsStore? = null
    private val providers = LinkedHashMap<String, OrpheonProvider>()
    private val engines = LinkedHashMap<String, OrpheonEngine>()
    private var pollHandler: Handler? = null
    private var lastTrackKey: String? = null
    private val _revision = MutableStateFlow(0L)

    /** Increments whenever an Orpheon extension is installed, removed, enabled, or updated. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** Prepares the runtime once per process and registers every enabled extension. */
    @Synchronized
    fun initialize(context: Context, pluginHost: PluginHost, cache: HostIntroCache? = null) {
        if (host != null) return
        appContext = context.applicationContext
        host = pluginHost
        introCache = cache
        store = OrpheonPackageStore(context)
        settings = OrpheonSettingsStore(context)
        val imported = runCatching { store?.importInbox().orEmpty() }.getOrDefault(emptyList())
        if (imported.isNotEmpty()) Log.i(TAG, "installed ${imported.size} package(s) from the inbox")
        refresh()
        startPolling()
    }

    /** Rebuilds the provider set from the installed packages. Safe to call from the UI thread. */
    @Synchronized
    fun refresh() {
        val pluginHost = host ?: return
        for (provider in providers.values) {
            runCatching { provider.shutdown() }
            runCatching { pluginHost.registry.unregisterBuiltInProvider(provider.providerId) }
        }
        for (engine in engines.values) runCatching { engine.close() }
        providers.clear()
        engines.clear()
        val packageStore = store ?: return
        val settingsStore = settings ?: return
        val context = appContext ?: return
        for (pkg in packageStore.packages()) {
            if (!settingsStore.isEnabled(pkg.manifest.id)) continue
            if (!pkg.manifest.hasAction("audio.source") && !pkg.manifest.hasAction("download.source")) continue
            val engine = OrpheonEngine(context, pkg, settingsStore)
            // An extra script instance runs background lookups beside the tap's instance, at the
            // same request rate as before. Phones with little memory or few cores keep a single
            // instance.
            val lookups = if (pkg.manifest.hasAction("audio.source") &&
                !com.music.spotui.cache.BackgroundBudget.lowEndDevice(context)
            ) {
                List(LOOKUP_ENGINES) { OrpheonEngine(context, pkg, settingsStore, lookupOnly = true) }
            } else {
                emptyList()
            }
            val provider = OrpheonProvider(context, pkg, engine, introCache, lookups)
            providers[provider.providerId] = provider
            engines[pkg.manifest.id] = engine
            pluginHost.registry.registerBuiltInProvider(provider)
            Log.i(TAG, "registered ${pkg.manifest.name} ${pkg.manifest.version} as ${provider.providerId}")
        }
        _revision.value++
        if (providers.isNotEmpty()) {
            Thread {
                providers.values.forEach { runCatching { it.warm() } }
                _revision.value++
            }.apply { isDaemon = true }.start()
        }
    }

    /** Installed packages, for the Extensions screen. */
    fun installedPackages(): List<OrpheonPackage> = store?.packages().orEmpty()

    /** Finds an installed package by either its manifest id or its `orpheon.<id>` provider id. */
    fun packageForId(idOrProviderId: String): OrpheonPackage? {
        val rawId = idOrProviderId.removePrefix(PROVIDER_PREFIX)
        return store?.packageFor(rawId)
    }

    /** Returns the icon file bundled with [pkg], or null if missing. */
    fun iconFile(pkg: OrpheonPackage): File? {
        val name = pkg.manifest.icon ?: "icon.png"
        return File(pkg.directory, name).takeIf { it.isFile }
    }

    /** Shared settings store for Orpheon extensions. */
    fun settingsStore(): OrpheonSettingsStore? = settings

    /** True when [idOrProviderId] is enabled. */
    fun isEnabled(idOrProviderId: String): Boolean =
        settings?.isEnabled(idOrProviderId.removePrefix(PROVIDER_PREFIX)) ?: true

    /** True when an enabled extension can serve playback. */
    fun hasStreamProvider(): Boolean =
        providers.values.any { ProviderCapability.STREAM in it.capabilities }

    /** True when an enabled extension can serve downloads. */
    fun hasDownloadProvider(): Boolean =
        providers.values.any { ProviderCapability.DOWNLOAD in it.capabilities }

    /** Returns [kind] when it names a registered extension, or null. */
    fun providerIdOrNull(kind: String): String? = if (providers.containsKey(kind)) kind else null

    /** Playback sources contributed by Orpheon extensions, in registration order. */
    fun sourceRows(): List<PluginRoutes.SourceRow> = providers.values
        .filter { ProviderCapability.STREAM in it.capabilities }
        .map { provider ->
            PluginRoutes.SourceRow(
                providerId = provider.providerId,
                kind = provider.providerId,
                displayName = provider.displayName,
                builtIn = false,
                priority = provider.defaultPriority,
            )
        }

    /** The engine for an installed extension id (with or without `orpheon.` prefix), or null. */
    fun engineFor(idOrProviderId: String): OrpheonEngine? =
        engines[idOrProviderId.removePrefix(PROVIDER_PREFIX)]

    /** Delivers a button press event to an extension's `setting` listener. */
    fun fireSetting(idOrProviderId: String, key: String) {
        providerFor(idOrProviderId)?.clearAuthCooldown()
        engineFor(idOrProviderId)?.fireSetting(key)
    }

    /** Delivers a value-change event to an extension's `setting` listener. */
    fun fireSettingChanged(idOrProviderId: String, key: String) {
        providerFor(idOrProviderId)?.clearAuthCooldown()
        engineFor(idOrProviderId)?.fireSettingChanged(key)
    }

    /**
     * The registered stream provider for [idOrProviderId] while its extension is installed and
     * enabled, for the host's predictive playback cache.
     */
    fun streamProvider(idOrProviderId: String): OrpheonProvider? =
        providerFor(idOrProviderId)?.takeIf { isEnabled(idOrProviderId) }

    /** Delivers an isolated WebView auth result back to the extension's `auth` listener. */
    fun deliverAuth(extensionId: String, payload: Map<String, Any?>) {
        providerFor(extensionId)?.clearAuthCooldown()
        engineFor(extensionId)?.emit("auth", payload)
    }

    private fun providerFor(idOrProviderId: String): OrpheonProvider? {
        val providerId = if (idOrProviderId.startsWith(PROVIDER_PREFIX)) idOrProviderId else "$PROVIDER_PREFIX$idOrProviderId"
        return providers[providerId]
    }

    /** Installs a package from a `.zip` and registers it. */
    fun install(zip: File): Result<OrpheonPackage> {
        val result = store?.installZip(zip) ?: Result.failure(IllegalStateException("Not started"))
        if (result.isSuccess) refresh()
        return result
    }

    /** Downloads and installs an extension from a GitHub/GitLab/Codeberg or `.zip` address. */
    fun installFromAddress(context: Context, address: String): Result<OrpheonPackage> = runCatching {
        val pkg = OrpheonInstaller.install(context, address)
        refresh()
        pkg
    }

    /** Removes an extension and unregisters its provider. */
    fun remove(idOrProviderId: String) {
        store?.remove(idOrProviderId.removePrefix(PROVIDER_PREFIX))
        refresh()
    }

    /** Turns an extension on or off and rebuilds the provider set. */
    fun setEnabled(idOrProviderId: String, enabled: Boolean) {
        settings?.setEnabled(idOrProviderId.removePrefix(PROVIDER_PREFIX), enabled)
        refresh()
    }

    private fun startPolling() {
        if (pollHandler != null) return
        val handler = Handler(Looper.getMainLooper())
        pollHandler = handler
        val runnable = object : Runnable {
            override fun run() {
                runCatching { pollPlayback() }
                handler.postDelayed(this, POLL_MS)
            }
        }
        handler.postDelayed(runnable, POLL_MS)
    }

    private fun pollPlayback() {
        if (engines.isEmpty()) return
        val song = PlaybackQueue.snapshot(null).current as? SongsModel ?: return
        val key = song.url
        if (key == lastTrackKey) return
        lastTrackKey = key
        val descriptor = PluginRoutes.descriptor(
            song,
            PluginRoutes.playbackTier(appContext ?: return),
            pinned = false,
        )
        val track = OrpheonTracks.map(descriptor, OrpheonTracks.quality(descriptor.preferredQuality))
        for (engine in engines.values) {
            engine.emit("track", track)
            engine.emit(
                "playback",
                track + mapOf(
                    "type" to "start",
                    "positionMs" to 0L,
                    "durationMs" to descriptor.durationMs,
                    "source" to "local",
                    "origin" to "audio-source",
                    "providerId" to null,
                ),
            )
        }
    }

    private const val POLL_MS = 5_000L

    /**
     * Background lookup instances per stream extension on phones that are not low-end. One keeps
     * the request rate to the extension's services where it was; more instances were measured to
     * raise their error answers (HTTP 429 and 503) without finding streams sooner.
     */
    private const val LOOKUP_ENGINES = 1
}
