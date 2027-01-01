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

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.music.spotui.BuildConfig
import com.music.spotui.auto.CarDevice
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.CoreSpotifyTokenProvider
import com.music.spotui.di.SongPlayer
import com.music.spotui.playcount.MirrorList
import com.music.spotui.playcount.PageOptions
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.threads.Workers
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Application-scoped entry point for Spotify Connect in core.
 */
object ConnectManager {
    private const val PREFS_NAME = "spotishit_connect"
    private const val PLAYING_SAMPLE_INTERVAL_MS = 1_000L

    /**
     * Sample interval while a song plays on without changes and nothing needs a sample each
     * second (see [sampleInterval]). The coordinator measures the time between samples, so its
     * played time and position checks hold at this interval too.
     */
    internal const val STEADY_SAMPLE_INTERVAL_MS = 5_000L

    /**
     * Samples run each second when the song is this close to its end, so the end of a track, a
     * restart of the same track and the next track are seen within a second, as the restart
     * checks of the coordinator and of the play count page expect.
     */
    internal const val END_WINDOW_MS = STEADY_SAMPLE_INTERVAL_MS + 3_500L

    /** How long after a playback change the loop keeps sampling while nothing plays yet. */
    private const val CHANGE_WINDOW_MS = 5_000L

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scheduler = Workers.timer("SpotishitConnectTick")

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var storage: SharedPreferencesConnectStorage? = null

    @Volatile
    private var coordinator: ConnectSessionCoordinator? = null

    @Volatile
    private var playerBridge: ConnectPlayerBridge? = null

    private var tickFuture: ScheduledFuture<*>? = null

    @Volatile
    private var sampleIntervalMs = 0L

    /** Written on the main thread by each snapshot, read by the sample loop's thread. */
    @Volatile
    private var lastReportedPlaying: Boolean = false
    private var lastReportedTrackId: String? = null

    /** Position, duration and time of the last snapshot, written on the main thread. */
    @Volatile
    private var lastSamplePositionMs = 0L

    @Volatile
    private var lastSampleDurationMs = 0L

    @Volatile
    private var lastSampleAtMs = 0L

    /** Monotonic time of the last [notifyPlaybackChanged]; guarded by [lock] when written. */
    @Volatile
    private var lastPlaybackChangeAtMs = 0L

    private val queueListener = PlaybackQueue.Listener {
        notifyPlaybackChanged()
    }

    /**
     * Forgets the previous account's devices when the account data is retired (see [init]): the
     * coordinator's cluster and chosen device, and the Connect output shown in the app, without
     * sending a command.
     */
    private val forgetAccountDevices = Runnable {
        coordinator?.forgetAccountState()
        ConnectState.forgetAccountRemote()
    }

    @JvmStatic
    fun init(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (coordinator != null) return
            appContext = app
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val store = SharedPreferencesConnectStorage(prefs, CarDevice.isCar(app))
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
                deviceNote = { com.music.spotui.desk.DeskLink.hint(app) },
                displayName = ConnectDeviceName.of(app),
                isModeEnabled = { mayConnect(app) },
                mirrorHolds = { com.music.spotui.playcount.PlayCountMirror.holds },
                mirrorDeviceIds = { com.music.spotui.playcount.PlayCountMirror.deviceIds },
                onRemotePlayback = RemoteFollow::onRemotePlayback,
                pausedReleaseMs = { com.music.spotui.playcount.PlayCountMirror.pausedUnloadDelay() },
            )
            coordinator = coord
            com.music.spotui.net.DataMode.addListener { coord.reevaluate() }
            com.music.spotui.data.api.HomeCache.addRetireListener(forgetAccountDevices)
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

    /** See [ConnectSessionCoordinator.onHandedOver]. */
    fun onHandedOver() {
        coordinator?.onHandedOver()
    }

    /** See [ConnectSessionCoordinator.playsElsewhere]. */
    @JvmStatic
    fun playsElsewhere(): Boolean = coordinator?.playsElsewhere() == true

