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
import com.music.spotui.AppUse
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PluginRoutes
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the installed Orpheon extensions for the lifetime of the app.
 *
 * [initialize] imports any package waiting in the inbox folders, then starts every enabled
 * extension and registers one [OrpheonProvider] per enabled source extension with the plugin host. [refresh] repeats that step after
 * an install, removal or enable change. The registered providers participate directly in
 * Spotishit's Extensions screen, Play/Download order, prefetch/intro caching, and track
 * verification.
 */
object OrpheonRuntime {

    private const val TAG = "Orpheon"
    const val PROVIDER_PREFIX = "orpheon."
    private const val CATALOG_SOURCE_PREFIX = "catalog:"

    private var appContext: Context? = null
    private var host: PluginHost? = null
    private var introCache: HostIntroCache? = null
    private var store: OrpheonPackageStore? = null
    private var settings: OrpheonSettingsStore? = null

    /**
     * The registered sources and running scripts. They are read on the main thread and by playback
     * and download lookups while an install rebuilds them on a background thread, so [refresh]
     * replaces each map as a whole and never changes a published one.
     */
    @Volatile
    private var providers: Map<String, OrpheonProvider> = emptyMap()
    @Volatile
    private var engines: Map<String, OrpheonEngine> = emptyMap()
    private val fingerprints = HashMap<String, String>()
    private var pollHandler: Handler? = null
    private var tracker = OrpheonPlaybackTracker()

    /**
     * Whether an Orpheon extension listens to playback events. Asked on every poll (every 2 s
     * while playing), so it checks without building a list. Replaced in tests.
     */
    internal var enginesPresent: () -> Boolean = { engines.values.any(::listensToPlayback) }

    /**
     * Whether music plays or a start was asked for. The poll runs only then, because a track
     * change while nothing plays is reported by the poll that follows the next start.
     */
    internal var playingOrAsked: () -> Boolean = {
        com.music.spotui.di.SongPlayer.isPlaying() ||
            com.music.spotui.di.SongPlayer.currentState()?.playingState?.value == true
    }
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

    /** Lets the next [initialize] prepare the runtime again, for tests that run in one process. */
    @Synchronized
    internal fun resetForTest() {
        host = null
    }

    /**
     * Rebuilds the engine and provider set from the installed packages. Every enabled extension
     * gets a script instance; extensions with `audio.source` or `download.source` also register a
     * provider with the plugin host. Safe to call from the UI thread.
     */
    @Synchronized
    fun refresh() {
        val pluginHost = host ?: return
        val packageStore = store ?: return
        val settingsStore = settings ?: return
        val context = appContext ?: return
        val wanted = packageStore.packages().filter { settingsStore.isEnabled(it.manifest.id) }
        val wantedPrints = wanted.associate { it.manifest.id to fingerprint(it) }

        // An extension whose package files did not change and that stays enabled keeps its
        // running script and source, so installing or removing one extension does not restart
        // the others (their listeners, sign-in pages and caches stay as they are).
        val keptEngines = LinkedHashMap<String, OrpheonEngine>()
        for ((id, engine) in engines) {
            // A script that failed to load is started again, as a refresh always did.
            if (wantedPrints[id] != null && wantedPrints[id] == fingerprints[id] && engine.loadError() == null) {
                keptEngines[id] = engine
            } else {
                runCatching { engine.close() }
                OrpheonAuthHost.cancel(id)
            }
        }
        val keptProviders = LinkedHashMap<String, OrpheonProvider>()
        for (provider in providers.values) {
            val id = provider.providerId.removePrefix(PROVIDER_PREFIX)
            if (keptEngines.containsKey(id)) {
                keptProviders[provider.providerId] = provider
            } else {
                runCatching { provider.shutdown() }
                runCatching { pluginHost.registry.unregisterBuiltInProvider(provider.providerId) }
            }
        }
        val nextProviders = LinkedHashMap<String, OrpheonProvider>()
        val nextEngines = LinkedHashMap<String, OrpheonEngine>()
        fingerprints.clear()
        val started = ArrayList<OrpheonEngine>()
        val startedProviders = ArrayList<OrpheonProvider>()
        for (pkg in wanted) {
            val id = pkg.manifest.id
            fingerprints[id] = wantedPrints.getValue(id)
            val kept = keptEngines[id]
            if (kept != null) {
                nextEngines[id] = kept
                keptProviders["$PROVIDER_PREFIX$id"]?.let { nextProviders[it.providerId] = it }
                continue
            }
            val engine = OrpheonEngine(context, pkg, settingsStore)
            nextEngines[id] = engine
            started += engine
            if (!pkg.manifest.hasAction("audio.source") && !pkg.manifest.hasAction("download.source")) {
                Log.i(TAG, "loaded ${pkg.manifest.name} ${pkg.manifest.version} (no source)")
                continue
            }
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
            nextProviders[provider.providerId] = provider
            startedProviders += provider
        }
        providers = nextProviders
        engines = nextEngines
        for (provider in startedProviders) {
            pluginHost.registry.registerBuiltInProvider(provider)
            Log.i(TAG, "registered ${provider.pkg.manifest.name} ${provider.pkg.manifest.version} as ${provider.providerId}")
        }
        // The playback tracker starts over only when no running script was kept; otherwise the
        // kept scripts would get a second `start` for the song they already heard about.
        if (keptEngines.isEmpty()) tracker = OrpheonPlaybackTracker()
        _revision.value++
        OrpheonSurfaces.clear()
        if (started.isNotEmpty()) {
            val sources = startedProviders.toList()
            val sourceEngines = sources.map { it.providerId.removePrefix(PROVIDER_PREFIX) }.toSet()
            val others = started.filter { it.pkg.manifest.id !in sourceEngines }
            AppUse.whenUsed {
                Thread {
                    sources.forEach { runCatching { it.warm() } }
                    // Scripts register their event listeners when they first run, so extensions that
                    // only listen or add screens are started here too.
                    others.forEach { runCatching { it.ensureLoadedBlocking(LOAD_TIMEOUT_MS) } }
                    _revision.value++
                    startPolling()
                }.apply { isDaemon = true }.start()
            }
        }
        startPolling()
    }

