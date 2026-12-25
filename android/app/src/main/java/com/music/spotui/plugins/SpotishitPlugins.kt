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
package com.music.spotui.plugins

import android.app.Application
import android.content.Context
import android.os.Looper
import com.music.spotui.BuildConfig
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.cache.PreparedSongs
import com.music.spotui.connect.SharedPreferencesConnectStorage
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.net.DataMode
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.dispatch.DispatcherEvent
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DirectProvider
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.stream.PlaybackDownloadAuth
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.youtube.BuiltInYouTube
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Application-scoped plugin host.
 *
 * [initialize] is called once from the main-process startup. It creates and starts the
 * [PluginHost] (discovery, trust storage and package monitoring) and then installs a
 * [PluginProviderBridge] as [ProviderBridge.current], so Settings rows and provider checks read
 * the installed plugins. Until [initialize] runs, [ProviderBridge.current] keeps its
 * unavailable defaults.
 */
object SpotishitPlugins {
    /** Idle window for extensions that are not serving playback while the app is hidden. */
    private const val BACKGROUND_IDLE_UNBIND_MS = 60_000L

    /**
     * Idle window, while Spotishit is shown, for extensions that are not serving playback (for
     * example one that was asked in parallel during a tap and lost, one that only filled the
     * playback cache, or one that only received prefetch offers). The extension serving playback
     * keeps the host's full window. Each extension process takes about 10 MB or more, so one
     * that is not needed is closed after a minute without calls.
     */
    private const val FOREGROUND_IDLE_UNBIND_MS = 60_000L

    /** Idle windows in the battery saving modes ([com.music.spotui.power.PowerMode.saving]). */
    private const val SAVER_FOREGROUND_IDLE_UNBIND_MS = 45_000L
    private const val SAVER_BACKGROUND_IDLE_UNBIND_MS = 30_000L

    /**
     * Most extensions kept bound at once (see PluginBindingManager.boundSessionLimit); extensions
     * that are working do not count against it being exceeded. Each extension runs in its own
     * process of roughly 100 to 135 MB.
     */
    private const val BOUND_EXTENSION_LIMIT = 3
    private const val LOW_END_BOUND_EXTENSION_LIMIT = 2

    /**
     * With Data saver or battery saving on, the time a source has before the next one is asked for
     * the same song as well. Each of them fetches the song, so the next one only helps when the
     * first one hangs.
     */
    private const val SAVER_HEDGE_MS = 6_000L

    /** The same time on a weak connection, whose bandwidth the sources share. */
    private const val WEAK_CONNECTION_HEDGE_MS = 8_000L

    /**
     * The time a source has before a tap asks the next one as well (see
     * PluginDispatcher.hedgeDelayOverride), or null for the host's usual one. Without a connection
     * the sources are asked one after another.
     */
    internal fun hedgeDelayMs(offline: Boolean, weakConnection: Boolean, saving: Boolean): Long? = when {
        offline -> 0L
        weakConnection -> WEAK_CONNECTION_HEDGE_MS
        saving -> SAVER_HEDGE_MS
        else -> null
    }

    /** Most lookups one tap keeps in progress at once (see PluginDispatcher.maxParallelLookups). */
    private const val PARALLEL_LOOKUP_LIMIT = 2

    /**
     * How long after its last stream for playback (a tap or the next song) an extension still
     * counts as serving playback. Streams it supplied only for the playback cache do not count.
     */
    private const val BACKGROUND_SERVING_WINDOW_MS = 15L * 60_000L

    /** Least time between two background lookups at one extension (see PluginDispatcher.backgroundSpacingMs). */
    private const val BACKGROUND_SPACING_MS = 2_500L

    /**
     * Pause after which, while Spotishit stays hidden, the extension that served the paused song
     * gets the background idle window as well. The song resumes from the player's buffer and the
     * playback cache; the extension is opened again when the next song needs it.
     */
    const val PAUSED_IDLE_AFTER_MS = 120_000L

