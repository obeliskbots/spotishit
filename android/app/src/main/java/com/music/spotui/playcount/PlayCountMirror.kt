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

package com.music.spotui.playcount

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectCommandType
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.api.SpotifySession
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors

/**
 * "Count plays on Spotify": while Spotishit plays a Spotify track from any of its sources, the
 * Spotify Web Player in a hidden page ([PlayCountPage]) plays the same track at the same position,
 * at an inaudible volume and its lowest streaming quality. Spotify then records the listen as an
 * ordinary Web Player play on the user's account (history, recommendations, artist plays). Nothing
 * is reported besides the page's own playback.
 *
 * Spotify Connect stays consistent with Spotishit's own Connect device
 * ([com.music.spotui.connect.ConnectSessionCoordinator]):
 *
 * - The page's device counts as this phone's own, so the page becoming the active player is never
 *   taken for another device taking over, and it is not offered as an output in Spotishit.
 * - While the page holds the song ([holds]), Spotishit's own device stays registered but does not
 *   claim to be active, so the two devices never take the active slot from each other.
 * - Player commands that other Spotify apps send to the page are run on Spotishit's player through
 *   the same handler as commands sent to Spotishit's own device; the page's state is used only to
 *   see that a start landed, to keep the position in step and to stop the page when it plays on
 *   by itself.
 * - When the page cannot play a track, Spotishit's own device takes over again as before.
 *
 * Everything runs on the main thread except the start command, which is a network call.
 */