    /**
     * What identifies one installed copy of a package: its version and the time its files were
     * written. Installing the same version again writes new files, so it also counts as a change.
     */
    private fun fingerprint(pkg: OrpheonPackage): String {
        val manifestFile = File(pkg.directory, "manifest.json")
        val mainFile = File(pkg.directory, pkg.manifest.main)
        return listOf(
            pkg.manifest.version,
            pkg.manifest.versionCode,
            pkg.directory.absolutePath,
            manifestFile.lastModified(),
            mainFile.length(),
            mainFile.lastModified(),
        ).joinToString("|")
    }

    /** The main script instance of every enabled extension, in install order. */
    fun mainEngines(): List<OrpheonEngine> = synchronized(this) { engines.values.toList() }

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

    /** Lets the next request reach servers of extensions that failed a moment ago (see [OrpheonProvider.retryNow]). */
    fun retryNow() = providers.values.forEach { it.retryNow() }

    /** Delivers an isolated WebView auth result back to the extension's `auth` listener. */
    fun deliverAuth(extensionId: String, payload: Map<String, Any?>) {
        providerFor(extensionId)?.clearAuthCooldown()
        engineFor(extensionId)?.emit("auth", payload)
    }

    private fun providerFor(idOrProviderId: String): OrpheonProvider? {
        val providerId = if (idOrProviderId.startsWith(PROVIDER_PREFIX)) idOrProviderId else "$PROVIDER_PREFIX$idOrProviderId"
        return providers[providerId]
    }

    /**
     * Installs a package from a `.zip` and registers it. [source] is stored with the package and
     * says where it came from; catalog installs pass [catalogSource].
     */
    fun install(zip: File, source: String = zip.name): Result<OrpheonPackage> {
        val result = store?.installZip(zip, source) ?: Result.failure(IllegalStateException("Not started"))
        return result.onSuccess(::installed)
    }

    /** Loads a package that was just installed or updated. Songs its earlier version did not have are asked for again. */
    private fun installed(pkg: OrpheonPackage) {
        SpotishitPlugins.host?.dispatcher?.forgetTrackMisses("$PROVIDER_PREFIX${pkg.manifest.id}")
        refresh()
    }

    /** The source recorded for a package installed from the signed catalog entry [entryId]. */
    fun catalogSource(entryId: String): String = "$CATALOG_SOURCE_PREFIX$entryId"

    /**
     * True when [pkg] was installed from the signed catalog. Packages installed before the source
     * was recorded this way carry the catalog download's temporary file name.
     */
    fun installedFromCatalog(pkg: OrpheonPackage): Boolean {
        val source = runCatching { File(pkg.directory, "source.txt").readText().trim() }.getOrNull() ?: return false
        return source.startsWith(CATALOG_SOURCE_PREFIX) || source.startsWith("orpheon-catalog-")
    }

    /** Downloads and installs an extension from a GitHub/GitLab/Codeberg or `.zip` address. */
    fun installFromAddress(context: Context, address: String): Result<OrpheonPackage> = runCatching {
        OrpheonInstaller.install(context, address).also(::installed)
    }

    /** Removes an extension and unregisters its provider. */
    fun remove(idOrProviderId: String) {
        store?.remove(idOrProviderId.removePrefix(PROVIDER_PREFIX))
        settings?.clear(idOrProviderId.removePrefix(PROVIDER_PREFIX))
        refresh()
    }

