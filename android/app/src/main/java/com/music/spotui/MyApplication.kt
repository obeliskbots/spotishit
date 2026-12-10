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

package com.music.spotui

import android.app.Application
import android.content.Context
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyCanvas
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyPodcastSearchResult
import com.music.spotui.cache.PredictiveCache
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.play.SearchBoost
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.stream.PlaybackProfile
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import dagger.hilt.android.HiltAndroidApp
import io.ktor.client.plugins.DefaultRequest.DefaultRequestBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * Application entry point.
 *
 * A dedicated playback process installs the separate browser profile and does
 * no content work. The main process installs the Spotify host hooks, starts
 * YouTube's cipher support and visitor identity, and hydrates the cached
 * content used by the first frame.
 */
@HiltAndroidApp
class MyApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        /** The running application, for singletons that cannot use injection. */
        @JvmStatic
        lateinit var instance: MyApplication
            private set

        /** True once the startup content caches have been hydrated. */
        @Volatile
        var startupContentCacheReady: Boolean = false
            private set
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (!android.os.Process.isIsolated()) {
            PlaybackProfile.initialize()
            if (accountSignInProcess()) {
                // The account sign-in page keeps its cookies apart from every other web view.
                runCatching { android.webkit.WebView.setDataDirectorySuffix("spotishit_accounts") }
            }
        }
    }

    private fun accountSignInProcess(): Boolean =
        android.os.Build.VERSION.SDK_INT >= 28 &&
            com.music.spotui.accounts.AccountSignInActivity.isAccountProcess(getProcessName())

    override fun onCreate() {
        // The lock screen wallpaper process only draws; it needs none of the app's start-up work.
        val wallpaperProcess = android.os.Build.VERSION.SDK_INT >= 28 &&
            getProcessName().endsWith(":lockglow")
        if (android.os.Process.isIsolated() || PlaybackProfile.secondaryProcess() || wallpaperProcess ||
            accountSignInProcess()
        ) {
            super.onCreate()
            instance = this
            return
        }

        super.onCreate()
        instance = this
        runCatching { NetworkNotice.initialize(this) }
        com.music.spotui.diag.DiagnosticLog.start(this)
        // Extension debug reports go to Android/data/<package>/files/extension-debug, which a
        // developer can read with adb pull; exits of extension processes are read from the system
        // record as soon as the host notices them.
        com.music.spotui.plugin.host.debug.ExtensionDebug.init(getExternalFilesDir("extension-debug"))
        com.music.spotui.plugin.host.debug.ExtensionDebug.onProcessLost = {
            com.music.spotui.diag.ExtensionExitLog.report(this)
            // The system can file the exit record a moment after the connection drops.
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                { com.music.spotui.diag.ExtensionExitLog.report(this) },
                3_000L,
            )
        }
        SpotishitPlugins.initialize(this)
        // Opens the playback cache and its listening history off the main thread, then schedules
        // the start-up pass of the predictive cache.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { PredictiveCache.start(this@MyApplication) }
            NetworkNoticeStore.state.map { it.offline || it.state == NetworkState.LIMITED }
                .distinctUntilChanged().collect { constrained ->
                    if (constrained) PredictiveCache.cancelAll()
                    else PredictiveCache.onForeground()
                }
        }
        com.music.spotui.connect.ConnectManager.init(this)
        if (com.music.spotui.tvsync.TvMode.isTv(this)) {
            com.music.spotui.tvsync.PhoneDownloadCatalog.hydrate(this)
            com.music.spotui.tvsync.TvPairingServer.ensureStarted(this)
        } else {
            appScope.launch {
                com.music.spotui.tvsync.PhoneCompanionServer.startIfPaired(this@MyApplication)
            }
        }
        Spotify.hooks = HostSpotifyHooks
        // Surface Spotify REST/GQL logs to logcat for diagnosis.
        Spotify.logger = { level, msg ->
            android.util.Log.d("SpotifyREST", "[$level] $msg")
        }
        SpotifyCanvas.setLogger { level, msg ->
            android.util.Log.d("SpotifyCanvas", "[$level] $msg")
        }
        // Required by the ported YouTube streaming flow (cipher/PoToken WebViews).
        CipherDeobfuscator.initialize(this)

        // Locale and visitorData must be set or the player cannot mint a PoToken,
        // and googlevideo rejects the stream URL with HTTP 403.
        val locale = Locale.getDefault()
        YouTube.locale = YouTubeLocale(
            gl = locale.country.takeIf { it.isNotBlank() } ?: "US",
            hl = locale.language.takeIf { it.isNotBlank() } ?: "en",
        )
        appScope.launch {
            YouTube.visitorData = YouTube.visitorData().getOrNull() ?: YouTube.visitorData
        }
        // YouTube playback runs anonymously; age-gated official audio falls back
        // to matching normal YouTube uploads instead of requiring sign-in.
        YouTube.cookie = null

        appScope.launch {
            try {
                Api.hydrate(this@MyApplication)
                ProfileCache.hydrate()
            } finally {
                startupContentCacheReady = true
            }
            // Home already refreshes these feeds when it opens. On low-end phones the
            // duplicate launch-time requests compete with the first frame and cache hydration.
            if (BuildConfig.IS_TV || !com.music.spotui.cache.BackgroundBudget.lowEndDevice(this@MyApplication)) {
                val api = Api(this@MyApplication)
                launch { runCatching { api.getHomeFeed().collect {} } }
                launch { runCatching { api.getAlbums().collect {} } }
                launch { runCatching { api.getArtists().collect {} } }
            }
        }
    }

    /**
     * Host implementation of the Spotify client extension points.
     *
     * Catalog requests carry the selected language. A prefetched podcast search
     * is consumed when one is ready, and a changed access token lets the playback
     * account coordinator offer its optional setup.
     */
    private object HostSpotifyHooks : SpotifyHooks {
        override fun configureCatalogRequest(request: DefaultRequestBuilder) {
            Lang.headers(request)
        }

        @Suppress("UNCHECKED_CAST")
        override fun takePrefetchedPodcastSearch(
            query: String,
            limit: Int,
        ): Result<SpotifyPodcastSearchResult>? =
            SearchBoost.take(query, limit)
                ?.firstOrNull() as? Result<SpotifyPodcastSearchResult>

        override suspend fun catalogQuery(
            operationName: String,
            variables: JsonObject,
            uncached: suspend () -> JsonObject,
        ): JsonObject = uncached()

        override fun accessTokenChanged() {
            PlaybackAccounts.primaryAvailable()
        }

        override fun recordNetworkRequest(category: String, detail: String, statusCode: Int) {
            com.music.spotui.stream.PlaybackStart.auditNetworkRequest(category, detail, statusCode)
        }
    }
}