object PlayCountMirror : PlayCountPage.Listener {
    private const val TAG = "SpotishitPlayCount"
    private const val DEVICE_NAME = "Spotishit"
    private const val MAX_LOG = 80

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SpotishitPlayCount").apply { isDaemon = true }
    }
    private val logRing = ArrayDeque<String>()

    private var app: Context? = null
    private var page: PlayCountPage? = null
    private var deviceId: String? = null
    private var signedOutSpDc: String? = null

    /** The track the page should play, and whether Spotishit plays it now. */
    private data class Want(val trackId: String, var playing: Boolean) {
        val uri: String get() = TrackUri.TRACK_PREFIX + trackId
    }

    private var want: Want? = null
    private var landed = false
    private var starts = 0
    private var failedTrackId: String? = null
    private var echoUntil = 0L
    private var graceUntil = 0L
    private var lastAlignAt = 0L
    private var lastPage: PlayCountPage.PageState? = null
    private var lastLocalTrack: String? = null
    private var lastLocalPositionMs = 0L
    private var lastLocalDurationMs = 0L
    private var lastSkipReason: String? = null

    /** True while the page holds the account's playback for Spotishit's song. Read by Connect. */
    @Volatile
    @JvmStatic
    var holds: Boolean = false
        private set

    /** Device ids the page has had in this process. Read by Connect. */
    @Volatile
    @JvmStatic
    var deviceIds: Set<String> = emptySet()
        private set

    private val startRunnable = Runnable { sendStart() }
    private val landCheck = Runnable { checkLanded() }
    private val unload = Runnable { closePage("idle") }
    private val strayCheck = Runnable { stopStray() }

    @JvmStatic
    fun init(context: Context) {
        if (app == null) app = context.applicationContext
    }

    /** The setting changed: start with the current song, or stop and close the page. */
    @JvmStatic
    fun settingChanged(context: Context) {
        init(context)
        main.post {
            if (PlayCountSettings.enabled(context)) {
                ConnectManager.currentSnapshot()?.let(::onLocal)
            } else {
                release("the setting was turned off")
                closePage("setting off")
            }
        }
    }

    /** A line for the settings page: what the mirror does now. */
    @JvmStatic
    fun statusText(context: Context): String {
        if (!PlayCountSettings.enabled(context)) return "Off"
        val w = want
        return when {
            signedOutSpDc != null && signedOutSpDc == SpotifySession.spDc(context) -> "The Spotify Web Player asked to sign in again"
            w != null && landed && w.playing -> "Counting this song on Spotify"
            w != null && landed -> "Paused on Spotify"
            w != null && failedTrackId == w.trackId -> "Spotify did not play this song; it plays in Spotishit only"
            w != null -> "Starting on Spotify"
            lastSkipReason != null -> "Not counting: $lastSkipReason"
            page?.ready == true -> "Ready"
            else -> "Waiting for playback"
        }
    }

    @JvmStatic
    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    /** Spotishit's player changed or ticked (main thread, about once a second while playing). */
    @JvmStatic
    fun onLocal(snapshot: ConnectSnapshot) {
        val context = app ?: return
        val trackId = snapshot.spotifyTrackId?.takeIf(TrackUri::isValidTrackId)
            ?: TrackUri.extractTrackId(snapshot.trackUri)
        val active = snapshot.state == ConnectPlaybackState.PLAYING || snapshot.state == ConnectPlaybackState.PAUSED
        if (!active) {
            release("nothing plays")
            rememberLocal(null, snapshot)
            return
        }
        val spDc = SpotifySession.spDc(context)
        val reason = PlayCountRules.skipReason(
            enabled = PlayCountSettings.enabled(context),
            signedIn = spDc.isNotBlank() && spDc != signedOutSpDc,
            trackId = trackId,
            providerLabel = snapshot.providerLabel,
            speed = ConnectManager.playbackSpeed,
            online = online(context),
            dataSaver = dataSaver(context),
            supported = PlayCountPage.supported(),
        )
        if (reason != null) {
            if (reason != lastSkipReason) log("not counted: $reason")
            lastSkipReason = reason
            release(reason)
            rememberLocal(trackId, snapshot)
            return
        }
        lastSkipReason = null
        val id = requireNotNull(trackId)
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        main.removeCallbacks(unload)

        val p = page ?: PlayCountPage(context, DEVICE_NAME, this).also { page = it }
        if (!p.loaded) p.load(spDc, SpotifySession.spKey(context))

        val restarted = lastLocalTrack == id &&
            PlayCountRules.restarted(lastLocalPositionMs, lastLocalDurationMs, snapshot.positionMs)
        rememberLocal(id, snapshot)

        val w = want
        if (w == null || w.trackId != id || restarted) {
            if (restarted) log("$id started again: a new play on Spotify")
            if (w?.trackId != id) failedTrackId = null
            want = Want(id, playing)
            landed = false
            starts = 0
            // Answers to the page's earlier track are not taken for requests from now on.
            echo(PLAY_ECHO_MS)
            main.removeCallbacks(landCheck)
            cancelStart()
            val shown = lastPage
            val asked = lastTrackState
            val pageOnIt = (shown != null && shown.uri == TrackUri.TRACK_PREFIX + id && !shown.paused && shown.active != false) ||
                (asked != null && asked.uri == TrackUri.TRACK_PREFIX + id && !asked.paused &&
                    SystemClock.elapsedRealtime() - lastTrackStateAt < 5_000L)
            if (playing && pageOnIt) {
                // Another Spotify app picked this track on the page, and Spotishit followed.
                landed = true
                setHolds(true)
                log("spotify:track:$id already plays on Spotify")
            } else if (playing) {
                queueStart(PlayCountRules.START_DELAY_MS)
            } else if (shown?.paused == false) {
                p.run("pause")
            }
            return
        }
        if (failedTrackId == id) return
        // The page became ready (or got its device id) after the song started: it starts now.
        if (playing && w.playing && !landed && starts == 0 && !startQueued) queueStart(0L)

        val now = SystemClock.elapsedRealtime()
        if (!playing && w.playing && focusTakenByPage(context, snapshot, now)) {
            // The page asked for audio focus as it started, which paused Spotishit. The page is
            // muted to prevent that; if it happens anyway Spotishit resumes once for the track.
            focusResumedTrack = id
            log("audio focus went to the page as it started: Spotishit resumed")
            main.post { com.music.spotui.di.SongPlayer.play() }
            return
        }
        if (playing != w.playing) {
            w.playing = playing
            if (playing) {
                if (landed && lastPage?.active != false) {
                    lastStartAt = now
                    echo(PlayCountRules.ECHO_MS)
                    log("resumed on Spotify at ${snapshot.positionMs} ms")
                    p.run("seek", mapOf("positionMs" to snapshot.positionMs))
                    p.run("resume")
                } else {
                    cancelStart()
                    queueStart(0L)
                }
            } else {
                cancelStart()
                if (landed) {
                    echo(PlayCountRules.ECHO_MS)
                    log("paused on Spotify")
                    p.run("pause")
                }
            }
            return
        }

        // Same song, same play state: keep the page's position in step.
        val state = lastPage
        if (playing && landed && now >= echoUntil && state != null && state.uri == w.uri && !state.paused && !state.ad) {
            val pageMs = state.positionAt(System.currentTimeMillis())
            if (PlayCountRules.shouldAlign(pageMs, snapshot.positionMs, now - lastAlignAt)) {
                lastAlignAt = now
                echo(PlayCountRules.ECHO_MS)
                log("page ${pageMs - snapshot.positionMs} ms out of step: moved to ${snapshot.positionMs} ms")
                p.run("seek", mapOf("positionMs" to snapshot.positionMs))
            }
        }
    }

    // ---- page events ----------------------------------------------------------------------

    override fun onPageReady() {
        log("page ready")
        page?.run("lowQuality")
        page?.run("state")
        ConnectManager.currentSnapshot()?.let(::onLocal)
    }

    override fun onPageDevice(id: String) {
        if (id == deviceId) return
        deviceId = id
        deviceIds = (deviceIds + id).let { if (it.size > 4) it.drop(it.size - 4).toSet() else it }
        log("page device ${id.take(8)}")
        ConnectManager.currentSnapshot()?.let(::onLocal)
    }

    override fun onPageState(state: PlayCountPage.PageState) {
        lastPage = state
        val w = want
        val now = SystemClock.elapsedRealtime()
        if (w == null) {
            // Nothing is mirrored, yet the page plays: another app may just have sent playback to
            // the page's device, and that command is being run on Spotishit's player. If Spotishit
            // has not taken the song over shortly, the page is paused so it never plays on its own.
            if (!state.paused && !state.ad && state.active == true) {
                main.removeCallbacks(strayCheck)
                main.postDelayed(strayCheck, STRAY_MS)
            }
            return
        }
        if (state.ad) return
        if (state.uri == w.uri && !state.paused && state.active != false) {
            if (!landed) {
                landed = true
                main.removeCallbacks(landCheck)
                log("${w.uri} plays on Spotify")
            }
            // Spotishit was paused while the start was on its way.
            if (!w.playing && now >= echoUntil) {
                echo(PlayCountRules.ECHO_MS)
                page?.run("pause")
            }
            return
        }
        if (landed && now >= echoUntil &&
            PlayCountRules.wentOnByItself(state.uri, w.uri, state.ad, state.paused, inGrace = now < graceUntil)
        ) {
            log("the page went on to ${state.uri} by itself: paused")
            landed = false
            echo(PlayCountRules.ECHO_MS)
            page?.run("pause")
        }
    }

    override fun onPageCommand(dealerText: String) {
        val now = SystemClock.elapsedRealtime()
        val state = TrackPlaybackCommand.parse(dealerText)
        if (state == null) {
            // A Spotify Connect player command: run by the Connect coordinator's own handler.
            graceUntil = now + COMMAND_GRACE_MS
            echoUntil = maxOf(echoUntil, now + PlayCountRules.ECHO_MS)
            val ownStart = want?.trackId?.takeIf { now - lastStartAt < OWN_START_MS }
            ConnectManager.onMirrorCommand(dealerText, ownStart)
            return
        }
        followState(state, now)
    }

    /** A track-playback state from Spotify: followed when it disagrees with Spotishit. */
    private var lastTrackState: TrackPlaybackCommand? = null
    private var lastTrackStateAt = 0L

    private fun followState(received: TrackPlaybackCommand, now: Long) {
        val shownBefore = lastPage
        val nearEnd = shownBefore != null && shownBefore.durationMs > 0L &&
            shownBefore.positionAt(System.currentTimeMillis()) >= shownBefore.durationMs - 5_000L
        val state = TrackPlaybackCommand.withMove(received, lastTrackState, nearEnd)
        lastTrackState = state
        lastTrackStateAt = now
        log("track-playback state ${state.uri} paused=${state.paused} seek=${state.seekToMs} move=${state.move} ${state.trace}")
        if (now < echoUntil) return
        val snapshot = ConnectManager.currentSnapshot() ?: return
        val w = want
        // Without a mirrored song only a request to play is followed (another app sent playback
        // to the page's device); a paused or cleared page then needs nothing.
        if (w == null && state.paused) return
        val localId = snapshot.spotifyTrackId?.takeIf(TrackUri::isValidTrackId) ?: TrackUri.extractTrackId(snapshot.trackUri)
        val localUri = localId?.let { TrackUri.TRACK_PREFIX + it }
        val queue = snapshot.queueUris
        val index = snapshot.queueIndex
        val shown = lastPage
        val pageNearEnd = shown != null && shown.durationMs > 0L &&
            shown.positionAt(System.currentTimeMillis()) >= shown.durationMs - 5_000L
        val follow = TrackPlaybackCommand.follow(
            command = state,
            localUri = localUri,
            localPlaying = snapshot.state == ConnectPlaybackState.PLAYING,
            localPositionMs = snapshot.positionMs,
            nextUri = queue.getOrNull(index + 1),
            previousUri = queue.getOrNull(index - 1),
            pageNearEnd = pageNearEnd,
        )
        val command = when (follow) {
            TrackPlaybackCommand.Follow.None -> return
            TrackPlaybackCommand.Follow.Pause -> ConnectCommand(commandType = ConnectCommandType.PAUSE)
            TrackPlaybackCommand.Follow.Resume -> ConnectCommand(commandType = ConnectCommandType.RESUME)
            is TrackPlaybackCommand.Follow.Seek -> ConnectCommand(commandType = ConnectCommandType.SEEK, positionMs = follow.positionMs)
            TrackPlaybackCommand.Follow.Next -> ConnectCommand(
                commandType = ConnectCommandType.SKIP_NEXT,
                trackUri = queue.getOrNull(index + 1),
                spotifyTrackId = TrackUri.extractTrackId(queue.getOrNull(index + 1)),
                queueIndex = index + 1,
            )
            TrackPlaybackCommand.Follow.Previous -> ConnectCommand(commandType = ConnectCommandType.SKIP_PREV)
            is TrackPlaybackCommand.Follow.Play -> ConnectCommand(
                commandType = ConnectCommandType.PLAY,
                trackUri = follow.uri,
                spotifyTrackId = TrackUri.extractTrackId(follow.uri),
                positionMs = follow.positionMs,
                boolValue = follow.paused,
                contextUri = follow.uri,
            )
        }
        log("Spotify asked the page: $follow; Spotishit follows")
        graceUntil = now + COMMAND_GRACE_MS
        // The page answers Spotishit's change again; that answer agrees and is ignored.
        when (follow) {
            TrackPlaybackCommand.Follow.Pause -> w?.playing = false
            TrackPlaybackCommand.Follow.Resume -> w?.playing = true
            else -> Unit
        }
        ConnectManager.followMirror(command)
    }

    override fun onPageGone(reason: String, signedOut: Boolean) {
        log("page closed: $reason")
        if (signedOut) app?.let { signedOutSpDc = SpotifySession.spDc(it) }
        val stillWanted = want
        release(reason, pausePage = false)
        if (!signedOut && stillWanted != null) {
            // A crashed renderer is replaced at the next tick.
            main.postDelayed({ ConnectManager.currentSnapshot()?.let(::onLocal) }, 2_000L)
        }
    }

    override fun onPageLog(line: String) = log(line)

    // ---- internals ------------------------------------------------------------------------

    private var lastStartAt = 0L
    private var startQueued = false
    private var focusResumedTrack: String? = null

    /** A focus loss that came right after the page started, and not from a call. */
    private fun focusTakenByPage(context: Context, snapshot: ConnectSnapshot, now: Long): Boolean {
        if (snapshot.pauseReason != com.music.spotui.connect.ConnectPauseReason.AUDIO_FOCUS_LOSS) return false
        if (now - lastStartAt > FOCUS_WINDOW_MS || focusResumedTrack == want?.trackId) return false
        val audio = context.getSystemService(android.media.AudioManager::class.java) ?: return false
        return audio.mode == android.media.AudioManager.MODE_NORMAL
    }

    private fun queueStart(delayMs: Long) {
        main.removeCallbacks(startRunnable)
        startQueued = true
        main.postDelayed(startRunnable, delayMs)
    }

    private fun cancelStart() {
        main.removeCallbacks(startRunnable)
        startQueued = false
    }

    private fun sendStart() {
        startQueued = false
        val w = want ?: return
        val p = page ?: return
        val device = deviceId
        if (!w.playing || failedTrackId == w.trackId) return
        if (!p.ready || device == null) return // started again from onPageReady / onPageDevice
        if (starts >= PlayCountRules.MAX_STARTS) return
        starts++
        lastStartAt = SystemClock.elapsedRealtime()
        landed = false
        echo(PLAY_ECHO_MS)
        setHolds(true)
        p.run("lowQuality")
        val positionMs = ConnectManager.currentSnapshot()?.positionMs ?: 0L
        val trackId = w.trackId
        log("starting ${w.uri} at $positionMs ms (try $starts)")
        worker.execute {
            val result = ConnectManager.playOnMirrorDevice(device, trackId, positionMs)
            if (!result.isSuccess) {
                main.post {
                    log("start refused: ${result.message}")
                    // A refused start (often right after the page's device joined) is tried again
                    // soon instead of after the full landing wait.
                    if (want === w && !landed) {
                        val wait = if (result.retryAfterMs > 0L) result.retryAfterMs.coerceIn(1_000L, 8_000L) else REFUSED_RETRY_MS
                        main.removeCallbacks(landCheck)
                        main.postDelayed(landCheck, wait)
                    }
                }
            }
        }
        main.removeCallbacks(landCheck)
        main.postDelayed(landCheck, PlayCountRules.LAND_MS)
    }

    private fun checkLanded() {
        val w = want ?: return
        if (landed || !w.playing) return
        if (starts < PlayCountRules.MAX_STARTS) {
            log("${w.uri} did not start on Spotify: tried again")
            sendStart()
            return
        }
        log("${w.uri} did not start on Spotify: it plays in Spotishit only")
        failedTrackId = w.trackId
        page?.run("pause")
        setHolds(false)
    }

    /** Stops mirroring the current song; the page is paused unless [pausePage] is false. */
    private fun release(reason: String, pausePage: Boolean = true) {
        cancelStart()
        main.removeCallbacks(landCheck)
        val w = want
        if (w != null) {
            log("stopped: $reason")
            if (pausePage && (landed || starts > 0)) {
                echo(PlayCountRules.ECHO_MS)
                page?.run("pause")
            }
        }
        want = null
        landed = false
        starts = 0
        setHolds(false)
        // The idle timer starts when a mirrored song ends; idle ticks after that do not move it.
        if (w != null && page?.loaded == true) {
            main.removeCallbacks(unload)
            main.postDelayed(unload, PlayCountRules.IDLE_UNLOAD_MS)
        }
    }

    private fun stopStray() {
        val state = lastPage ?: return
        if (want != null || state.paused || state.ad) return
        log("the page plays ${state.uri} without Spotishit: paused")
        page?.run("pause")
    }

    private fun closePage(reason: String) {
        main.removeCallbacks(unload)
        val p = page ?: return
        if (want != null) return
        log("page closed ($reason)")
        p.destroy()
        page = null
        deviceId = null
        lastPage = null
        lastTrackState = null
        // When the page's device leaves, Spotify may list no active device for a moment. Spotishit's
        // own device then sends its state again so it is the active player while music plays.
        main.postDelayed({ ConnectManager.onMirrorChanged() }, DEVICE_LEFT_RESEND_MS)
    }

    private fun setHolds(value: Boolean) {
        if (holds == value) return
        holds = value
        ConnectManager.onMirrorChanged()
    }

    private fun echo(ms: Long) {
        echoUntil = maxOf(echoUntil, SystemClock.elapsedRealtime() + ms)
    }

    private fun rememberLocal(trackId: String?, snapshot: ConnectSnapshot) {
        lastLocalTrack = trackId
        lastLocalPositionMs = snapshot.positionMs
        lastLocalDurationMs = snapshot.durationMs
    }

    private fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    private fun dataSaver(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        cm.isActiveNetworkMetered && cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }.getOrDefault(false)

    private fun log(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", System.currentTimeMillis(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG) logRing.removeFirst()
        }
        runCatching { Log.i(TAG, line) }
    }

    /** A start is answered by the page within this time. */
    private const val PLAY_ECHO_MS = 6_000L

    /** After a command from another device, the page's track changes are its own for this long. */
    private const val COMMAND_GRACE_MS = 6_000L

    /** A play command for the current track this soon after the page was started is the start itself. */
    private const val OWN_START_MS = 8_000L

    /** After the page closes, Spotishit's device reports its state again after this long. */
    private const val DEVICE_LEFT_RESEND_MS = 2_500L

    /** A start the page's device refused is tried again after this long. */
    private const val REFUSED_RETRY_MS = 2_000L

    /** A focus loss this soon after a start of the page may have come from the page. */
    private const val FOCUS_WINDOW_MS = 5_000L

    /** How long the page may play without a mirrored song before it is paused. */
    private const val STRAY_MS = 4_000L
}