    /**
     * The idle window for an extension, or null for the host's full window. [sourceAtMs] is when
     * it last supplied a stream for playback ([com.music.spotui.plugin.host.dispatch.PluginDispatcher.lastPlaybackSourceAtMs]),
     * [copySinceMs] when the playing song began, if it plays from a copy ([CopyPlays]), so that only an
     * extension which prepared the next song meanwhile still serves playback, [hiddenPauseMs] how long playback has been paused while Spotishit is hidden (0 when it is
     * not paused or not hidden), and [playing] whether the player plays now.
     */
    internal fun idleWindowMs(
        sourceAtMs: Long?,
        nowMs: Long,
        shown: Boolean,
        hiddenPauseMs: Long,
        playing: Boolean,
        saving: Boolean,
        copySinceMs: Long? = null,
    ): Long? {
        val servingPlayback = sourceAtMs != null && nowMs - sourceAtMs < BACKGROUND_SERVING_WINDOW_MS &&
            (copySinceMs == null || sourceAtMs >= copySinceMs)
        val longPause = hiddenPauseMs >= PAUSED_IDLE_AFTER_MS || (!shown && hiddenPauseMs == 0L && !playing)
        return when {
            servingPlayback && !longPause -> null
            shown -> if (saving) SAVER_FOREGROUND_IDLE_UNBIND_MS else FOREGROUND_IDLE_UNBIND_MS
            else -> if (saving) SAVER_BACKGROUND_IDLE_UNBIND_MS else BACKGROUND_IDLE_UNBIND_MS
        }
    }

    /**
     * Re-applies the extension idle windows after the app was shown or hidden, the screen turned
     * on or off, or a song began to play from a copy. Safe to call from any thread and before the host has started.
     */
    @JvmStatic
    fun refreshIdleWindows() {
        runCatching { started?.bindingManager?.refreshIdleUnbind() }
    }

