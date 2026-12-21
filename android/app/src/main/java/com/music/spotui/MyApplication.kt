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

/**
 * Application entry point.
 *
 * A dedicated playback process installs the separate browser profile and does
 * no content work. The main process installs the Spotify host hooks, gives
 * YouTube's cipher support its context, and hydrates the cached content used
 * by the first frame.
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
            // The account sign-in process shows its brief messages in the same notice pill.
            if (accountSignInProcess()) {
                com.music.spotui.ui.motion.QuickMotion.install(this)
                com.music.spotui.update.AppNotice.install(this)
            }
            return
        }

        super.onCreate()
        instance = this
        // Animations run at half their default length; set before any window or Compose view opens.
        com.music.spotui.ui.motion.QuickMotion.install(this)
        com.music.spotui.update.AppNotice.install(this)
        com.music.spotui.orpheon.OrpheonAuthHost.install(this)
        // Data mode first: with "Start offline" on, nothing below may reach the internet.
        com.music.spotui.net.DataMode.init(this)
        // The transition style decides whether each new player keeps its transition processor,
        // so it is read before the first player is built.
        com.music.spotui.automix.Transitions.refresh(this)
        com.metrolist.innertube.InnerTube.networkAllowed = { !com.music.spotui.net.DataMode.offlineNow() }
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
        // Bit-perfect USB output follows DACs being plugged in and out while it is on.
        if (com.music.spotui.audio.BitPerfect.isEnabled(this)) com.music.spotui.audio.BitPerfect.init(this)
        // Replay: the listening record (monthly files in filesDir/listening), the artist picture and
        // genre cache, and the sampler that feeds both from the player every few seconds.
        com.music.spotui.replay.stats.ListeningStats.init(this)
        com.music.spotui.replay.stats.ArtistFacts.init(this)
        com.music.spotui.replay.PlaybackObserver.start(this)
        // The resume position of the playing track is saved from the same sampler.
        com.music.spotui.di.ResumePoint.attach()
        // Last.fm and ListenBrainz: listens counted from the same sampler, queued in filesDir/scrobble.
        com.music.spotui.scrobble.Scrobbler.start(this)
        // Spotishit for Wear OS: publishes the playing song to a paired watch running the watch app.
        runCatching { com.music.spotui.wear.WearHook.start(this) }
        // New releases from followed artists: a periodic job, checked about twice a day.
        runCatching { com.music.spotui.releases.NewReleases.schedule(this) }
        // Like changes: stored first and sent by one worker, at once or when the phone is online again.
        runCatching { com.music.spotui.data.api.LikeQueue.start(this) }
        // Playlists kept downloaded: a periodic job that downloads their new songs.
        runCatching { com.music.spotui.downloads.KeptDownloadSync.schedule(this) }
        // Automatic settings backup to a file the listener chose: a daily job.
        runCatching { com.music.spotui.stream.AutoBackup.schedule(this) }
        // Thermal status: background caching and moving backgrounds ease off while the phone is hot.
        runCatching { com.music.spotui.cache.ThermalGuard.install(this) }
        // Opens the playback cache and its listening history off the main thread, then schedules
        // the start-up pass of the predictive cache.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Offline mode keeps the image loader on its caches.
            com.music.spotui.net.OfflineGlide.install(this@MyApplication)
            runCatching { PredictiveCache.start(this@MyApplication) }
            // A limited state caused only by slow extensions keeps caching on: the connection has
            // room, and a cached copy is what spares the listener the next slow start.
            NetworkNoticeStore.state.map { it.offline || (it.state == NetworkState.LIMITED && !it.slowSourceOnly) }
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

        // The YouTube client's locale, anonymous mode and visitor data are set up on the first
        // YouTube lookup (com.music.spotui.net.YouTubeSession), not at every start.

        appScope.launch {
            try {
                Api.hydrate(this@MyApplication)
                ProfileCache.hydrate()
            } finally {
                startupContentCacheReady = true
            }
            // Home already refreshes the Home feed when it opens. On low-end phones the
            // duplicate launch-time request competes with the first frame and cache hydration;
            // albums and artists are only needed as fallbacks if the Home feed fails.
            if (BuildConfig.IS_TV || !com.music.spotui.cache.BackgroundBudget.lowEndDevice(this@MyApplication)) {
                val api = Api(this@MyApplication)
                launch { runCatching { api.getHomeFeed().collect {} } }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            runCatching { com.music.spotui.stream.LookUi.trimMemory() }
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            runCatching { com.music.spotui.ui.widget.WidgetArt.clearMemory() }
            runCatching { com.music.spotui.lyrics.SpicyArt.trim() }
            runCatching { com.music.spotui.lyrics.SpicyData.trim() }
            runCatching { com.music.spotui.stream.LookUi.trimMemory() }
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

        override fun networkAllowed(): Boolean = !com.music.spotui.net.DataMode.offlineNow()
    }
}
