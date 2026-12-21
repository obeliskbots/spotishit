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
import android.content.SharedPreferences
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
    private const val MAX_LOG = 80
    private const val PAUSED_UNLOAD_MS = 5 * 60_000L
    private const val HIDDEN_PAUSED_UNLOAD_MS = 30_000L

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

    /**
     * When the page began starting the wanted song (elapsed time): a new song, or a song that
     * resumed after the page let it go. 0 once the song plays on the page or when nothing starts.
     */
    private var startingSince = 0L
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

    /**
     * The speed the page was last asked to play songs at ([matchRate]). A newly loaded page plays
     * at 1x, so the value returns to 1 when the page reports that it is ready.
     */
    private var pageRate = 1f

    /** When the page began showing an advertisement item (elapsed time), or 0. */
    private var adSince = 0L

    /** When a paused advertisement item on the page was last resumed (elapsed time), or 0. */
    private var adResumedAt = 0L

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
        SpotifyCatchup.init(context)
    }

    /** The setting changed: start with the current song, or stop and close the page. */
    @JvmStatic
    fun settingChanged(context: Context) {
        init(context)
        main.post {
            if (PlayCountSettings.enabled(context) && !com.music.spotui.power.PowerMode.saving(context)) {
                ConnectManager.currentSnapshot()?.let(::onLocal)
            } else {
                release("the setting was turned off")
                closePage("setting off")
            }
        }
    }

    /** "Leave out advertisements" changed: the open page follows it at once. */
    @JvmStatic
    fun adsSettingChanged(context: Context) {
        init(context)
        main.post { page?.setLeaveOutAds(PlayCountSettings.leaveOutAds(context)) }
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
        if (!PlayCountSettings.enabled(context)) {
            // Counting is off. The page was released and closed when the setting changed (see
            // settingChanged), so none of its checks run here: the WebView feature check loads the
            // WebView provider and the network checks call into the system. Spotify Catchup keeps
            // no listen while counting is off and is told only whether Spotishit plays.
            if (want != null) release("the setting was turned off")
            lastLocalTrack = null
            SpotifyCatchup.onLocalUncounted(snapshot.state == ConnectPlaybackState.PLAYING)
            return
        }
        val trackId = snapshot.spotifyTrackId?.takeIf(TrackUri::isValidTrackId)
            ?: TrackUri.extractTrackId(snapshot.trackUri)
        val active = snapshot.state == ConnectPlaybackState.PLAYING || snapshot.state == ConnectPlaybackState.PAUSED
        val spDc = keptSpDc(context)
        // The page is a whole browser renderer that streams the song a second time, so it does
        // not run in the battery saving modes.
        val reason = if (!active) null else if (com.music.spotui.power.PowerMode.saving(context)) "battery saver is on" else PlayCountRules.skipReason(
            enabled = true,
            signedIn = spDc.isNotBlank() && spDc != signedOutSpDc,
            trackId = trackId,
            providerLabel = snapshot.providerLabel,
            speed = localSpeed(),
            online = online(context),
            dataSaver = dataSaver(context),
            supported = pageSupported,
        )
        // Spotify Catchup follows every listen first: it learns whether the page counts this song,
        // and it gives the page back at once when it was sending a play and Spotishit plays again.
        val shown = lastPage
        val w0 = want
        val pageCounting = trackId != null && w0 != null && w0.trackId == trackId && landed && !lent &&
            shown != null && shown.uri == w0.uri && !shown.paused && !shown.ad && !shown.buffering && shown.active != false
        // The page is loading or starting this song and has not failed it yet: the time this takes
        // is expected to be missing from the page's share of the listen.
        val tickAt = SystemClock.elapsedRealtime()
        val pageStarting = !pageCounting && reason == null && trackId != null && failedTrackId != trackId &&
            (w0 == null || w0.trackId != trackId ||
                (!landed && startingSince > 0L && tickAt - startingSince < PlayCountRules.START_ALLOWANCE_MS) ||
                (landed && tickAt - lastStartAt < PlayCountRules.RESUME_ALLOWANCE_MS))
        val restartedNow = trackId != null && lastLocalTrack == trackId &&
            PlayCountRules.restarted(lastLocalPositionMs, lastLocalDurationMs, snapshot.positionMs)
        SpotifyCatchup.onLocal(snapshot, trackId, reason, restartedNow, pageCounting, pageStarting)
        if (!active) {
            release("nothing plays")
            rememberLocal(null, snapshot)
            return
        }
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
        if (playing) main.removeCallbacks(pausedUnload)
        // A paused song (for example the one restored at start-up) does not load the page; it is
        // loaded once the song plays. While Spotify Catchup sends a play on the page, a paused
        // song leaves the page alone.
        if (!playing && (page?.loaded != true || lent)) {
            rememberLocal(id, snapshot)
            return
        }
        if (lent) returnPage()

        val p = page ?: PlayCountPage(context, com.music.spotui.connect.ConnectDeviceName.of(context), this).also { page = it }
        if (!p.loaded) p.load(spDc, SpotifySession.spKey(context), PlayCountSettings.leaveOutAds(context))
        // The page plays the song at the listener's speed, so it keeps step with what is heard.
        matchRate(p, localSpeed())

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
            startingSince = if (playing) SystemClock.elapsedRealtime() else 0L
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
                startingSince = 0L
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
                    startingSince = now
                    queueStart(0L)
                }
            } else {
                cancelStart()
                if (landed) {
                    echo(PlayCountRules.ECHO_MS)
                    log("paused on Spotify")
                    p.run("pause")
                }
                main.removeCallbacks(pausedUnload)
                main.postDelayed(pausedUnload, pausedUnloadDelay())
            }
            return
        }

        // Same song, same play state: keep the page's position in step.
        val state = lastPage
        if (playing && landed && now >= echoUntil && state != null && state.uri == w.uri && !state.paused && !state.ad) {
            val pageMs = state.positionAt(System.currentTimeMillis(), pageRate)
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
        pageRate = 1f
        page?.run("lowQuality")
        page?.run("state")
        if (lent) {
            SpotifyCatchup.onPageReadyChanged()
            return
        }
        ConnectManager.currentSnapshot()?.let(::onLocal)
    }

    override fun onPageDevice(id: String) {
        if (id == deviceId) return
        deviceId = id
        deviceIds = (deviceIds + id).let { if (it.size > 4) it.drop(it.size - 4).toSet() else it }
        log("page device ${id.take(8)}")
        if (lent) {
            SpotifyCatchup.onPageReadyChanged()
            return
        }
        ConnectManager.currentSnapshot()?.let(::onLocal)
    }

    override fun onPageState(state: PlayCountPage.PageState) {
        val before = lastPage
        lastPage = state
        if (lent) {
            SpotifyCatchup.onPageState(state)
            return
        }
        val w = want
        val now = SystemClock.elapsedRealtime()
        if (state.ad && before?.ad != true) {
            adSince = now
            log("advertisement item on the page")
        } else if (!state.ad && before?.ad == true) {
            log("advertisement item over after ${(now - adSince) / 1000} s")
            adSince = 0L
        }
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
        if (state.ad) {
            // Spotify starts no track on the page until its advertisement item has played. An
            // item that was paused (for example together with the song before it) would hold
            // every later start, so the songs would play in Spotishit only and be left to Spotify
            // Catchup. While Spotishit plays, such an item is resumed; the page plays it muted.
            if (state.paused && w.playing && now >= echoUntil &&
                PlayCountRules.resumeAd(now, adResumedAt)
            ) {
                adResumedAt = now
                log("advertisement item paused on the page: resumed so the song can follow")
                page?.run("resume")
            }
            return
        }
        if (state.uri == w.uri && !state.paused && state.active != false) {
            if (!landed) {
                landed = true
                startingSince = 0L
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
        if (lent) {
            // Spotify Catchup holds the page: nothing it receives is run on Spotishit's player.
            SpotifyCatchup.onPageCommand(dealerText)
            return
        }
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
            shownBefore.positionAt(System.currentTimeMillis(), pageRate) >= shownBefore.durationMs - 5_000L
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
            shown.positionAt(System.currentTimeMillis(), pageRate) >= shown.durationMs - 5_000L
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
        if (lent) {
            lent = false
            page = null
            deviceId = null
            lastPage = null
            setHolds(false)
            SpotifyCatchup.onPageGone()
            return
        }
        val stillWanted = want
        release(reason, pausePage = false)
        if (!signedOut && stillWanted != null) {
            // A crashed renderer is replaced at the next tick.
            main.postDelayed({ ConnectManager.currentSnapshot()?.let(::onLocal) }, 2_000L)
        }
    }

    override fun onPageLog(line: String) = log(line)

    // ---- Spotify Catchup ---------------------------------------------------------------------

    /**
     * True while Spotify Catchup holds the page ([lendPage]); the page's events then go to it. The
     * page plays on the account during that time, so [holds] is true as well: Spotishit's own
     * Connect device reports itself inactive and does not take the active slot from the page.
     */
    private var lent = false

    /** Whether Spotishit plays a song that the page mirrors (or is about to). */
    internal fun holdsPlayingSong(): Boolean = want?.playing == true

    /**
     * Gives the page to Spotify Catchup, loading it when needed, or returns null while Spotishit
     * plays. A paused song that the page still held is let go first; it is started on the page
     * again when it plays. Main thread.
     */
    internal fun lendPage(context: Context): PlayCountPage? {
        if (want?.playing == true) return null
        val spDc = SpotifySession.spDc(context)
        if (spDc.isBlank() || spDc == signedOutSpDc || !PlayCountPage.supported()) return null
        if (want != null) release("Spotify Catchup", pausePage = false)
        main.removeCallbacks(unload)
        main.removeCallbacks(pausedUnload)
        main.removeCallbacks(strayCheck)
        val p = page ?: PlayCountPage(context, com.music.spotui.connect.ConnectDeviceName.of(context), this).also { page = it }
        if (!p.loaded) p.load(spDc, SpotifySession.spKey(context), PlayCountSettings.leaveOutAds(context))
        lent = true
        setHolds(true)
        // Missed plays are sent at 1x, for exactly as long as they were heard.
        matchRate(p, 1f)
        log("page lent to Spotify Catchup")
        return p
    }

    /**
     * The speed Spotishit's player plays at, read from the player itself. The speed kept for
     * Spotify Connect follows one watched player and can lag behind a speed set for the song.
     */
    internal fun localSpeed(): Float =
        runCatching { com.music.spotui.di.SongPlayer.getPlaybackSpeed() }.getOrNull()?.takeIf { it > 0f }
            ?: ConnectManager.playbackSpeed

    /** Asks [p] to play songs at [speed] when it plays at another speed. */
    private fun matchRate(p: PlayCountPage, speed: Float) {
        if (kotlin.math.abs(speed - pageRate) <= 0.001f) return
        pageRate = speed
        // Sent to two decimals: the speed steps are 0.05, and a float widened to a double would
        // carry digits the setting never had.
        p.run("rate", mapOf("rate" to Math.round(speed * 100f) / 100.0))
    }

    /** Spotify Catchup is done with the page; it is closed after a short while unless a song plays. */
    internal fun returnPage() {
        if (!lent) return
        lent = false
        // A song that plays now takes the page and holds it again as it starts.
        if (want == null) setHolds(false)
        log("page back from Spotify Catchup")
        if (want == null && page != null) {
            main.removeCallbacks(unload)
            main.postDelayed(unload, CATCHUP_UNLOAD_MS)
        }
    }

    /** Whether the lent page can take a start: its script answered and it has a device id. */
    internal fun lentPageReady(): Boolean = lent && page?.ready == true && deviceId != null

    /** The lent page's Spotify Connect device id. */
    internal fun lentDevice(): String? = if (lent) deviceId else null

    /** The lent page's last player state. */
    internal fun lentState(): PlayCountPage.PageState? = if (lent) lastPage else null

    /** Runs a page script command on the lent page. */
    internal fun lentRun(command: String, args: Map<String, Any?> = emptyMap()) {
        if (lent) page?.run(command, args)
    }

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
        val now = SystemClock.elapsedRealtime()
        if (PlayCountRules.waitForAd(lastPage?.ad == true, adSince, now)) {
            // The player put an advertisement item before the track. Starting the track again
            // would only schedule the item again, so the start waits for the item to end.
            main.removeCallbacks(landCheck)
            main.postDelayed(landCheck, PlayCountRules.LAND_MS)
            return
        }
        if (starts < PlayCountRules.MAX_STARTS) {
            log("${w.uri} did not start on Spotify: tried again")
            sendStart()
            return
        }
        log("${w.uri} did not start on Spotify: it plays in Spotishit only")
        failedTrackId = w.trackId
        startingSince = 0L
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
        startingSince = 0L
        setHolds(false)
        // The idle timer starts when a mirrored song ends; idle ticks after that do not move it.
        if (w != null && page?.loaded == true) {
            main.removeCallbacks(unload)
            main.postDelayed(unload, PlayCountRules.IDLE_UNLOAD_MS)
        }
    }

    /**
     * How long a paused song keeps the page: [PAUSED_UNLOAD_MS] while Spotishit is on screen,
     * where the listener is likely to resume soon, and [HIDDEN_PAUSED_UNLOAD_MS] otherwise.
     */
    private fun pausedUnloadDelay(): Long =
        if (com.music.spotui.lyrics.SpicyPerformance.analyze()) PAUSED_UNLOAD_MS else HIDDEN_PAUSED_UNLOAD_MS

    /**
     * Spotishit left the screen. A song that is paused then keeps the page only for
     * [HIDDEN_PAUSED_UNLOAD_MS]. Any thread; the check runs on the main thread.
     */
    @JvmStatic
    fun appHidden() {
        main.post {
            if (want?.playing != false || page == null) return@post
            main.removeCallbacks(pausedUnload)
            main.postDelayed(pausedUnload, HIDDEN_PAUSED_UNLOAD_MS)
        }
    }

    /**
     * Closes the page after the song has stayed paused for [pausedUnloadDelay], so a paused
     * player does not keep a browser renderer in memory. The page loads again when the song plays.
     */
    private val pausedUnload = Runnable {
        if (want?.playing != false) return@Runnable
        release("paused for a while", pausePage = false)
        closePage("paused")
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
        if (want != null || lent) return
        log("page closed ($reason)")
        p.destroy()
        page = null
        deviceId = null
        lastPage = null
        lastTrackState = null
        adSince = 0L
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

    /**
     * Whether this WebView can host the page. The answer cannot change while the process runs (a
     * WebView update restarts the app), and [onLocal] needs it about once a second, so it is asked
     * once, when counting first needs it.
     */
    private val pageSupported: Boolean by lazy { PlayCountPage.supported() }

    /**
     * The stored `sp_dc` value as [onLocal] last read it (main thread). A change to the session
     * preferences clears it through [sessionListener], so the next tick reads the new value; the
     * preferences keep listeners weakly, so the listener is held here.
     */
    private var spDcKept: String? = null
    private var sessionListening = false
    private val sessionListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> spDcKept = null }

    private fun keptSpDc(context: Context): String {
        spDcKept?.let { return it }
        if (!sessionListening) {
            sessionListening = true
            // The file SpotifySession stores the session cookies in.
            context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(sessionListener)
        }
        return SpotifySession.spDc(context).also { spDcKept = it }
    }

    /** When [systemOnline] last asked the system; see [NETWORK_RECHECK_MS]. */
    private var networkCheckedAt = Long.MIN_VALUE
    private var systemOnlineKept = true

    private fun online(context: Context): Boolean =
        !com.music.spotui.net.DataMode.offlineNow() && systemOnline(context)

    /**
     * Whether the active network offers internet access. [onLocal] runs every second during
     * playback, and each answer costs two calls into the system, so the answer is kept for
     * [NETWORK_RECHECK_MS]. A page that starts loading just after the connection dropped fails
     * and is unloaded as before; a song left uncounted meanwhile is sent later by Spotify Catchup.
     */
    private fun systemOnline(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - networkCheckedAt < NETWORK_RECHECK_MS) return systemOnlineKept
        networkCheckedAt = now
        systemOnlineKept = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
        return systemOnlineKept
    }

    private fun dataSaver(context: Context): Boolean = runCatching {
        // Android's Data Saver, or Spotishit's Data saver on a metered connection. A song left
        // uncounted for this reason is sent later by Spotify Catchup, on Wi-Fi. The metered state
        // is kept between network changes, so on an unmetered network this asks the system nothing.
        if (!com.music.spotui.net.MeteredNetwork.isMetered(context)) return@runCatching false
        com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER ||
            context.getSystemService(ConnectivityManager::class.java)?.restrictBackgroundStatus ==
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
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
    /** How long [systemOnline] keeps its answer. */
    private const val NETWORK_RECHECK_MS = 15_000L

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

    /** The page is closed this long after Spotify Catchup gave it back, unless a song plays. */
    private const val CATCHUP_UNLOAD_MS = 20_000L
}
