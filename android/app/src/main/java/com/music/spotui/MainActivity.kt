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

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.desk.Desk
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.modes.AppModes
import com.music.spotui.lyrics.ForegroundTrim
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.play.SearchBoost
import com.music.spotui.stream.GithubNudge
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.ProtectedWarmup
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.WhatsNew
import com.music.spotui.ui.notification.PlaybackService
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.UpdateNotice
import dagger.hilt.android.AndroidEntryPoint

/**
 * The single application activity.
 *
 * It prepares language, sound, theme and look before the window is created,
 * gates the splash screen on the startup content cache, connects the media
 * session and attaches the optional Spotify web player and desktop surfaces.
 */
@AndroidEntryPoint

class MainActivity : ComponentActivity() {

    private var consumedBrowserBackKey = false
    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** Intent of a home screen widget tap, consumed by [App]; null for every other launch. */
    private val widgetIntent = mutableStateOf<Intent?>(null)

    /** Optional Extensions route forwarded by [PluginsActivity] or external intents. */
    private val extensionsRoute = mutableStateOf<String?>(null)

    /** Incoming `.sxt` or `spotishit://extension/<id>` intent consumed by [App]. */
    private val externalExtensionIntent = mutableStateOf<Intent?>(null)

    /** Incoming `spotishit://tv-pair?...` QR link scanned on Mobile and consumed by [App]. */
    private val tvPairUri = mutableStateOf<String?>(null)

    private var tvModeActive = false