    /**
     * Forgets which songs the extensions that work with the listener's Spotify accounts could not
     * play, because an account was added or changed. Safe to call before the host has started.
     */
    fun accountsChanged() {
        val host = started ?: return
        for (plugin in host.catalog.plugins.value) {
            if (plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) }) {
                host.dispatcher.forgetTrackMisses(plugin.pluginId)
            }
        }
    }

    @Volatile
    private var started: PluginHost? = null

    /** The started host, or `null` before [initialize] has run in this process. */
    val host: PluginHost? get() = started

    /**
     * Creates and starts the plugin host, then installs the provider bridge. Repeated calls
     * keep the first host.
     *
     * @param application the application whose context the host keeps (application scope only)
     */
    /**
     * True when asking the user to sign in to [extensionId] would not help: the extension served
     * another track recently, or it uses the host's Spotify account, account sharing is allowed and
     * the host holds a session for it. A sign-in refusal then concerns a single track.
     */
    @JvmStatic
    fun signInWouldNotHelp(context: Context, extensionId: String): Boolean {
        val host = started ?: return false
        if (runCatching { host.dispatcher.servedRecently(extensionId) }.getOrDefault(false)) return true
        val plugin = runCatching { host.catalog.findById(extensionId) }.getOrNull() ?: return false
        val usesHostSpotify = plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) }
        val sharingAllowed = context.applicationContext
            .getSharedPreferences("spotishit_extensions", Context.MODE_PRIVATE)
            .getBoolean("allow_host_accounts", false)
        val sessionPresent = runCatching { PlaybackDownloadAuth.snapshot().isNotBlank() }.getOrDefault(false)
        return usesHostSpotify && sharingAllowed && sessionPresent
    }

    @JvmStatic
    @Synchronized
    fun initialize(application: Application) {
        if (started != null) return
        val dangerousHost = SpotishitDangerousHostImpl(application)
        lateinit var created: PluginHost
        val extPrefs = application.getSharedPreferences("spotishit_extensions", Context.MODE_PRIVATE)
        val playbackClientToken = ClientTokenClient(
            store = SharedPreferencesConnectStorage(
                application.getSharedPreferences("spotishit_host_spotify", Context.MODE_PRIVATE),
            ),
            clientId = ClientTokenClient.ANDROID_CLIENT_ID,
            softwareVersion = "9.2.0.2053",
        )
        val introCache = HostIntroCache(File(application.cacheDir, "ext-intros"))
        val lastForceRefreshMs = java.util.concurrent.atomic.AtomicLong(0L)
        val resolveCredentials: (Boolean, Boolean) -> Pair<String, String> = { forceRefresh, hostAccountOnly ->
            val offMain = Looper.myLooper() != Looper.getMainLooper()
            if (forceRefresh && offMain) {
                val now = System.currentTimeMillis()
                val prev = lastForceRefreshMs.get()
                if (now - prev >= 15_000L && lastForceRefreshMs.compareAndSet(prev, now)) {
                    SpotifyTokenProvider.invalidateReadToken()
                    runCatching {
                        runBlocking(Dispatchers.IO) {
                            withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(application) }
                        }
                    }
                }
            }
            var bearer = PlaybackDownloadAuth.snapshot()
            if (bearer.isBlank() && offMain) {
                runCatching {
                    runBlocking(Dispatchers.IO) {
                        withTimeoutOrNull(6_000L) { SpotifyTokenProvider.ensureToken(application) }
                    }
                }
                bearer = PlaybackDownloadAuth.snapshot()
                    .ifBlank { com.metrolist.spotify.Spotify.accessToken.orEmpty() }
            }
            // Host-account web extensions (such as NoteBurner) send desktop WebPlayer user-agent
            // and app-version headers; supplying an Android WebView client-token from
            // ProtectedWebAuth or an Android Connect client-token causes Spotify's license endpoint
            // to reject the mismatched pair. Returning blank lets the extension request a
            // consistent WebPlayer client-token matching its own headers.
            val clientToken = if (hostAccountOnly) {
                ""
            } else {
                protectedClientToken(bearer).ifBlank { playbackClientToken.getOrFetch().orEmpty() }
            }
            android.util.Log.d(
                "PluginCredentials",
                "source forceRefresh=$forceRefresh hostAccountOnly=$hostAccountOnly " +
                    "bearerPresent=${bearer.isNotBlank()} bearerLength=${bearer.length} " +
                    "clientTokenPresent=${clientToken.isNotBlank()} clientTokenLength=${clientToken.length}",
            )
            bearer to clientToken
        }
        val tokenBroker = SpotifyServiceAccessTokenBroker(
            catalog = { started?.catalog },
            trustStore = { started?.trustStore },
            grants = PluginCredentialGrantStore(application),
            credentials = { resolveCredentials(false, false) },
            allowHostAccounts = { extPrefs.getBoolean("allow_host_accounts", false) },
            sessionExtras = { buildSpotifySessionExtras(application) },
            credentialsForRequest = resolveCredentials,
            hostAccountFor = { pluginId, forceRefresh -> hostAccountFor(application, pluginId, forceRefresh) },
        )
        val lowEnd = BackgroundBudget.lowEndDevice(application)
        created = PluginHost(
            context = application,
            builtInProviders = listOf(DirectProvider()),
            dangerousHostProvider = { dangerousHost },
            timeoutConfig = HostTimeoutConfig(
                bindConnectTimeoutMs = if (lowEnd) 12_000L else 8_000L,
                getPluginInfoTimeoutMs = if (lowEnd) 5_000L else 4_000L,
                initializeTimeoutMs = if (lowEnd) 5_000L else 4_000L,
                matchTappedTimeoutMs = if (lowEnd) 6_000L else HostTimeoutConfig.DEFAULT_MATCH_TAPPED_MS,
                idleUnbindTimeoutMs = 300_000L,
                // A tap plays a cached copy from a later source after 250 ms instead of waiting
                // on an uncached lookup, and asks the next external source in parallel once a
                // cold lookup has run for 100 ms (600 ms on low-end phones).
                instantFallbackGraceMs = 250L,
                coldHedgeDelayMs = if (lowEnd) 600L else 100L,
                // Strict source order on an interactive tap: every extension ahead of Direct
                // gets its full match time. A second source (Sidify after NoteBurner) still gets
                // its turn, and a cold resolve can finish before Direct starts. 0 turns the
                // shared budget off.
                extensionLookupBudgetMs = 0L,
                // When two extensions stand next to each other in the order (NoteBurner then
                // Sidify), a tap asks the second one too once the first has been working for
                // 2 s without an answer. The first playable answer is used. NoteBurner usually
                // answers within 2 s when it has the track, while its refusals can take 3 to 5 s,
                // which the tap no longer waits out before Sidify starts.
                extensionHedgeDelayMs = 2_000L,
            ),
            tokenBroker = tokenBroker,
            mediaCacheWarmer = introCache,
            metadataResolver = { track -> PluginRoutes.resolveIdentity(track) },
            hostLocaleProvider = { Locale.getDefault().toLanguageTag() },
            hostAppVersionProvider = { BuildConfig.VERSION_NAME },
            appDataSaver = { DataMode.mode() == DataMode.SAVER },
        )
        created.dispatcher.prefetchAllowedForPlugin = { plugin, _ ->
            val suppressed = com.music.spotui.stream.PlaybackStart.shouldSuppressPluginPrefetch(
                application,
                plugin.pluginId,
            )
            // Smart Cache follows playback order. Avoid binding a cold external fallback just
            // to send it the same speculative rows while an earlier source can fill the cache.
            // In the battery saving modes no extension process is started for prefetching.
            val saving = com.music.spotui.power.PowerMode.saving(application)
            !suppressed && ((!lowEnd && !saving) || created.bindingManager.isBound(plugin.pluginId) ||
                (!saving && BackgroundBudget.mayStartExternalForPrefetch(application) &&
                    !hasEarlierCacheSource(application, plugin.pluginId)))
        }
        created.dispatcher.keepsOpenings = { pluginId -> pluginId == ProviderDefaults.NOTEBURNER_ID }
        created.dispatcher.preparedSongRoom = { pluginId -> PreparedSongs.room(application, pluginId) }
        created.dispatcher.opensFromCache = { pluginId, track -> PlaybackCache.holdsOpening(application, pluginId, track) }
        // A prefetch offer starts at most the first extension that would serve it; the ones after
        // it receive offers only while a tap has already started them.
        created.dispatcher.prefetchStartsFallbacks = false
        // A tap keeps at most two lookups in progress at once, so asking the lossless sources
        // together (or the next extension after a slow one) starts at most two processes at a
        // time; when one of them refuses, the next source joins at its usual time.
        created.dispatcher.maxParallelLookups = PARALLEL_LOOKUP_LIMIT
        // Idle extensions beyond this number are closed when another one is bound.
        created.bindingManager.boundSessionLimit = if (lowEnd) LOW_END_BOUND_EXTENSION_LIMIT else BOUND_EXTENSION_LIMIT
        SpotifyAccountPool.install(application)
        // Direct playback uses the account the accounts list chooses for it.
        SpotifyAccountPool.syncDirectAsync(application)
        // A rate limit on an extension that uses the Spotify session moves it to another of
        // the listener's accounts when one is free; the host then holds it back only briefly.
        created.dispatcher.rateLimitRedirect = { pluginId, retryAfterMs ->
            val plugin = created.catalog.findById(pluginId)
            if (plugin != null && plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) }) {
                SpotifyAccountPool.onRateLimited(pluginId, plugin.displayName, retryAfterMs)
            } else {
                null
            }
        }
        // On a weak connection (the "Shitty connection" notice) the next extension is asked late:
        // it shares the little bandwidth there is with the extension that is already working. When
        // only the extensions are slow (the "Slow extension" notice) the connection has room, and
        // asking the next one early is what makes the start faster, so the normal hedge stays on.
        // The battery saving modes and Data saver also leave a song to one source while it is quick.
        created.dispatcher.hedgeDelayOverride = {
            val network = com.music.spotui.update.NetworkNoticeStore.state.value
            hedgeDelayMs(
                offline = network.offline,
                weakConnection = network.state == com.music.spotui.update.NetworkState.LIMITED && !network.slowSourceOnly,
                saving = com.music.spotui.power.PowerMode.saving(application) || DataMode.saverNow(application),
            )
        }
        // Spotify can refuse a licence on one account and grant it on another, so a tap that one
        // account refused is asked again on the listener's other accounts before the next source.
        created.dispatcher.accountRefusalRedirect = { pluginId, tried ->
            val plugin = created.catalog.findById(pluginId)
            plugin != null &&
                plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) } &&
                SpotifyAccountPool.moveAfterRefusal(pluginId, tried)
        }
        SpotifyAccountPool.onSuggestMoreAccounts = { name, waitMs ->
            ExtensionEvents.emit(ExtensionEvent.MoreAccountsSuggested(name, (waitMs / 1000L).toInt()))
        }
        // While Spotishit is hidden or the screen is off, an extension that has not supplied a
        // stream for playback in the last 15 minutes is closed after 60 s without calls instead
        // of 5 minutes (one that only filled the playback cache counts as not serving),
        // which ends its process sooner. The extension that serves the playing and the next
        // song keeps the full window, so its stream and the next skip are unaffected, until
        // playback has stayed paused for PAUSED_IDLE_AFTER_MS. An extension that still produces a
        // stream holds a lease and is not closed by any window.
        // Nothing playing while hidden counts as a long pause as well, also when nothing has played
        // since Spotishit was hidden (a song restored paused at start-up has no pause start). While
        // Spotishit is shown, an extension that is not serving playback is closed after 1 minute
        // without calls. In the battery saving modes the windows are shorter: 45 s on screen,
        // 30 s while hidden.
        created.bindingManager.idleUnbindPolicy = { pluginId ->
            val shown = com.music.spotui.lyrics.SpicyPerformance.analyze()
            idleWindowMs(
                sourceAtMs = created.dispatcher.lastPlaybackSourceAtMs(pluginId),
                nowMs = System.nanoTime() / 1_000_000L,
                shown = shown,
                hiddenPauseMs = com.music.spotui.lyrics.BackgroundMemory.hiddenPauseMs(),
                playing = com.music.spotui.di.SongPlayer.currentState()?.playingState?.value != false,
                saving = com.music.spotui.power.PowerMode.saving(application),
                copySinceMs = CopyPlays.sinceMs,
            )
        }
        // "Wait for slow extensions" (Downloads settings) gives each extension longer per download.
        com.music.spotui.downloads.DownloadPatience.apply(application, created)
        // Follow my order exactly and Find the best quality (Order tab of the extension store).
        com.music.spotui.extensions.SourceRules.install(application, created.dispatcher)
        // Background lookups reach each extension at most once every 2.5 s (every 10 s for an hour
        // after it reported a rate limit), so preparing a screen of songs is not a burst of requests.
        created.dispatcher.backgroundSpacingMs = BACKGROUND_SPACING_MS
        started = created
        created.start()
        // Orpheon JavaScript extensions become built-in stream and download providers here, so a
        // first tap can already route to one of them.
        OrpheonRuntime.initialize(application, created, introCache)
        created.loadApprovedDangerousPlugins()
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        BuiltInYouTube.install(application, created.catalog, created.registry, hostScope)
        // No extension process is started at launch. The first extension in the order is started
        // when a list of songs is shown (its prefetch offer) or when a song is played, which is
        // when it is needed, so a launch that plays nothing starts no extension process.
        hostScope.launch {
            created.dispatcher.events.collect { event ->
                if (event is DispatcherEvent.SignInNeeded &&
                    com.music.spotui.extensions.AutomaticChecks.applies(runCatching { created.catalog.findById(event.pluginId) }.getOrNull())
                ) {
                    // A browser check needs no account: run it out of sight instead of asking the
                    // listener to sign in.
                    com.music.spotui.extensions.AutomaticChecks.runQuietly(application, event.pluginId)
                } else if (event is DispatcherEvent.SignInNeeded) {
                    ExtensionEvents.emit(
                        ExtensionEvent.SignInNeeded(
                            extensionId = event.pluginId,
                            extensionName = event.displayName,
                            trackKey = event.trackKey,
                        ),
                    )
                }
            }
        }
        ProviderBridge.install(PluginProviderBridge(created))
    }

    /**
     * Chooses the Spotify account for one host-account request of [pluginId]: the primary
     * account or one added in Settings > Spotify accounts ([SpotifyAccountPool]).
     */
    private fun hostAccountFor(application: Application, pluginId: String, forceRefresh: Boolean): HostAccountChoice =
        when (val pick = SpotifyAccountPool.pick(application, pluginId)) {
            SpotifyAccountPool.Pick.Main -> {
                SpotifyAccountPool.noteIssued(pluginId, SpotifyAccountPool.MAIN_ID)
                HostAccountChoice.Main(SpotifyAccountPool.MAIN_ID)
            }
            SpotifyAccountPool.Pick.None -> HostAccountChoice.Unavailable
            is SpotifyAccountPool.Pick.Added -> {
                val credential = SpotifyAccountPool.credential(application, pluginId, pick.id, forceRefresh)
                if (credential == null) {
                    // The added account has no token yet (or Spotify refused it); the primary
                    // account serves this request unless the listener left it out.
                    if (SpotifyAccountPool.excludeMain(application)) {
                        HostAccountChoice.Unavailable
                    } else {
                        SpotifyAccountPool.noteIssued(pluginId, SpotifyAccountPool.MAIN_ID)
                        HostAccountChoice.Main(SpotifyAccountPool.MAIN_ID)
                    }
                } else {
                    HostAccountChoice.Added(credential.accountKey, credential.bearer, credential.cookieHeader)
                }
            }
        }

    private fun hasEarlierCacheSource(application: Application, pluginId: String): Boolean {
        if (!com.music.spotui.cache.CacheSettings.smartPrefetch(application) ||
            !com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled(application)
        ) return false
        return PluginRoutes.sourceRows(application)
            .takeWhile { it.providerId != pluginId }
            .any { OrpheonRuntime.streamProvider(it.providerId)?.isPaused() == false }
    }

    private fun buildSpotifySessionExtras(application: Application): Map<String, String> {
        val spDc = PlaybackAccounts.cookie(application).ifBlank { SpotifySession.spDc(application) }
        val spKey = PlaybackAccounts.keyCookie(application).ifBlank { SpotifySession.spKey(application) }
        val cookies = buildList {
            if (spDc.isNotBlank()) add("sp_dc=$spDc")
            if (spKey.isNotBlank()) add("sp_key=$spKey")
        }.joinToString("; ")
        val extras = mutableMapOf<String, String>()
        if (cookies.isNotBlank()) extras[PluginContract.ExtraKeys.EXTENSION_AUTH_COOKIES] = cookies
        // The client token the web player sent with this session pairs with its bearer. Extensions
        // that redeem a licence send it as received instead of asking Spotify for another token.
        val captured = protectedClientToken(PlaybackDownloadAuth.snapshot())
        if (captured.isNotBlank()) {
            extras[PluginContract.ExtraKeys.EXTENSION_AUTH_CLIENT_TOKEN] = captured
        }
        android.util.Log.d(
            "PluginCredentials",
            "host session clientTokenPresent=${captured.isNotBlank()} clientTokenLength=${captured.length}",
        )
        return extras
    }

    private fun protectedClientToken(bearer: String): String {
        if (bearer.isBlank()) return ""
        return try {
            val auth = Class.forName("com.music.spotui.stream.ProtectedWebAuth")
            val current = auth.getDeclaredMethod("current", String::class.java).apply { isAccessible = true }
            val state = current.invoke(null, bearer) ?: return ""
            state.javaClass.getDeclaredField("clientToken").apply { isAccessible = true }
                .get(state) as? String ?: ""
        } catch (_: Throwable) {
            ""
        }
    }
}