    /** Turns an extension on or off and rebuilds the provider set. */
    fun setEnabled(idOrProviderId: String, enabled: Boolean) {
        settings?.setEnabled(idOrProviderId.removePrefix(PROVIDER_PREFIX), enabled)
        refresh()
    }

    /**
     * Samples the player every [POLL_MS] on the main thread while an extension listens to
     * `track`, `playback` or `queue` events and music plays or is starting, and turns the samples
     * into those events ([OrpheonPlaybackTracker]). The last sample after playback stops reports
     * the pause or the end; the poll then ends, and [refresh] and [playbackChanged] start it again.
     */
    internal fun startPolling() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { startPolling() }
            return
        }
        if (pollHandler != null || !enginesPresent() || !playingOrAsked()) return
        val handler = Handler(Looper.getMainLooper())
        pollHandler = handler
        val runnable = object : Runnable {
            override fun run() {
                if (!enginesPresent()) {
                    pollHandler = null
                    return
                }
                runCatching { pollPlayback() }.onFailure { Log.w(TAG, "playback sample failed: ${it.message}") }
                if (!playingOrAsked()) {
                    pollHandler = null
                    return
                }
                handler.postDelayed(this, POLL_MS)
            }
        }
        handler.postDelayed(runnable, POLL_MS)
    }

    /** Called when playback starts or stops, so the player is sampled only while music plays. */
    @JvmStatic
    fun playbackChanged() {
        startPolling()
    }

    /** Whether the player poll is scheduled. Tests only. */
    internal val isPolling: Boolean get() = pollHandler != null

    /** True when [engine] has a listener for any of the playback events the poll produces. */
    private fun listensToPlayback(engine: OrpheonEngine): Boolean =
        engine.hasListener("track") || engine.hasListener("playback") || engine.hasListener("queue")

    private fun listeningEngines(): List<OrpheonEngine> = engines.values.filter(::listensToPlayback)

    private fun pollPlayback() {
        val listening = listeningEngines()
        if (listening.isEmpty()) return
        val context = appContext ?: return
        val events = tracker.sample(sample(context, wantsQueue = listening.any { it.hasListener("queue") }))
        if (events.isEmpty()) return
        for (event in events) {
            for (engine in listening) {
                if (engine.hasListener(event.name)) engine.emit(event.name, event.argument)
            }
        }
    }

    /** The song [currentTrack] was built for, and the tier it was built with. Main thread only. */
    private var currentSong: SongsModel? = null
    private var currentTier = ""
    private var currentTrack: Map<String, Any?> = emptyMap()

    /** The songs and tier [upcomingTracks] was built for. Main thread only. */
    private var upcomingSongs: List<SongsModel> = emptyList()
    private var upcomingTier = ""
    private var upcomingTracks: List<Map<String, Any?>> = emptyList()

    /**
     * Reads the player for [pollPlayback]. The track objects are built only when the song, the
     * upcoming songs or the quality tier changed since the last sample, because the tracker reads
     * the current track only when a song begins and the upcoming list only when it changes; the
     * upcoming songs are read only when [wantsQueue] (an extension listens to `queue`).
     */
    /** Bumped on every change of the manual queue entries, so [pendingEntries] reads them again. */
    private val manualQueueVersion = java.util.concurrent.atomic.AtomicLong()

    /** Registered once; held here because the playback queue keeps its listeners weakly. */
    private val manualQueueListener = PlaybackQueue.Listener { manualQueueVersion.incrementAndGet() }
    private var manualQueueListening = false

    /** The player list, selected song and [manualQueueVersion] that [pendingCache] was read for. */
    private var pendingForQueue: List<SongsModel>? = null
    private var pendingForSong: SongsModel? = null
    private var pendingForVersion = -1L
    private var pendingCache: List<PlaybackQueue.Entry> = emptyList()

    /**
     * The manual queue entries ("Add to queue"), read from the playback queue again only after
     * they, the player's list or the selected song changed. Reading them takes the queue's full
     * snapshot, which is too much work to repeat every [POLL_MS] while the queue stays the same.
     * Main thread.
     */
    private fun pendingEntries(queue: List<SongsModel>, song: SongsModel): List<PlaybackQueue.Entry> {
        if (!manualQueueListening) {
            PlaybackQueue.listen(manualQueueListener, true)
            manualQueueListening = true
        }
        val version = manualQueueVersion.get()
        if (pendingForQueue === queue && pendingForSong === song && pendingForVersion == version) return pendingCache
        pendingCache = PlaybackQueue.snapshot(null).pending
        pendingForQueue = queue
        pendingForSong = song
        pendingForVersion = version
        return pendingCache
    }

    private fun sample(context: Context, wantsQueue: Boolean): OrpheonPlaybackTracker.Sample {
        val now = System.currentTimeMillis()
        val elapsed = android.os.SystemClock.elapsedRealtime()
        val player = com.music.spotui.di.SongPlayer
        val state = player.currentState()
        val queue = state?.queue?.value.orEmpty()
        val index = state?.songIndex?.value ?: -1
        // Read from the player state, not the queue snapshot, because this runs every POLL_MS.
        val song = com.music.spotui.queue.QueueTools.selectedSong(queue, index, state?.songId?.value)
        if (song == null) {
            return OrpheonPlaybackTracker.Sample(null, null, -1, 0L, 0L, false, OrpheonPlaybackTracker.ORIGIN_SPOTIFY, null, emptyList(), now, elapsed)
        }
        val tier = PluginRoutes.playbackTier(context)
        if (song !== currentSong || tier != currentTier) {
            currentSong = song
            currentTier = tier
            currentTrack = OrpheonTracks.forSong(context, song, tier)
        }
        val upcoming = if (wantsQueue) {
            val next = ArrayList<SongsModel>(OrpheonPlaybackTracker.QUEUE_SIZE)
            for (entry in pendingEntries(queue, song)) {
                if (next.size == OrpheonPlaybackTracker.QUEUE_SIZE) break
                (entry.song as? SongsModel)?.let(next::add)
            }
            var at = index + 1
            // The player's index can follow the song change a moment later, so the entry after the
            // old index may be the song now playing. It is left out, so that one song change sends
            // one `queue` event instead of two (each makes listening extensions look the songs up).
            while (next.size < OrpheonPlaybackTracker.QUEUE_SIZE && at in 0 until queue.size) {
                val entry = queue[at++]
                if (entry !== song) next += entry
            }
            val same = tier == upcomingTier && next.size == upcomingSongs.size &&
                next.indices.all { next[it] === upcomingSongs[it] }
            if (!same) {
                upcomingSongs = next
                upcomingTier = tier
                upcomingTracks = next.map { OrpheonTracks.forSong(context, it, tier) }
            }
            upcomingTracks
        } else {
            emptyList()
        }
        val (origin, providerId) = origin(song)
        val duration = player.getDuration().takeIf { it > 0 } ?: song.durationMs.toLong()
        return OrpheonPlaybackTracker.Sample(
            track = currentTrack,
            key = song.url,
            queueIndex = index,
            positionMs = player.getCurrentPosition(),
            durationMs = duration,
            playing = player.isPlaying(),
            origin = origin,
            providerId = providerId,
            upcoming = upcoming,
            nowMs = now,
            elapsedMs = elapsed,
        )
    }

    /**
     * Where the current song's audio comes from, as the `origin` and `providerId` fields of
     * playback events: `download` for saved files, `local-file` for files on the device,
     * `spotify` for sources that play the catalog's own recording, `audio-source` otherwise.
     */
    private fun origin(song: SongsModel): Pair<String, String?> {
        val player = com.music.spotui.di.SongPlayer
        val label = player.currentSource
        if (label == "Downloaded") return OrpheonPlaybackTracker.ORIGIN_DOWNLOAD to null
        if (label == "Local" || song.url.startsWith("content://") || song.url.startsWith("file:")) {
            return OrpheonPlaybackTracker.ORIGIN_LOCAL_FILE to null
        }
        val serving = player.servingProviderId(song.url)
        if (serving != null) {
            if (serving.startsWith(PROVIDER_PREFIX)) return OrpheonPlaybackTracker.ORIGIN_AUDIO_SOURCE to serving
            if (PluginRoutes.isCatalogSource(serving)) return OrpheonPlaybackTracker.ORIGIN_SPOTIFY to null
            return OrpheonPlaybackTracker.ORIGIN_AUDIO_SOURCE to serving
        }
        providers.values.firstOrNull { it.displayName == label }?.let {
            return OrpheonPlaybackTracker.ORIGIN_AUDIO_SOURCE to it.providerId
        }
        return OrpheonPlaybackTracker.ORIGIN_SPOTIFY to null
    }

    /**
     * Time between two player samples. The tracker's rules (a seek is a jump of more than 3 s, a
     * song that leaves within 5 s of its end ended, `progress` per 10 s played) hold at this
     * interval, and events reach the scripts at most this much later.
     */
    private const val POLL_MS = 2_000L
    private const val LOAD_TIMEOUT_MS = 10_000L

    /**
     * Background lookup instances per stream extension on phones that are not low-end. One keeps
     * the request rate to the extension's services where it was; more instances were measured to
     * raise their error answers (HTTP 429 and 503) without finding streams sooner.
     */
    private const val LOOKUP_ENGINES = 1
}