    private val savedMusicPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                DownloadRecognition.scheduleRefresh(this)
                if (AppModes.localEnabled(this)) LocalLibraryStore.ensureStarted(this)
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestSavedMusicAccess() }

    private fun requestSavedMusicAccess() {
        val prefs = getSharedPreferences("spotishit_music_folder", MODE_PRIVATE)
        if (LocalLibraryStore.hasAudioPermission(this) || prefs.getBoolean("asked_audio_access", false)) return
        prefs.edit().putBoolean("asked_audio_access", true).apply()
        savedMusicPermission.launch(LocalLibraryStore.audioPermission())
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen().setKeepOnScreenCondition {
            !MyApplication.startupContentCacheReady
        }
        Lang.init(this)
        SoundFx.init(this)
        ThemeStore.init(this)
        LookUi.init(this)
        super.onCreate(savedInstanceState)

        tvModeActive = com.music.spotui.tvsync.TvMode.isTv(this)
        val welcomeDone = tvModeActive || com.music.spotui.ui.onboarding.OnboardingState.isDone(this)
        SearchBoost.warm(this)
        val lowRamPhone = !tvModeActive && com.music.spotui.cache.BackgroundBudget.lowEndDevice(this)
        if (com.music.spotui.stream.DirectDeviceVerdict.unavailable(this)) {
            // The license service refuses this device's DRM module, so nothing is prepared.
        } else if (!lowRamPhone ||
            com.music.spotui.stream.PluginRoutes.sourceRows(this).firstOrNull()?.providerId ==
                com.music.spotui.plugin.host.registry.ProviderDefaults.DIRECT_ID
        ) {
            // When another source leads on a low-RAM phone, Direct prepares on demand.
            ProtectedWarmup.install(this)
        }
        if (tvModeActive) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            if (welcomeDone) {
                WhatsNew.show(this)
                GithubNudge.launched(this, savedInstanceState)
                Lang.welcome(this)
            }
            Desk.orient(this)
        }

        // On a new install the setup screen asks for notifications and saved-music access.
        if (!tvModeActive && welcomeDone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!tvModeActive && welcomeDone && savedInstanceState == null) {
            requestSavedMusicAccess()
        }

        // Connecting a controller brings the media session service up and keeps
        // playback alive in the background.
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        widgetIntent.value = intent?.takeIf { it.hasExtra(WidgetLinks.EXTRA_KIND) }
        extensionsRoute.value = intent?.getStringExtra(EXTRA_EXTENSIONS_ROUTE)
        externalExtensionIntent.value = intent?.takeIf { isExternalExtensionIntent(it) }
        tvPairUri.value = extractTvPairUri(intent)
        setContent {
            if (tvModeActive) {
                com.music.spotui.ui.tv.TvApp()
            } else {
                SpotuiTheme {
                    App(
                        widgetIntent = widgetIntent.value,
                        extensionsRoute = extensionsRoute.value,
                        onExtensionsRouteConsumed = { extensionsRoute.value = null },
                        externalExtensionIntent = externalExtensionIntent.value,
                        onExternalExtensionIntentConsumed = { externalExtensionIntent.value = null },
                        tvPairUri = tvPairUri.value,
                        onTvPairUriConsumed = { tvPairUri.value = null },
                    )
                }
            }
        }

        if (!tvModeActive) {
            Desk.attach(this)
            UpdateNotice.attach(this)
            NetworkNotice.attach(this)
        }

        // The hidden WebView must be attached after setContent so the Compose
        // content view does not replace it.
        if (AppModes.spotifyEnabled(this) && SpotifySession.spDc(this).isNotBlank()) {
            SpotifyWebPlayer.attach(this)
        }
        if (AppModes.localEnabled(this)) {
            LocalLibraryStore.ensureStarted(this)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (SpotifyWebPlayer.hideBrowser()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
    }

    /** Delivers a widget tap or Extensions route that arrives while the activity is already running. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        widgetIntent.value = intent.takeIf { it.hasExtra(WidgetLinks.EXTRA_KIND) }
        intent.getStringExtra(EXTRA_EXTENSIONS_ROUTE)?.let { extensionsRoute.value = it }
        if (isExternalExtensionIntent(intent)) {
            externalExtensionIntent.value = intent
        }
        extractTvPairUri(intent)?.let { tvPairUri.value = it }
    }

    override fun onStart() {
        SpicyPerformance.foreground(true)
        super.onStart()
        ForegroundTrim.started(this)
        SpotifyWebPlayer.onHostStarted(this)
        if (!tvModeActive) {
            com.music.spotui.cache.PredictiveCache.onForeground()
            Desk.started(true)
            UpdateNotice.started(this)
            NetworkNotice.started(this)
        }
    }

    override fun onStop() {
        if (!tvModeActive) {
            Desk.stopped(this)
            UpdateNotice.stopped()
            NetworkNotice.stopped()
        }
        SpotifyWebPlayer.onHostStopped(this)
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            NetworkNotice.refreshConnectivity()
            DownloadRecognition.ensureStarted(this)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        ForegroundTrim.interacted()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!tvModeActive) Desk.pointer(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tvModeActive && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (com.music.spotui.di.SongPlayer.isPlaying()) com.music.spotui.di.SongPlayer.pause()
                    else com.music.spotui.di.SongPlayer.play()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    com.music.spotui.di.SongPlayer.play()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    com.music.spotui.di.SongPlayer.pause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    val pos = com.music.spotui.di.SongPlayer.getCurrentPosition()
                    val dur = com.music.spotui.di.SongPlayer.getDuration().coerceAtLeast(0L)
                    com.music.spotui.di.SongPlayer.seekTo((pos + 10_000L).coerceAtMost(dur))
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    val pos = com.music.spotui.di.SongPlayer.getCurrentPosition()
                    com.music.spotui.di.SongPlayer.seekTo((pos - 10_000L).coerceAtLeast(0L))
                    return true
                }
            }
        }
        if (!tvModeActive && Desk.key(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && SpotifyWebPlayer.browserVisible) {
                consumedBrowserBackKey = true
                SpotifyWebPlayer.hideBrowser()
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && consumedBrowserBackKey) {
                consumedBrowserBackKey = false
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        SpotifyWebPlayer.detach(this)
        if (!tvModeActive) Desk.destroyed(this)
        super.onDestroy()
    }

    private fun extractTvPairUri(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        if (data.scheme.equals("spotishit", ignoreCase = true) &&
            data.host.equals("tv-pair", ignoreCase = true)
        ) {
            return data.toString()
        }
        return null
    }

    private fun isExternalExtensionIntent(intent: Intent): Boolean {
        val action = intent.action ?: return false
        if (action == Intent.ACTION_SEND) return true
        if (action != Intent.ACTION_VIEW) return false
        val data = intent.data ?: return false
        if (data.scheme.equals("spotishit", ignoreCase = true) &&
            data.host.equals("extension", ignoreCase = true)
        ) {
            return true
        }
        val type = intent.type
        if (type.equals("application/vnd.spotishit.extension", ignoreCase = true)) return true
        val path = data.path.orEmpty()
        return path.endsWith(".sxt", ignoreCase = true) ||
            data.toString().substringBefore('?').endsWith(".sxt", ignoreCase = true)
    }

    companion object {
        const val EXTRA_EXTENSIONS_ROUTE = "com.music.spotui.EXTENSIONS_ROUTE"
    }
}