    /** See [ConnectSessionCoordinator.onAppHidden]. */
    @JvmStatic
    fun onAppHidden() {
        coordinator?.onAppHidden()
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
    fun playOnMirrorDevice(
        pageDeviceId: String,
        trackId: String,
        positionMs: Long,
        list: MirrorList? = null,
        options: PageOptions? = null,
    ): ConnectResult =
        coordinator?.playOnMirrorDevice(pageDeviceId, trackId, positionMs, list, options)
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

    /** See [ConnectSessionCoordinator.otherDevicePlaying]. Null when Connect is not ready. Call off the main thread. */
    @JvmStatic
    fun otherDevicePlaying(): Boolean? = coordinator?.otherDevicePlaying()

    /** Where a computer finds this phone may have changed, which is part of the Connect device's description. */
    fun describeAgain() {
        coordinator?.describeAgain()
    }

    /** Whether there may be a connection at all. Offline mode and Incognito close it until they end. */
    internal fun mayConnect(context: Context): Boolean =
        SpotifyMode.enabled(context) && !com.music.spotui.net.DataMode.offlineNow() &&
            !com.music.spotui.play.PrivateSession.active(context)

    /** Opens or closes the connection when what decides about it has changed. */
    fun reevaluate() {
        coordinator?.reevaluate()
    }

    /** The id of this phone's Connect device, or an empty text before there is one. */
    fun ownId(): String = storage?.getOrCreateDeviceId().orEmpty()

    /** Whether [deviceId] is one of this phone's devices: its Connect device, its observer or the play count page. */
    @JvmStatic
    fun isOwnDevice(deviceId: String): Boolean = coordinator?.isOwnDevice(deviceId) == true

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
    fun onPlayerPlayingChanged(playing: Boolean, pauseReason: Int = ConnectPauseReason.NONE) {
        playerBridge?.recordPauseReason(pauseReason)
        notifyPlaybackChanged()
    }

    @JvmStatic
    fun onPositionDiscontinuity(positionMs: Long, durationMs: Long) {
        coordinator?.onPositionDiscontinuity(positionMs, durationMs)
        // A seek can move the song close to its end, which the steady interval would see late.
        wakeSamples()
        com.music.spotui.desk.DeskLink.playbackChanged()
        com.music.spotui.wear.WearHook.playbackChanged()
    }

    @JvmStatic
    fun watchPlayer(player: Player) {
        // One player is watched at a time: the listener on the previous player is removed, so
        // a parked or released player does not keep a listener that leads back to the service.
        unwatchPlayer()
        playbackSpeed = runCatching { player.playbackParameters.speed }.getOrDefault(1f)
        val listener = object : Player.Listener {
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
                com.music.spotui.AppContext.get()?.let { com.music.spotui.device.AutoplayMemory.playChanged(it, playWhenReady, reason) }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                onPositionDiscontinuity(newPosition.positionMs, player.duration.coerceAtLeast(0L))
            }
        }
        watchedPlayer = player
        watchedListener = listener
        player.addListener(listener)
    }

    private var watchedPlayer: Player? = null
    private var watchedListener: Player.Listener? = null

    /** Removes the listener that [watchPlayer] registered, when there is one. Main thread. */
    @JvmStatic
    fun unwatchPlayer() {
        val player = watchedPlayer
        val listener = watchedListener
        watchedPlayer = null
        watchedListener = null
        if (player != null && listener != null) runCatching { player.removeListener(listener) }
    }

    @JvmStatic
    fun notifyPlaybackChanged() {
        com.music.spotui.desk.DeskLink.playbackChanged()
        val bridge = playerBridge ?: return
        val coord = coordinator ?: return
        synchronized(lock) {
            lastPlaybackChangeAtMs = android.os.SystemClock.elapsedRealtime()
            if (sampleIntervalMs != PLAYING_SAMPLE_INTERVAL_MS) scheduleSamples(PLAYING_SAMPLE_INTERVAL_MS)
        }
        mainHandler.post {
            val state = SongPlayer.currentState()
            if (state != null) {
                ConnectState.updateNowPlaying(state.title.value, state.singer.value, SongPlayer.isPlaying(), SongPlayer.currentQuality)
            }
            val snap = bridge.currentSnapshot()
            noteSnapshot(snap)
            // The play count page is told first, so a hold it takes is seen by the coordinator.
            com.music.spotui.playcount.PlayCountMirror.onLocal(snap)
            coord.onPlaybackSnapshot(snap)
            RemoteFollow.refresh()
        }
    }

    /** See [ConnectSessionCoordinator.controlRemote]. Call off the main thread. */
    @JvmStatic
    fun controlRemote(deviceId: String, endpoint: String, arguments: Map<String, Any?>): ConnectResult =
        coordinator?.controlRemote(deviceId, endpoint, arguments)
            ?: ConnectResult.failure("Connect is not initialized")

    @JvmStatic
    fun logsSnapshot(): List<String> = coordinator?.logsSnapshot().orEmpty()

    private fun startActiveSampleLoop() = scheduleSamples(PLAYING_SAMPLE_INTERVAL_MS)

