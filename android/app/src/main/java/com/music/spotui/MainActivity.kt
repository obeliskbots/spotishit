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
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import com.music.spotui.auto.CarDevice
import com.music.spotui.auto.CarDriving
import com.music.spotui.auto.CarLook
import com.music.spotui.auto.CarSignIn
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.lyrics.ForegroundTrim
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.modes.AppModes
import com.music.spotui.play.SearchBoost
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.GithubNudge
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LanguagePicker
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.ProtectedWarmup
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.ThemeStore
import com.music.spotui.stream.WhatsNew
import com.music.spotui.ui.AppWindow
import com.music.spotui.ui.SpotifyAgain
import com.music.spotui.ui.components.PartialComposeView
import com.music.spotui.ui.notification.PlaybackService
import com.music.spotui.ui.theme.SpotuiTheme
import com.music.spotui.ui.widget.WidgetLinks
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.UpdateNotice
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The single application activity.
 *
 * It prepares language, sound, theme and look before the window is created,
 * gates the splash screen on the startup content cache, connects the media
 * session and attaches the optional Spotify web player.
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

    /** Incoming `spotishit://tv-pair?...` or `spotishit://pc-link?...` QR link scanned on Mobile and consumed by [App]. */
    private val pairUri = mutableStateOf<String?>(null)

    private var tvModeActive = false

    /** In a car that runs Android itself this activity holds the sign-in and the settings only (see [CarDevice]). */
    private var inCar = false

    @Inject
    lateinit var currentSongState: CurrentSongState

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

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        Lang.layOut(this, base)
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
        com.music.spotui.ui.theme.AppFonts.load(this)
        com.music.spotui.vibes.PageStyles.load(this)
        com.music.spotui.vibes.Vibes.load(this)
        inCar = CarDevice.isCar(this)
        if (inCar) CarLook.wear(this)
        super.onCreate(savedInstanceState)
        val restoreSession = SessionStartup.begin(this, currentSongState)
        // Before Android 9 the volume keys set the ringer while nothing plays.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) volumeControlStream = AudioManager.STREAM_MUSIC

        tvModeActive = com.music.spotui.tvsync.TvMode.isTv(this)
        if (inCar) CarDriving.watch(application)
        val onPhone = !tvModeActive && !inCar
        val welcomeDone = tvModeActive || com.music.spotui.ui.onboarding.OnboardingState.isDone(this)
        SearchBoost.warm(this)
        // The record of covers shown before is read off the main thread before the first cover asks.
        com.music.spotui.ui.components.ArtworkSeen.preload(this)
        val lowRamPhone = !tvModeActive && com.music.spotui.cache.BackgroundBudget.lowEndDevice(this)
        if (!lowRamPhone ||
            com.music.spotui.stream.PluginRoutes.sourceRows(this).firstOrNull()?.providerId ==
                com.music.spotui.plugin.host.registry.ProviderDefaults.DIRECT_ID
        ) {
            // When another source leads on a low-RAM phone, Direct prepares on demand.
            ProtectedWarmup.install(this)
        }
        if (tvModeActive) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else if (onPhone) {
            if (welcomeDone) {
                WhatsNew.launched(this, savedInstanceState)
                GithubNudge.launched(this, savedInstanceState)
                LanguagePicker.welcome(this)
            }
            AppWindow.orient(this)
        }

        // On a new install the setup screen asks for notifications and saved-music access. Installs
        // that never saw that screen are asked once here; a refusal on either is not asked again.
        if (onPhone && welcomeDone && savedInstanceState == null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED &&
            !com.music.spotui.ui.onboarding.OnboardingState.notificationsAsked(this)
        ) {
            com.music.spotui.ui.onboarding.OnboardingState.markNotificationsAsked(this)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!tvModeActive && welcomeDone && savedInstanceState == null && (onPhone || AppModes.localEnabled(this))) {
            requestSavedMusicAccess()
        }

        // Connecting a controller brings the media session service up and keeps
        // playback alive in the background.
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        // An activity created again from saved state (after the system or HiddenUiRelease released
        // it) keeps its navigation state; its launch intent was handled by the first instance.
        val launchIntent = if (savedInstanceState == null) intent else null
        widgetIntent.value = launchIntent?.takeIf { it.hasExtra(WidgetLinks.EXTRA_KIND) }
        extensionsRoute.value = launchIntent?.getStringExtra(EXTRA_EXTENSIONS_ROUTE)
        externalExtensionIntent.value = launchIntent?.takeIf { isExternalExtensionIntent(it) }
        pairUri.value = extractPairUri(launchIntent)
        openCatchupIfAsked(launchIntent)
        logInIfAsked(launchIntent)
        openRoomIfAsked(launchIntent)
        restoreSession()
        if (onPhone && welcomeDone) com.music.spotui.device.PlayOnOpen.opened(this, launchIntent)
        if (tvModeActive) {
            setContentView(PartialComposeView(this) { com.music.spotui.ui.tv.TvApp() })
        } else {
            val app = PartialComposeView(this) {
                SpotuiTheme {
                    App(
                        widgetIntent = widgetIntent.value,
                        extensionsRoute = extensionsRoute.value,
                        onExtensionsRouteConsumed = { extensionsRoute.value = null },
                        externalExtensionIntent = externalExtensionIntent.value,
                        onExternalExtensionIntentConsumed = { externalExtensionIntent.value = null },
                        pairUri = pairUri.value,
                        onPairUriConsumed = { pairUri.value = null },
                    )
                }
            }
            // The Customize editor shows the running app smaller, so the app has a view of its own to scale.
            val stage = com.music.spotui.vibes.CustomizeStage(this)
            stage.addView(app, android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            setContentView(stage)
            com.music.spotui.vibes.Customize.register(this, stage)
        }

        if (!tvModeActive) {
            AppWindow.attach(this)
            // The installer of a car takes no new version from the app.
            if (onPhone) UpdateNotice.attach(this)
            NetworkNotice.attach(this)
        }

        // The hidden WebView must be attached after setContent so the Compose
        // content view does not replace it.
        if (AppModes.spotifyEnabled(this) && SpotifySession.spDc(this).isNotBlank()) {
            SpotifyWebPlayer.attach(this)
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
        extractPairUri(intent)?.let { pairUri.value = it }
        openCatchupIfAsked(intent)
        logInIfAsked(intent)
        openRoomIfAsked(intent)
        if (!tvModeActive && !inCar) com.music.spotui.device.PlayOnOpen.opened(this, intent)
    }

    /** Opens a Jam join confirmation from an invite link, or the Jam sheet from a notification. */
    private fun openRoomIfAsked(intent: Intent?) {
        if (intent == null || tvModeActive) return
        if (intent.getBooleanExtra(com.music.spotui.room.RoomNotification.EXTRA_OPEN_ROOM, false)) {
            intent.removeExtra(com.music.spotui.room.RoomNotification.EXTRA_OPEN_ROOM)
            com.music.spotui.room.RoomUi.openFromNotification(this)
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            val uriText = intent.dataString ?: return
            com.music.spotui.room.RoomUi.handleInviteUri(uriText)
        }
    }

    /** The Spotify Catchup notification opens the app at the Catchup page. */
    private fun openCatchupIfAsked(intent: Intent?) {
        if (intent?.getBooleanExtra(com.music.spotui.playcount.CatchupService.EXTRA_OPEN_CATCHUP, false) != true) return
        intent.removeExtra(com.music.spotui.playcount.CatchupService.EXTRA_OPEN_CATCHUP)
        if (inCar) return // Settings in a car have a switch in place of the page.
        // The navigation shell may still be starting; the page opens once it can.
        window.decorView.postDelayed({ com.music.spotui.playcount.SpotifyCatchup.open() }, 600L)
    }

    /** The notification that Spotify ended the login opens the app at the sign-in. */
    private fun logInIfAsked(intent: Intent?) {
        if (intent?.getBooleanExtra(SpotifyAgain.EXTRA_LOG_IN, false) != true) return
        intent.removeExtra(SpotifyAgain.EXTRA_LOG_IN)
        SpotifyAgain.told = true
        window.decorView.postDelayed({ SpotifyAgain.logIn() }, 600L)
    }

    /**
     * The activity handles size changes itself, so a foldable that opens or closes, or a window
     * that is resized in split screen, checks again whether it may rotate freely.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!tvModeActive && !inCar) AppWindow.orient(this)
    }

    override fun onStart() {
        SpicyPerformance.foreground(true)
        super.onStart()
        // The battery saving modes hold the display at 60 Hz while Spotishit is in front.
        com.music.spotui.power.PowerMode.applyWindow(this)
        // Incognito that ran out in the background gives the app its colours back.
        com.music.spotui.play.PrivateSession.active(this)
        ForegroundTrim.started(this)
        SpotifyWebPlayer.onHostStarted(this)
        // Also after a visit to the system settings, where access to the music may have been given.
        if (AppModes.localEnabled(this) || LocalLibraryStore.outdated) LocalLibraryStore.ensureStarted(this)
        com.music.spotui.ui.notification.PhoneCovers.askAgain()
        if (!tvModeActive) {
            com.music.spotui.alarm.AlarmPage.openIfRinging(this)
            com.music.spotui.cache.PredictiveCache.onForeground()
            com.music.spotui.stream.ProviderBridge.current().prepareAgain(this)
            com.music.spotui.ui.HiddenUiRelease.started(this)
            com.music.spotui.ui.notification.ForegroundWatch.screenShown(this)
            if (!inCar) UpdateNotice.started(this)
            NetworkNotice.started(this)
        }
        com.music.spotui.room.RoomSession.opened(this)
    }

    override fun onStop() {
        // Stores where the playing or paused track is, in case the process ends while hidden.
        com.music.spotui.di.ResumePoint.saveNow()
        if (!tvModeActive) {
            com.music.spotui.ui.HiddenUiRelease.stopped(this)
            com.music.spotui.ui.notification.ForegroundWatch.screenHidden(this)
            AppWindow.stopped(this)
            if (inCar) CarSignIn.onPagesClosed?.invoke() else UpdateNotice.stopped()
            NetworkNotice.stopped()
            com.music.spotui.drive.DriveJobs.appHidden(this)
            // The alarm's page has its words and colour from here; both can have changed.
            com.music.spotui.alarm.AlarmSettings.follow(this)
            if (!com.music.spotui.di.SongPlayer.playsOrWaits()) com.music.spotui.stream.ProviderBridge.current().stopPreparing()
        } else {
            // On TV the window helper is not used, so the app is reported as hidden here; otherwise
            // the foreground state set in onStart would stay on after the activity stops.
            SpicyPerformance.foreground(false)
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

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tvModeActive && event.action == KeyEvent.ACTION_DOWN && com.music.spotui.ui.tv.TvMediaKeys.press(event)) return true
        // A Cast speaker and a DAC that the app drives itself have a volume of their own.
        if (com.music.spotui.audio.OutputVolumeNotice.onKey(window, event)) return true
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
        if (!tvModeActive) AppWindow.destroyed(this)
        super.onDestroy()
    }

    private fun extractPairUri(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        if (data.scheme.equals("spotishit", ignoreCase = true) &&
            (data.host.equals("tv-pair", ignoreCase = true) || data.host.equals("pc-link", ignoreCase = true) && !tvModeActive)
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
