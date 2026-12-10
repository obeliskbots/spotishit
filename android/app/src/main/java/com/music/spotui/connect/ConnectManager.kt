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
package com.music.spotui.connect

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.music.spotui.BuildConfig
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.CoreSpotifyTokenProvider
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.PlaybackQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Application-scoped entry point for Spotify Connect in core.
 */
object ConnectManager {
    private const val PREFS_NAME = "spotishit_connect"
    private const val PLAYING_SAMPLE_INTERVAL_MS = 1_000L

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "SpotishitConnectTick").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var storage: SharedPreferencesConnectStorage? = null

    @Volatile
    private var coordinator: ConnectSessionCoordinator? = null

    @Volatile
    private var playerBridge: ConnectPlayerBridge? = null

    private var tickFuture: ScheduledFuture<*>? = null
    private var lastReportedPlaying: Boolean = false
    private var lastReportedTrackId: String? = null

    private val queueListener = PlaybackQueue.Listener {
        notifyPlaybackChanged()
    }

    @JvmStatic
    fun init(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (coordinator != null) return
            appContext = app
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val store = SharedPreferencesConnectStorage(prefs)
            storage = store
            val tokenProvider = CoreSpotifyTokenProvider(app)
            val clientToken = ClientTokenClient(
                store = store,
                softwareVersion = "${BuildConfig.VERSION_NAME}.spotishit",
            )
            val bridge = ConnectPlayerBridge(app)
            playerBridge = bridge
            val coord = ConnectSessionCoordinator(
                storage = store,
                tokenProvider = tokenProvider,
                clientTokenClient = clientToken,
                softwareVersion = BuildConfig.VERSION_NAME,
                isModeEnabled = { SpotifyMode.enabled(app) },
                mirrorHolds = { com.music.spotui.playcount.PlayCountMirror.holds },
                mirrorDeviceIds = { com.music.spotui.playcount.PlayCountMirror.deviceIds },
            )
            coordinator = coord
            ConnectState.init(app)
            PlaybackQueue.listen(queueListener, true)
            coord.initialize(control = bridge) {
                ConnectState.notifyListeners()
            }
            startActiveSampleLoop()
            com.music.spotui.playcount.PlayCountMirror.init(app)
        }
    }

    /** See [ConnectSessionCoordinator.onMirrorChanged]. */
    @JvmStatic
    fun onMirrorChanged() {
        coordinator?.onMirrorChanged()
    }

    /** See [ConnectSessionCoordinator.onMirrorCommand]. */
    @JvmStatic
    fun onMirrorCommand(dealerText: String, ignoreTrackId: String?) {
        coordinator?.onMirrorCommand(dealerText, ignoreTrackId)
    }

    /** See [ConnectSessionCoordinator.onMirrorFollow]. */
    @JvmStatic
    fun followMirror(command: ConnectCommand) {
        coordinator?.onMirrorFollow(command)
    }

    /** See [ConnectSessionCoordinator.playOnMirrorDevice]. Call off the main thread. */
    @JvmStatic
    fun playOnMirrorDevice(pageDeviceId: String, trackId: String, positionMs: Long): ConnectResult =
        coordinator?.playOnMirrorDevice(pageDeviceId, trackId, positionMs)
            ?: ConnectResult.failure("Connect is not initialized")

    /** The current playback snapshot as Connect sees it, or null before [init]. Main thread. */
    @JvmStatic
    fun currentSnapshot(): ConnectSnapshot? = playerBridge?.currentSnapshot()

    /** Playback speed of the main player, kept by [watchPlayer]. */
    @Volatile
    @JvmStatic
    var playbackSpeed: Float = 1f
        private set

    @JvmStatic
    fun onAuthChanged(context: Context) {
        init(context)
        coordinator?.onAuthenticationOrModeChanged()
    }

    @JvmStatic
    fun onTokenAvailable() {
        coordinator?.onAuthenticationOrModeChanged()
    }

    @JvmStatic
    fun onScreenStateChanged(interactive: Boolean) {
        coordinator?.onScreenStateChanged(interactive)
    }

    @JvmStatic
    fun isConnectEnabled(context: Context): Boolean {
        val store = storage ?: SharedPreferencesConnectStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        )
        return store.isConnectEnabled()
    }

    @JvmStatic
    fun setConnectEnabled(context: Context, enabled: Boolean) {
        init(context)
        coordinator?.setConnectEnabled(enabled)
    }

    @JvmStatic
    fun queryStatus(): ConnectStatus = coordinator?.queryStatus() ?: ConnectStatus()

    @JvmStatic
    fun miniPlayerOutput(): Int? = coordinator?.miniPlayerOutput()

    @JvmStatic
    fun getRemoteDevices(): List<ConnectDevice> = coordinator?.getRemoteDevices().orEmpty()

    @JvmStatic
    fun transferToRemote(deviceId: String, spotifyTrackId: String, positionMs: Long): ConnectResult =
        coordinator?.transferToRemote(deviceId, spotifyTrackId, positionMs)
            ?: ConnectResult.failure("Connect is not initialized")

    @JvmStatic
    fun pauseRemote(deviceId: String): ConnectResult =
        coordinator?.pauseRemote(deviceId)
            ?: ConnectResult.failure("Connect is not initialized")

    @JvmStatic
    fun queryRemoteTrackPosition(spotifyTrackId: String): Long =
        coordinator?.queryRemoteTrackPosition(spotifyTrackId) ?: 0L

    @JvmStatic
    fun showDevices(activity: Activity) {
        ConnectSheet.show(activity)
    }

    @JvmStatic
    fun onPlayerPlayingChanged(playing: Boolean, pauseReason: Int = ConnectPauseReason.NONE) {
        playerBridge?.recordPauseReason(pauseReason)
        notifyPlaybackChanged()
    }

    @JvmStatic
    fun onPositionDiscontinuity(positionMs: Long, durationMs: Long) {
        coordinator?.onPositionDiscontinuity(positionMs, durationMs)
    }

    @JvmStatic
    fun watchPlayer(player: Player) {
        playbackSpeed = runCatching { player.playbackParameters.speed }.getOrDefault(1f)
        player.addListener(object : Player.Listener {
            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                playbackSpeed = playbackParameters.speed
                notifyPlaybackChanged()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onPlayerPlayingChanged(isPlaying)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val pauseReason = if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    ConnectPauseReason.AUDIO_FOCUS_LOSS
                } else {
                    ConnectPauseReason.NONE
                }
                onPlayerPlayingChanged(player.isPlaying, pauseReason)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                onPositionDiscontinuity(newPosition.positionMs, player.duration.coerceAtLeast(0L))
            }
        })
    }

    @JvmStatic
    fun notifyPlaybackChanged() {
        val bridge = playerBridge ?: return
        val coord = coordinator ?: return
        mainHandler.post {
            val state = SongPlayer.currentState()
            if (state != null) {
                ConnectState.updateNowPlaying(state.title.value, state.singer.value)
            }
            val snap = bridge.currentSnapshot()
            lastReportedPlaying = snap.state == ConnectPlaybackState.PLAYING
            lastReportedTrackId = snap.spotifyTrackId
            // The play count page is told first, so a hold it takes is seen by the coordinator.
            com.music.spotui.playcount.PlayCountMirror.onLocal(snap)
            coord.onPlaybackSnapshot(snap)
        }
    }

    @JvmStatic
    fun logsSnapshot(): List<String> = coordinator?.logsSnapshot().orEmpty()

    private fun startActiveSampleLoop() {
        tickFuture?.cancel(false)
        tickFuture = scheduler.scheduleWithFixedDelay({
            val coord = coordinator ?: return@scheduleWithFixedDelay
            val bridge = playerBridge ?: return@scheduleWithFixedDelay
            if (SongPlayer.isPlaying() || lastReportedPlaying) {
                mainHandler.post {
                    val snap = bridge.currentSnapshot()
                    lastReportedPlaying = snap.state == ConnectPlaybackState.PLAYING
                    lastReportedTrackId = snap.spotifyTrackId
                    com.music.spotui.playcount.PlayCountMirror.onLocal(snap)
                    coord.onPlaybackSnapshot(snap)
                }
            }
        }, PLAYING_SAMPLE_INTERVAL_MS, PLAYING_SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }
}