    /**
     * Samples the player every [intervalMs]. While nothing plays a sample sends nothing, so the
     * loop stops once nothing has played for [CHANGE_WINDOW_MS] after the last change. A playback
     * change ([notifyPlaybackChanged]) or a change of the shared playing state, which also covers
     * a paired TV or speaker ([wakeSamples]), starts it again at the one-second rate.
     */
    private fun scheduleSamples(intervalMs: Long) {
        synchronized(lock) {
            if (sampleIntervalMs == intervalMs && tickFuture?.isDone == false) return
            tickFuture?.cancel(false)
            sampleIntervalMs = intervalMs
            tickFuture = scheduler.scheduleWithFixedDelay({
                // This thread may not touch the player (Media3 refuses calls from other threads),
                // so it reads what the last main-thread snapshot reported, and a paired TV or
                // speaker's own state, which are plain fields.
                if (lastReportedPlaying || castPlaying() || changedRecently()) {
                    val coord = coordinator ?: return@scheduleWithFixedDelay
                    val bridge = playerBridge ?: return@scheduleWithFixedDelay
                    val wanted = currentSampleInterval()
                    if (sampleIntervalMs != wanted) scheduleSamples(wanted)
                    mainHandler.post {
                        val snap = bridge.currentSnapshot()
                        noteSnapshot(snap)
                        com.music.spotui.playcount.PlayCountMirror.onLocal(snap)
                        coord.onPlaybackSnapshot(snap)
                    }
                } else {
                    synchronized(lock) {
                        // Checked again under the lock: a playback change that arrived since the
                        // check above keeps the one-second rate.
                        if (!lastReportedPlaying && !changedRecently() && !castPlaying()) {
                            tickFuture?.cancel(false)
                            tickFuture = null
                            sampleIntervalMs = 0L
                        }
                    }
                }
            }, intervalMs, intervalMs, TimeUnit.MILLISECONDS)
        }
    }

    /** Records what the loop needs from [snap]. Main thread. */
    private fun noteSnapshot(snap: ConnectSnapshot) {
        lastReportedPlaying = snap.state == ConnectPlaybackState.PLAYING
        lastReportedTrackId = snap.spotifyTrackId
        lastSamplePositionMs = snap.positionMs
        lastSampleDurationMs = snap.durationMs
        lastSampleAtMs = snap.timestampElapsedMs
    }

    /** [sampleInterval] for the current state. Safe to call from the loop's thread. */
    private fun currentSampleInterval(): Long = sampleInterval(
        changedRecently = changedRecently(),
        castPlaying = castPlaying(),
        speed = playbackSpeed,
        pageHolds = com.music.spotui.playcount.PlayCountMirror.holds,
        nearEnd = nearTrackEnd(
            lastSamplePositionMs, lastSampleDurationMs, lastSampleAtMs,
            android.os.SystemClock.elapsedRealtime(), playbackSpeed,
        ),
    )

    /**
     * How often the player is sampled while the loop runs: each second shortly after a change,
     * near the end of a song, at a speed other than normal, while a paired TV or speaker plays
     * (its state reaches Connect only through samples), and while the play count page holds the
     * playback (it keeps its page in step with each sample and adds up to 2.5 seconds of page
     * time per sample). Otherwise every [STEADY_SAMPLE_INTERVAL_MS]: play, pause, seek, track and
     * queue changes still send a sample at once through [notifyPlaybackChanged].
     */
    internal fun sampleInterval(changedRecently: Boolean, castPlaying: Boolean, speed: Float, pageHolds: Boolean, nearEnd: Boolean): Long =
        if (changedRecently || castPlaying || speed != 1f || pageHolds || nearEnd) PLAYING_SAMPLE_INTERVAL_MS else STEADY_SAMPLE_INTERVAL_MS

    /**
     * Whether a song at [positionMs] of [durationMs] when sampled at [sampledAtMs], playing on at
     * [speed], is now within [END_WINDOW_MS] of its end. False when the duration is unknown.
     */
    internal fun nearTrackEnd(positionMs: Long, durationMs: Long, sampledAtMs: Long, nowMs: Long, speed: Float): Boolean {
        if (durationMs <= 0L) return false
        val now = positionMs + ((nowMs - sampledAtMs).coerceAtLeast(0L) * speed.coerceAtLeast(0f)).toLong()
        return durationMs - now <= END_WINDOW_MS
    }

    /** True for [CHANGE_WINDOW_MS] after a playback change, while a start may still be loading. */
    private fun changedRecently(): Boolean =
        android.os.SystemClock.elapsedRealtime() - lastPlaybackChangeAtMs < CHANGE_WINDOW_MS

    /**
     * Starts the sample loop again after the shared playing state changed, without sending a
     * snapshot itself. The loop then reports a paired TV or speaker that started to play, which
     * does not pass through the local player's listener. Safe to call from any thread.
     */
    @JvmStatic
    fun wakeSamples() {
        if (!connectReady()) return
        synchronized(lock) {
            lastPlaybackChangeAtMs = android.os.SystemClock.elapsedRealtime()
            if (sampleIntervalMs != PLAYING_SAMPLE_INTERVAL_MS || tickFuture == null) {
                scheduleSamples(PLAYING_SAMPLE_INTERVAL_MS)
            }
        }
    }

    /** Whether Connect is set up, so samples have somewhere to go. Replaced in tests. */
    internal var connectReady: () -> Boolean = { coordinator != null && playerBridge != null }

    /** True while the sample loop is scheduled. For tests. */
    internal val isSampling: Boolean get() = synchronized(lock) { tickFuture?.isDone == false }

    /** True while a paired TV or a speaker is the output and reports that it plays. */
    private fun castPlaying(): Boolean =
        com.music.spotui.tvsync.TvCast.isPlaying() == true || com.music.spotui.cast.SpeakerCast.isPlaying() == true
}
