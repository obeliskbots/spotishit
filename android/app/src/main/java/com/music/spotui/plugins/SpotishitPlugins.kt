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

import com.music.spotui.plugin.host.registry.ProviderDefaults
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Looper
import com.music.spotui.BuildConfig
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.connect.SharedPreferencesConnectStorage
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.dispatch.DispatcherEvent
import com.music.spotui.plugin.host.media.HostIntroCache
import com.music.spotui.stream.DirectProvider
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.stream.PlaybackDownloadAuth
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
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
        )
        created.dispatcher.prefetchAllowedForPlugin = { plugin, _ ->
            val suppressed = com.music.spotui.stream.PlaybackStart.shouldSuppressPluginPrefetch(
                application,
                plugin.pluginId,
            )
            // Smart Cache follows playback order. Avoid binding a cold external fallback just
            // to send it the same speculative rows while an earlier source can fill the cache.
            !suppressed && (!lowEnd || created.bindingManager.isBound(plugin.pluginId) ||
                (BackgroundBudget.mayStartExternalForPrefetch(application) &&
                    !hasEarlierCacheSource(application, plugin.pluginId)))
        }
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
        // On a weak connection (the "Shitty connection" notice) the next extension is not asked in
        // parallel: it would share the little bandwidth there is with the extension that is
        // already working, so each one waits its turn instead.
        created.dispatcher.hedgeDelayOverride = {
            val network = com.music.spotui.update.NetworkNoticeStore.state.value
            if (network.offline || network.state == com.music.spotui.update.NetworkState.LIMITED) 0L else null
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
        created.bundleRepository.uninstall(ProviderDefaults.RETIRED_OCTAVE_ID)
        started = created
        created.start()
        // Orpheon JavaScript extensions become built-in stream and download providers before the
        // warm-up below, so a first tap can already route to one of them.
        OrpheonRuntime.initialize(application, created, introCache)
        created.loadApprovedDangerousPlugins()
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        hostScope.launch {
            runCatching {
                // Only the first external extension in the play order is started ahead of time.
                // On low-end devices a built-in source can serve playback without starting an extra process.
                created.dispatcher.warmUpStreamProviders(
                    qualityTier = PluginRoutes.playbackTier(application),
                    maxProviders = 1,
                    warmFallbacks = !lowEnd,
                )
            }
        }
        hostScope.launch {
            created.dispatcher.events.collect { event ->
                if (event is DispatcherEvent.SignInNeeded) {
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
