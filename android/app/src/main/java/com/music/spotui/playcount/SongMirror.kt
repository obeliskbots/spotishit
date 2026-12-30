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

import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectCommandType
import com.music.spotui.connect.ConnectPauseReason
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectResult
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.connect.protocol.TrackUri

/**
 * Keeps the hidden Spotify page on the song Spotishit plays, at the same position and with the same
 * shuffle and repeat, for [PlayCountMirror]. It is told each change of Spotishit's player ([onLocal])
 * and each event of the page, and decides what the page is asked to do and which requests of other
 * Spotify apps Spotishit follows. [host] stands for the phone, the player and Spotify Connect, so
 * that the whole of it runs in a unit test. [borrower] uses the page while nothing plays. Everything
 * runs on the main thread.
 */
internal class SongMirror(private val host: MirrorHost, private val borrower: PageBorrower) : PlayCountPage.Listener {
    private var page: MirrorPage? = null
    private var deviceId: String? = null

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

    /** A song the page lost after Spotify had recorded it. It is not started there again, which would record it twice. */
    private var countedTrackId: String? = null

    /** When Spotify last refused the page the licence of a song (elapsed time), or 0. */
    private var refusedAt = 0L

    /** The song whose first start on the page got no licence, and how many songs in a row were given up for that. */
    private var refusedTrackId: String? = null
    private var refusedSongs = 0

    /** Counts the page's plays, for [CatchupRecorder.onLocal]. */
    private var pagePlay = 0

    /** Until then the page's position is not compared with Spotishit's (see [echo]). */
    private var echoUntil = 0L
    private var graceUntil = 0L

    /** Until then a state from Spotify shows a player command that was already run (see [onPageCommand]). */
    private var commandUntil = 0L

    /** The starts whose answer from Spotify has not come yet. */
    private val ownStarts = OwnStarts()

    /** Shuffle and repeat on the page and on Spotishit's player. */
    private val optionSync = OptionSync()

    /** The list the page was started with, or null when it was started with one song. */
    private var pageList: MirrorList? = null

    /**
     * Whether shuffle was on when the page got its list. After a change of shuffle that list is no
     * longer the order Spotishit plays, until the next start gives the page the new one.
     */
    private var pageListShuffled = false

    /** False once Spotify answered a start with a list on another song; the page then gets one song at a time. */
    private var listsWork = true

    /** When Spotishit began loading [loadingTrack] while it was to play (elapsed time), or 0. */
    private var loadingSince = 0L
    private var loadingTrack: String? = null
    private var lastAlignAt = 0L

    /** The song the page went ahead to, for the log. */
    private var aheadUri: String? = null

    /** The last song that played on the page because Spotishit played it. */
    private var landedUri: String? = null

    /** The song at whose end the page was stopped (see [PlayCountRules.stopsAtEnd]), or null. */
    private var endedUri: String? = null

    /** Since when the page has been loading the song it is on (elapsed time), or 0. */
    private var pageLoadingSince = 0L

    /** Since when the page has no longer been the active device (elapsed time), or 0. */
    private var idleSince = 0L

    /** When the page last got its song again because it had lost it (elapsed time), or 0. */
    private var startedAgainAt = 0L

    /** Until then the page returning to the beginning of its song means that the song was picked again. */
    private var replayUntil = 0L
    private var lastPage: PlayCountPage.PageState? = null
    private var lastLocalTrack: String? = null
    private var lastLocalPositionMs = 0L
    private var lastLocalRow = 0

    /** Where the recording Spotishit plays ends (0 when not known), and whether it played at its last sample. */
    private var lastLocalEndMs = 0L
    private var lastLocalPlaying = false
    private var lastLocalAt = 0L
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

    /** True while the page holds the account's playback for Spotishit's song. Read by Connect on its own thread. */
    @Volatile
    var holds: Boolean = false
        private set

    /** Device ids the page has had in this process. Read by Connect on its own thread. */
    @Volatile
    var deviceIds: Set<String> = emptySet()
        private set

    private val startRunnable = Runnable { sendStart() }
    private val landCheck = Runnable { checkLanded() }
    private val unload = Runnable { closePage("idle") }
    private val strayCheck = Runnable { stopStray() }
    private val aheadCheck = Runnable { stopAhead() }
    private val stoppedCheck = Runnable { resumeStopped() }
    private val endCheck = Runnable { stopAtEnd() }
    private val wrongStartCheck = Runnable { stopWrongStart() }
    private var wrongStartQueued = false

    /** A line for the settings page: what happens to the song that plays now, or null when nothing plays. */
    fun songStatus(): String? {
        val w = want ?: return null
        return when {
            landed && w.playing -> "Counting this song on Spotify"
            landed -> "Paused on Spotify"
            countedTrackId == w.trackId -> "Counting this song on Spotify"
            failedTrackId == w.trackId -> "Spotify did not play this song; it plays in Spotishit only"
            else -> "Starting on Spotify"
        }
    }

    /** Why the song that plays now is not counted, or null. */
    val notCounted: String? get() = lastSkipReason

    /** Whether the page's player can take commands. */
    val isPageReady: Boolean get() = page?.ready == true

    /** Counting was turned off: the song is let go and the page closes. */
    fun switchOff() {
        release(SWITCHED_OFF)
        closePage("setting off")
    }

    fun setLeaveOutAds(on: Boolean) {
        page?.setLeaveOutAds(on)
    }

    /** Another account signed in, or this one signed out: the page still plays for the one before, so it closes. */
    fun accountChanged() {
        val open = page?.takeIf { it.loaded } ?: return
        open.destroy()
        onPageGone("the account changed", signedOut = false)
    }

    /** Spotishit's player ticked while counting is off. The page was released and closed before (see [switchOff]). */
    fun onLocalUncounted() {
        if (want != null) release(SWITCHED_OFF)
        lastLocalTrack = null
    }

    /**
     * Spotishit's player changed or ticked, about once a second while playing. [trackId] is the
     * Spotify track it is on, if any, and [reason] why that song is not counted, or null.
     */
    fun onLocal(snapshot: ConnectSnapshot, trackId: String?, reason: String?) {
        val active = snapshot.state == ConnectPlaybackState.PLAYING || snapshot.state == ConnectPlaybackState.PAUSED
        // Spotify Catchup follows every listen first: it learns whether the page counts this song,
        // and it gives the page back at once when it was sending a play and Spotishit plays again.
        val shown = lastPage
        val w0 = want
        val pageCounting = trackId != null && w0 != null && w0.trackId == trackId && landed && !lent &&
            shown != null && shown.uri == w0.uri && !shown.paused && !shown.ad && !shown.buffering && shown.active != false
        // The page is loading or starting this song and has not failed it yet: the time this takes
        // is expected to be missing from the page's share of the listen.
        val tickAt = host.elapsed()
        val pageStarting = !pageCounting && reason == null && trackId != null && failedTrackId != trackId &&
            (w0 == null || w0.trackId != trackId ||
                (!landed && startingSince > 0L && tickAt - startingSince < PlayCountRules.START_ALLOWANCE_MS) ||
                (landed && tickAt - lastStartAt < PlayCountRules.RESUME_ALLOWANCE_MS))
        val restarted = trackId != null && lastLocalTrack == trackId &&
            PlayCountRules.restarted(
                lastLocalPositionMs, lastLocalEndMs, snapshot.positionMs, playedSinceSample(tickAt),
                nextRow = snapshot.queueIndex == lastLocalRow + 1,
            )
        if (pageCounting && tickAt - lastStartAt >= PlayCountRules.FRESH_MS) refusedSongs = 0
        val pageRefused = trackId != null && failedTrackId == trackId && refusedTrackId == trackId
        borrower.onLocal(snapshot, trackId, reason, restarted, pageCounting, pageStarting, pagePlay, pageRefused)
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
        if (snapshot.state == ConnectPlaybackState.PLAYING) loadingSince = 0L
        val playing = snapshot.state == ConnectPlaybackState.PLAYING || loadingCounts(id, tickAt)
        host.removeCallbacks(unload)
        if (playing) host.removeCallbacks(pausedUnload)
        // A paused song (for example the one restored at start-up) does not load the page; it is
        // loaded once the song plays. While Spotify Catchup sends a play on the page, a paused
        // song leaves the page alone.
        if (!playing && (page?.loaded != true || lent)) {
            rememberLocal(id, snapshot)
            return
        }
        if (lent) returnPage()

        val p = openPage()
        // The page plays the song at the listener's speed, so it keeps step with what is heard.
        matchRate(p, host.localSpeed())

        rememberLocal(id, snapshot)

        val w = want
        if (w == null || w.trackId != id || restarted) {
            if (restarted) log("$id started again: a new play on Spotify")
            if (w?.trackId != id) failedTrackId = null
            countedTrackId = null
            want = Want(id, playing)
            aheadUri = null
            endedUri = null
            landed = false
            starts = 0
            startingSince = if (playing) host.elapsed() else 0L
            // The page's position means nothing until it is on this song.
            echo(PLAY_ECHO_MS)
            host.removeCallbacks(landCheck)
            cancelStart()
            val shown = lastPage
            if (playing && pageHas(id, again = restarted, snapshot.positionMs)) {
                alreadyThere(id)
            } else if (playing) {
                startsAgain = restarted
                queueStart(maxOf(PlayCountRules.START_DELAY_MS, if (restarted) untilPageLoops() else 0L))
            } else if (shown?.paused == false) {
                control("pause")
            }
            return
        }
        if (failedTrackId == id || countedTrackId == id) {
            // The song plays in Spotishit only; a pause still frees the page.
            if (playing != w.playing) {
                w.playing = playing
                if (!playing) unloadWhilePaused()
            }
            return
        }
        // The page became ready (or got its device id) after the song started: it starts now.
        if (playing && w.playing && !landed && starts == 0 && !startQueued) queueStart(0L)

        val now = host.elapsed()
        if (!playing && w.playing && focusTakenByPage(snapshot, now)) {
            // The page asked for audio focus as it started, which paused Spotishit. The page is
            // muted to prevent that; if it happens anyway Spotishit resumes once for the track.
            focusResumedTrack = id
            log("audio focus went to the page as it started: Spotishit resumed")
            host.resumeLocal()
            return
        }
        if (playing != w.playing) {
            w.playing = playing
            if (playing) {
                if (landed && mayControl()) {
                    lastStartAt = now
                    echo(PlayCountRules.ECHO_MS)
                    log("resumed on Spotify at ${snapshot.positionMs} ms")
                    control("seek", mapOf("positionMs" to snapshot.positionMs))
                    control("resume")
                } else {
                    cancelStart()
                    startingSince = now
                    queueStart(0L)
                }
            } else {
                cancelStart()
                if (landed && mayControl()) {
                    echo(PlayCountRules.ECHO_MS)
                    log("paused on Spotify")
                    control("pause")
                } else if (landed) {
                    // Another device took playback over. A later play starts the song on the page again.
                    log("playback moved to another device; the page is left as it is")
                    landed = false
                    starts = 0
                }
                unloadWhilePaused()
            }
            return
        }

        // Same song, same play state: keep the page's settings and position in step.
        syncOptions(snapshot, now)
        val state = lastPage
        if (playing && state != null && leaveOtherSong(state, w, now)) return
        if (playing && landed && endedUri == w.uri && state?.uri == w.uri && mayControl() &&
            PlayCountRules.playsOnAfterStop(snapshot.positionMs, state.durationMs)
        ) {
            endedUri = null
            echo(PlayCountRules.ECHO_MS)
            log("Spotishit went back in ${w.uri}: the page plays on at ${snapshot.positionMs} ms")
            control("seek", mapOf("positionMs" to snapshot.positionMs))
            control("resume")
            return
        }
        if (snapshot.state == ConnectPlaybackState.PLAYING && landed && PlayCountRules.stalled(pageLoadingSince, now) &&
            now - startedAgainAt >= PlayCountRules.AGAIN_GAP_MS && mayControl()
        ) {
            log("the page has been loading ${w.uri} for ${(now - pageLoadingSince) / 1000} s: started again")
            startAgain(now)
            return
        }
        if (snapshot.state == ConnectPlaybackState.PLAYING && landed && idleSince > 0L && now - idleSince >= PlayCountRules.IDLE_PAGE_MS &&
            now - startedAgainAt >= PlayCountRules.AGAIN_GAP_MS && !host.playsElsewhere()
        ) {
            log("no device plays ${w.uri} on Spotify: started again")
            startAgain(now)
            return
        }
        if (playing && landed && now >= echoUntil && state != null && state.uri == w.uri && !state.paused && !state.ad && !state.buffering) {
            val pageMs = state.positionAt(host.clock(), pageRate)
            if (mayControl() && PlayCountRules.shouldAlign(pageMs, snapshot.positionMs, now - lastAlignAt)) {
                lastAlignAt = now
                echo(PlayCountRules.ECHO_MS)
                log("page ${pageMs - snapshot.positionMs} ms out of step: moved to ${snapshot.positionMs} ms")
                control("seek", mapOf("positionMs" to snapshot.positionMs))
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
            borrower.onPageReadyChanged()
            return
        }
        host.sampleLocal()
    }

    override fun onPageDevice(id: String) {
        if (id == deviceId) return
        deviceId = id
        deviceIds = (deviceIds + id).let { if (it.size > 4) it.drop(it.size - 4).toSet() else it }
        log("page device ${id.take(8)}")
        if (lent) {
            borrower.onPageReadyChanged()
            return
        }
        host.sampleLocal()
    }

    override fun onPageState(state: PlayCountPage.PageState) {
        val before = lastPage
        lastPage = state
        if (lent) {
            borrower.onPageState(state)
            return
        }
        if (state.uri == askedUri) askedUri = null
        val w = want
        val now = host.elapsed()
        if (before != null && before.uri == state.uri &&
            PlayCountRules.restarted(before.positionAt(host.clock(), pageRate), before.durationMs, state.positionMs)
        ) loopedAt = now
        pageLoadingSince = when {
            !state.buffering || state.paused || state.ad -> 0L
            before?.uri != state.uri || pageLoadingSince == 0L -> now
            else -> pageLoadingSince
        }
        if (state.active != false) idleSince = 0L else if (idleSince == 0L) idleSince = now
        if (state.ad && before?.ad != true) {
            adSince = now
            log("advertisement item on the page")
        } else if (!state.ad && before?.ad == true) {
            log("advertisement item over after ${(now - adSince) / 1000} s")
            adSince = 0L
        }
        if (w == null || (!w.playing && state.uri != w.uri)) {
            // Spotishit plays nothing, yet the page plays: another app may just have sent playback to
            // the page's device, and that command is being run on Spotishit's player. If Spotishit
            // has not taken the song over shortly, the page is paused so it never plays on its own.
            // A song that nobody asked for came from a start that was overtaken by a pause.
            if (!state.paused && !state.ad && state.active == true) {
                host.removeCallbacks(strayCheck)
                host.postDelayed(strayCheck, if (w == null || now < graceUntil) STRAY_MS else 0L)
            }
            if (w == null) return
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
                control("resume")
            }
            return
        }
        if (state.uri == w.uri) host.currentSnapshot()?.let { syncOptions(it, now) }
        // A page that has not found out yet whether it is the active device may show another one's song.
        val here = state.active ?: (starts > 0)
        if (state.uri == w.uri && !state.paused && here && !isPlayBefore(state)) {
            // A song the page came to without a start needs none any more.
            if (starts == 0) starts = 1
            cancelStart()
            if (!landed) {
                landed = true
                startsAgain = false
                startingSince = 0L
                host.removeCallbacks(landCheck)
                log("${w.uri} plays on Spotify")
            }
            landedUri = w.uri
            endedUri = null
            cancelWrongStartCheck()
            ownStarts.landed(w.uri, now)
            if (now < replayUntil && w.playing &&
                state.positionAt(host.clock(), pageRate) < PlayCountRules.REPLAY_START_MS
            ) {
                replayUntil = 0L
                echo(PlayCountRules.ECHO_MS)
                log("${w.uri} was picked again on another device: it starts again on Spotishit")
                host.follow(ConnectCommand(commandType = ConnectCommandType.SEEK, positionMs = 0L))
            }
            // Spotishit was paused while the start was on its way.
            if (!w.playing) {
                host.removeCallbacks(strayCheck)
                host.postDelayed(strayCheck, pausedPageAt + PAUSE_GAP_MS - now)
                return
            }
            host.removeCallbacks(stoppedCheck)
            host.removeCallbacks(endCheck)
            host.postDelayed(endCheck, 0L)
            return
        }
        if (endedUri == w.uri && state.uri == w.uri) return
        if (landed && state.uri == w.uri && state.paused && w.playing && state.active == true) {
            // Every pause asked for on another device comes as a state of its own (followState), so
            // a page that is paused without one has stopped by itself.
            host.removeCallbacks(stoppedCheck)
            host.postDelayed(stoppedCheck, PlayCountRules.STOPPED_MS)
            return
        }
        leaveOtherSong(state, w, now)
    }

    /**
     * Whether the page is still in an earlier play of the wanted song, which Spotishit has begun
     * again: the start of the new play is on its way.
     */
    private fun isPlayBefore(state: PlayCountPage.PageState): Boolean {
        val far = state.positionAt(host.clock(), pageRate) - lastLocalPositionMs >= PlayCountRules.FRESH_MS
        return if (startsAgain && !pageLooped()) startQueued || far else startQueued && far
    }

    /**
     * How long a song that starts again waits for the page: with repeat for one song on, the page is
     * about to begin it again by itself, and a start on top of that would only be another request.
     */
    private fun untilPageLoops(): Long {
        val shown = lastPage ?: return 0L
        if (shown.uri != landedUri || shown.paused || shown.ad || shown.options?.repeat != REPEAT_SONG || shown.durationMs <= 0L) return 0L
        val left = ((shown.durationMs - shown.positionAt(host.clock(), pageRate)) / pageRate).toLong()
        return if (left < LOOP_WAIT_MS) left.coerceAtLeast(0L) + LOOP_REPORT_MS else 0L
    }

    /** Whether the page began its song again by itself a moment ago, as it does with repeat for one song. */
    private fun pageLooped(): Boolean = loopedAt > 0L && host.elapsed() - loopedAt < PlayCountRules.FRESH_MS

    /**
     * Looks whether the page plays another song than [w], which had started there. Asked with each
     * report of the page and with each sample of Spotishit: a page that changed its song while
     * reports were not compared ([echo]) says nothing more until that song ends. While the start of
     * [w] is on its way, a song that is neither [w] nor the one Spotishit just left is stopped.
     */
    private fun leaveOtherSong(state: PlayCountPage.PageState, w: Want, now: Long): Boolean {
        if (landed && w.playing && refusedAt > 0L && refusedAt >= lastStartAt && localRemainingMs(now) > PlayCountRules.AHEAD_MS &&
            PlayCountRules.wentOnByItself(state.uri, w.uri, state.ad, state.paused, inGrace = now < graceUntil)
        ) {
            leaveRefused(w, now)
            return true
        }
        if (!landed && w.playing && now >= graceUntil && mayControl() && playsAnother(state, w) && !wrongStartQueued) {
            wrongStartQueued = true
            host.postDelayed(wrongStartCheck, PlayCountRules.WRONG_START_MS)
        }
        if (!landed || now < echoUntil ||
            !PlayCountRules.wentOnByItself(state.uri, w.uri, state.ad, state.paused, inGrace = now < graceUntil)
        ) return false
        if (!PlayCountRules.aheadOfLocal(state.uri, nextLocalUri(), localRemainingMs(now))) {
            leaveWrongSong(state.uri)
        } else if (aheadUri != state.uri) {
            log("the page is ahead on ${state.uri}, the next song")
            aheadUri = state.uri
            host.removeCallbacks(aheadCheck)
            host.postDelayed(aheadCheck, PlayCountRules.AHEAD_MS + 1_000L)
        }
        return true
    }

    /** Whether the page plays a song that is neither [w] nor the one Spotishit just left. */
    private fun playsAnother(state: PlayCountPage.PageState, w: Want): Boolean =
        PlayCountRules.stopsBeforeStart(state.uri, w.uri, landedUri, state.ad, state.paused, first = true)

    /** The page still plays a song that nobody asked for while Spotishit's song is on its way there. */
    private fun stopWrongStart() {
        wrongStartQueued = false
        val w = want ?: return
        val state = lastPage ?: return
        if (landed || lent || host.elapsed() < graceUntil || !playsAnother(state, w)) return
        log("the page plays ${state.uri} while ${w.uri} starts: paused")
        control("pause")
    }

    /**
     * Stops the page shortly before its song ends when it would go on to a song that Spotishit does
     * not play next, and otherwise comes back when that moment is near.
     */
    private fun stopAtEnd() {
        val w = want ?: return
        val state = lastPage ?: return
        if (!landed || lent || !w.playing || !mayControl()) return
        if (state.uri != w.uri || state.paused || state.ad || state.durationMs <= 0L) return
        val left = PlayCountRules.untilStop(state.positionAt(host.clock(), pageRate), state.durationMs, pageRate)
        if (left > END_STEP_MS) {
            host.removeCallbacks(endCheck)
            host.postDelayed(endCheck, left)
            return
        }
        val shuffled = pageListShuffled || state.options?.shuffle == true
        val pageNext = if (shuffled) null else pageList?.after(w.uri)
        if (!PlayCountRules.stopsAtEnd(pageNext, nextLocalUri(), repeatsSong = state.options?.repeat == REPEAT_SONG)) return
        endedUri = w.uri
        echo(PlayCountRules.ECHO_MS)
        log("the page waits at the end of ${w.uri} for Spotishit's next song")
        control("pause")
    }

    /**
     * The page lost the song Spotishit plays: it is started there again, at Spotishit's position,
     * unless Spotify has this listen already.
     */
    private fun startAgain(now: Long) {
        if (leaveCounted()) return
        startedAgainAt = now
        startsAgain = false
        landed = false
        starts = 0
        startingSince = now
        queueStart(0L)
    }

    /**
     * Leaves a song the page does not play to Spotishit when Spotify has recorded this listen; a new
     * start would be a second play in the account's history. Spotishit's own device shows it from now on.
     */
    private fun leaveCounted(): Boolean {
        val w = want ?: return false
        if (!borrower.isCounted(w.trackId)) return false
        log("${w.uri} is counted already: not started on Spotify again")
        countedTrackId = w.trackId
        cancelStart()
        host.removeCallbacks(landCheck)
        landed = false
        startingSince = 0L
        if (lastPage?.paused == false) control("pause")
        setHolds(false)
        return true
    }

    /**
     * The page plays another song than the wanted one and nothing asked for it, for example after an
     * advertisement item. The wanted song is started there again while enough of it is left;
     * otherwise the page is paused until Spotishit's next song.
     */
    private fun leaveWrongSong(uri: String?) {
        val now = host.elapsed()
        if (want?.playing == true && localRemainingMs(now) >= PlayCountRules.AGAIN_LEFT_MS &&
            now - startedAgainAt >= PlayCountRules.AGAIN_GAP_MS && mayControl()
        ) {
            log("the page went on to $uri by itself: Spotishit's song is started there again")
            startAgain(now)
            return
        }
        log("the page went on to $uri by itself: paused")
        landed = false
        echo(PlayCountRules.ECHO_MS)
        control("pause")
    }

    /**
     * Spotify gave the page no licence for [w], so the page left it after a moment. Left alone it would
     * try one song of the list after the other, each with several messages to all of the account's
     * devices. The song is started once more, since a refusal can pass, and then plays in Spotishit only.
     */
    private fun leaveRefused(w: Want, now: Long) {
        refusedAt = 0L
        if (refusedTrackId != w.trackId && refusedSongs < PlayCountRules.REFUSED_SONGS) {
            refusedTrackId = w.trackId
            log("no licence for ${w.uri}: started once more")
            startAgain(now)
            return
        }
        refusedTrackId = w.trackId
        refusedSongs++
        log("no licence for ${w.uri}: it plays in Spotishit only")
        failedTrackId = w.trackId
        landed = false
        cancelStart()
        host.removeCallbacks(landCheck)
        startingSince = 0L
        echo(PlayCountRules.ECHO_MS)
        control("pause")
        setHolds(false)
    }

    /** Runs a while after the page went ahead to the next song: Spotishit should have arrived there. */
    private fun stopAhead() {
        val w = want ?: return
        val state = lastPage ?: return
        if (landed && PlayCountRules.wentOnByItself(state.uri, w.uri, state.ad, state.paused, inGrace = false)) leaveWrongSong(state.uri)
    }

    /** The page is still paused although Spotishit plays and no other device asked for it: it plays on. */
    private fun resumeStopped() {
        val w = want ?: return
        val state = lastPage ?: return
        val now = host.elapsed()
        if (!landed || !w.playing || state.uri != w.uri || !state.paused || state.ad || !mayControl()) return
        if (stoppedResumedAt > 0L && now - stoppedResumedAt < PlayCountRules.STOPPED_GAP_MS) return
        val snapshot = host.currentSnapshot() ?: return
        if (snapshot.state != ConnectPlaybackState.PLAYING) return
        stoppedResumedAt = now
        echo(PlayCountRules.ECHO_MS)
        log("the page stopped by itself: resumed at ${snapshot.positionMs} ms")
        control("seek", mapOf("positionMs" to snapshot.positionMs))
        control("resume")
    }

    /**
     * Whether Spotishit counts as playing [id] while it loads: the page goes on with a song it
     * already plays, and with the next song when another device moved it there first.
     */
    private fun loadingCounts(id: String, now: Long): Boolean {
        if (!host.localLoading()) {
            loadingSince = 0L
            loadingTrack = null
            return false
        }
        if (loadingTrack != id || loadingSince == 0L) {
            loadingTrack = id
            loadingSince = now
        }
        if (!PlayCountRules.loadingCounts(loadingSince, now)) return false
        val w = want
        return if (w?.trackId == id) w.playing else pageHas(id, again = false, positionMs = 0L)
    }

    /**
     * Whether the page plays the song [id], which Spotishit begins at [positionMs], or was told to by
     * another device a moment ago, before its next report. A song that starts [again] is a new play,
     * which the page has only when it began the song again itself. One the page is already far into is
     * a new play too, and a start that is still on its way to the page would take it to another song.
     */
    private fun pageHas(id: String, again: Boolean, positionMs: Long): Boolean {
        val uri = TrackUri.TRACK_PREFIX + id
        val now = host.elapsed()
        val asked = askedUri?.takeIf { now - askedAt < PlayCountRules.ASKED_MS }
        if (ownStarts.leadElsewhere(uri, now) || (asked != null && asked != uri)) return false
        return if (again) pageLooped() && pageIsOn(uri, positionMs) else pageIsOn(uri, positionMs) || asked != null
    }

    /** Whether the page plays [uri] and is not far past [positionMs]. */
    private fun pageIsOn(uri: String, positionMs: Long): Boolean {
        val shown = lastPage ?: return false
        // Until the page has read the device list it may show what another device plays.
        if (shown.uri != uri || shown.paused || shown.active != true) return false
        if (PlayCountRules.stalled(pageLoadingSince, host.elapsed())) return false
        return shown.positionAt(host.clock(), pageRate) - positionMs < PlayCountRules.FRESH_MS
    }

    /** The page already plays the wanted song: another device picked it there, or the page went on to it. */
    private fun alreadyThere(id: String) {
        landed = true
        startsAgain = false
        pagePlay++
        landedUri = TrackUri.TRACK_PREFIX + id
        startingSince = 0L
        host.removeCallbacks(landCheck)
        setHolds(true)
        log("spotify:track:$id already plays on Spotify")
    }

    private fun nextLocalUri(): String? = host.currentSnapshot()?.let { it.queueUris.getOrNull(it.queueIndex + 1) }

    /** How much of Spotishit's song is left, from its last sample. */
    private fun localRemainingMs(now: Long): Long {
        if (lastLocalEndMs <= 0L) return Long.MAX_VALUE
        return lastLocalEndMs - lastLocalPositionMs - playedSinceSample(now)
    }

    /** How much of its song Spotishit has played since its last sample. */
    private fun playedSinceSample(now: Long): Long =
        if (lastLocalPlaying) ((now - lastLocalAt).coerceAtLeast(0L) * host.localSpeed()).toLong() else 0L

    /** Has shuffle and repeat follow the side that changed them (see [OptionSync]). */
    private fun syncOptions(snapshot: ConnectSnapshot, now: Long) {
        val w = want ?: return
        val state = lastPage ?: return
        if (!landed || state.uri != w.uri || state.ad || !mayControl()) return
        val page = state.options ?: return
        val local = PageOptions.of(snapshot.shuffleEnabled, snapshot.repeatMode)
        when (val step = optionSync.step(page, local, now)) {
            OptionSync.Step.None -> Unit
            is OptionSync.Step.ToPage -> {
                log("page set to shuffle=${local.shuffle} repeat=${local.repeat}")
                if (optionSync.needs(page, local) { it.shuffle }) control("shuffle", mapOf("on" to local.shuffle))
                if (optionSync.needs(page, local) { it.repeat }) control("repeat", mapOf("mode" to local.repeat))
            }
            is OptionSync.Step.ToLocal -> {
                log("Spotify asked the page: shuffle=${page.shuffle} repeat=${page.repeat}; Spotishit follows")
                host.follow(
                    ConnectCommand(
                        commandType = ConnectCommandType.SET_OPTIONS,
                        shuffle = page.shuffle.takeIf { it != local.shuffle },
                        repeatMode = page.connectRepeat.takeIf { page.repeat != local.repeat },
                    ),
                )
            }
        }
    }

    override fun onPageCommand(dealerText: String) {
        if (lent) {
            // Spotify Catchup holds the page: nothing it receives is run on Spotishit's player.
            borrower.onPageCommand(dealerText)
            return
        }
        val now = host.elapsed()
        val state = TrackPlaybackCommand.parse(dealerText)
        if (state == null) {
            // A Spotify Connect player command: run by the Connect coordinator's own handler. The
            // state Spotify sends for the same request is not run a second time.
            graceUntil = now + COMMAND_GRACE_MS
            echo(PlayCountRules.ECHO_MS)
            if (dealerText.contains(PLAYER_COMMAND)) commandUntil = now + COMMAND_STATE_MS
            val ownStart = want?.trackId?.takeIf { now - lastStartAt < OWN_START_MS }
            host.runCommand(dealerText, ownStart)
            return
        }
        followState(state, now)
    }

    private var lastTrackState: TrackPlaybackCommand? = null

    /** The song Spotify last told the page to play and when, until the page reports it or is paused. */
    private var askedUri: String? = null
    private var askedAt = 0L

    /**
     * A track-playback state from Spotify. The one that answers a start of Spotishit's own is told
     * apart by its song (see [OwnStarts]); every other one is a request of another Spotify app and
     * is followed when it disagrees with Spotishit, however soon after a start or a seek it comes.
     */
    private fun followState(received: TrackPlaybackCommand, now: Long) {
        val shownBefore = lastPage
        val nearEnd = shownBefore != null && shownBefore.durationMs > 0L &&
            shownBefore.positionAt(host.clock(), pageRate) >= shownBefore.durationMs - 5_000L
        val state = TrackPlaybackCommand.withMove(received, lastTrackState, nearEnd)
        lastTrackState = state
        askedUri = state.uri.takeIf { !state.paused }
        askedAt = now
        log("track-playback state ${state.uri} paused=${state.paused} seek=${state.seekToMs} move=${state.move} ${state.trace}")
        if (now < commandUntil) return
        val w = want
        when (ownStarts.match(state, now)) {
            OwnStarts.Match.ANSWER -> {
                // The page now has the settings of that start, which Spotishit may have changed since.
                optionSync.reset()
                return
            }
            OwnStarts.Match.WRONG_SONG -> {
                // Nobody asked for that song, so Spotishit's goes on; checkLanded starts it again.
                log("the start led to another song: not followed")
                return
            }
            OwnStarts.Match.WRONG_SONG_OF_LIST -> {
                log("the list led to another song: started with one song from now on")
                listsWork = false
                if (w?.playing == true && !landed) {
                    starts = 0
                    queueStart(0L)
                }
                return
            }
            OwnStarts.Match.NONE -> Unit
        }
        val snapshot = host.currentSnapshot() ?: return
        // Without a mirrored song only a request to play is followed (another app sent playback
        // to the page's device); a paused or cleared page then needs nothing.
        if (w == null && state.paused) return
        val localId = snapshot.spotifyTrackId?.takeIf(TrackUri::isValidTrackId) ?: TrackUri.extractTrackId(snapshot.trackUri)
        val localUri = localId?.let { TrackUri.TRACK_PREFIX + it }
        val queue = snapshot.queueUris
        val index = snapshot.queueIndex
        val shown = lastPage
        val pageNearEnd = shown != null && shown.durationMs > 0L &&
            shown.positionAt(host.clock(), pageRate) >= shown.durationMs - 5_000L
        val follow = TrackPlaybackCommand.follow(
            command = state,
            localUri = localUri,
            // A song that is loading plays in a moment, so a pause asked for now is meant for it.
            localPlaying = snapshot.state == ConnectPlaybackState.PLAYING ||
                host.localLoading(),
            localPositionMs = snapshot.positionMs,
            nextUri = queue.getOrNull(index + 1),
            previousUri = queue.getOrNull(index - 1),
            pageNearEnd = pageNearEnd,
            ownList = pageList?.contextUri,
            queue = queue,
        )
        val command = when (follow) {
            TrackPlaybackCommand.Follow.None -> {
                if (state.startsSong && state.uri == localUri && snapshot.positionMs > PlayCountRules.REPLAY_MIN_MS) {
                    replayUntil = now + PlayCountRules.REPLAY_MS
                    echo(PlayCountRules.ECHO_MS)
                }
                return
            }
            TrackPlaybackCommand.Follow.Pause -> ConnectCommand(commandType = ConnectCommandType.PAUSE)
            TrackPlaybackCommand.Follow.Resume -> ConnectCommand(commandType = ConnectCommandType.RESUME)
            is TrackPlaybackCommand.Follow.Seek -> ConnectCommand(commandType = ConnectCommandType.SEEK, positionMs = follow.positionMs)
            TrackPlaybackCommand.Follow.Next -> {
                val row = MirrorList.nextRow(state.uri, queue, index, snapshot.shuffleEnabled && pageListShuffled)
                ConnectCommand(
                    commandType = ConnectCommandType.SKIP_NEXT,
                    trackUri = queue.getOrNull(row),
                    spotifyTrackId = TrackUri.extractTrackId(queue.getOrNull(row)),
                    queueIndex = row,
                )
            }
            TrackPlaybackCommand.Follow.Previous -> ConnectCommand(commandType = ConnectCommandType.SKIP_PREV, boolValue = true)
            is TrackPlaybackCommand.Follow.Play -> ConnectCommand(
                commandType = ConnectCommandType.PLAY,
                trackUri = follow.uri,
                spotifyTrackId = TrackUri.extractTrackId(follow.uri),
                positionMs = follow.positionMs,
                boolValue = follow.paused,
                contextUri = follow.contextUri ?: follow.uri,
                queueTrackUris = follow.following,
                // Shuffle on the desktop comes with the pick; the phone's own shuffle is kept otherwise.
                shuffle = if (follow.shuffled) true else null,
            )
        }
        log("Spotify asked the page: $follow; Spotishit follows")
        graceUntil = now + COMMAND_GRACE_MS
        // Both sides move now; their positions are compared again once they have settled.
        echo(PlayCountRules.ECHO_MS)
        when (follow) {
            TrackPlaybackCommand.Follow.Pause -> w?.playing = false
            // A song that is not on the page yet is started there once Spotishit plays it.
            TrackPlaybackCommand.Follow.Resume -> if (landed) w?.playing = true
            // A start that still waits belongs to the song that is left now.
            TrackPlaybackCommand.Follow.Next, TrackPlaybackCommand.Follow.Previous, is TrackPlaybackCommand.Follow.Play -> cancelStart()
            else -> Unit
        }
        host.follow(command)
    }

    override fun onPageGone(reason: String, signedOut: Boolean) {
        log("page closed: $reason")
        if (lent) {
            lent = false
            page = null
            forgetPage()
            setHolds(false)
            borrower.onPageGone()
            return
        }
        val stillWanted = want
        release(reason, pausePage = false)
        // What the page last said no longer holds; the next page has a device of its own.
        forgetPage()
        if (!signedOut && stillWanted != null) {
            // A crashed renderer is replaced at the next tick.
            host.postDelayed({ host.sampleLocal() }, 2_000L)
        }
    }

    override fun onPageRefused() {
        if (lent) borrower.onPageRefused() else refusedAt = host.elapsed()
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
    fun holdsPlayingSong(): Boolean = want?.playing == true

    /**
     * Gives the page to Spotify Catchup, loading it when needed. False while Spotishit plays or when
     * there can be no page. A paused song that the page still held is let go first; it is started on
     * the page again when it plays.
     */
    fun lendPage(): Boolean {
        if (want?.playing == true || !host.pageAllowed()) return false
        if (want != null) release("Spotify Catchup", pausePage = false)
        host.removeCallbacks(unload)
        host.removeCallbacks(pausedUnload)
        host.removeCallbacks(strayCheck)
        val p = openPage()
        lent = true
        setHolds(true)
        // Missed plays are sent at 1x, for exactly as long as they were heard.
        matchRate(p, 1f)
        log("page lent to Spotify Catchup")
        return true
    }

    /** The page, loaded when it is not. */
    private fun openPage(): MirrorPage = host.openPage(page).also { page = it }

    /** Asks [p] to play songs at [speed] when it plays at another speed. */
    private fun matchRate(p: MirrorPage, speed: Float) {
        if (kotlin.math.abs(speed - pageRate) <= 0.001f) return
        pageRate = speed
        // Sent to two decimals: the speed steps are 0.05, and a float widened to a double would
        // carry digits the setting never had.
        p.run("rate", mapOf("rate" to Math.round(speed * 100f) / 100.0))
        host.removeCallbacks(endCheck)
        host.postDelayed(endCheck, 0L)
    }

    /** Spotify Catchup is done with the page; it is closed after a short while unless a song plays. */
    fun returnPage() {
        if (!lent) return
        lent = false
        // A song that plays now takes the page and holds it again as it starts.
        if (want == null) setHolds(false)
        log("page back from Spotify Catchup")
        if (want == null && page != null) {
            host.removeCallbacks(unload)
            host.postDelayed(unload, CATCHUP_UNLOAD_MS)
        }
    }

    /** Whether the lent page can take a start: its script answered and it has a device id. */
    fun lentPageReady(): Boolean = lent && isPageReady && deviceId != null

    /** The lent page's Spotify Connect device id. */
    fun lentDevice(): String? = if (lent) deviceId else null

    /** The lent page's last player state. */
    fun lentState(): PlayCountPage.PageState? = if (lent) lastPage else null

    /** Runs a page script command on the lent page. */
    fun lentRun(command: String, args: Map<String, Any?> = emptyMap()) {
        if (lent) page?.run(command, args)
    }

    // ---- internals ------------------------------------------------------------------------

    private var lastStartAt = 0L
    private var startQueued = false

    /** The wanted song is the one the page played before, from its beginning again (repeat one, or a replay), and has not begun there yet. */
    private var startsAgain = false

    /** When the page last began its song again by itself (elapsed time), or 0. */
    private var loopedAt = 0L

    /** When the page was last paused because Spotishit is, and last resumed after it stopped by itself. */
    private var pausedPageAt = 0L
    private var stoppedResumedAt = 0L
    private var focusResumedTrack: String? = null

    private fun mayControl(): Boolean =
        PlayCountRules.mayControl(lastPage?.active, playsElsewhere = host.playsElsewhere())

    /** Sends a pause, resume or seek to the page unless another device plays (see [PlayCountRules.mayControl]). */
    private fun control(command: String, args: Map<String, Any?> = emptyMap()) {
        if (command == "pause") askedUri = null
        if (mayControl()) page?.run(command, args) else log("$command not sent to the page: another device is active")
    }

    /** A focus loss that came right after the page started, and not from a call. */
    private fun focusTakenByPage(snapshot: ConnectSnapshot, now: Long): Boolean {
        if (snapshot.pauseReason != ConnectPauseReason.AUDIO_FOCUS_LOSS) return false
        return now - lastStartAt <= FOCUS_WINDOW_MS && focusResumedTrack != want?.trackId && !host.inCall()
    }

    private fun queueStart(delayMs: Long) {
        host.removeCallbacks(startRunnable)
        startQueued = true
        host.postDelayed(startRunnable, delayMs)
    }

    private fun cancelStart() {
        host.removeCallbacks(startRunnable)
        startQueued = false
    }

    private fun cancelWrongStartCheck() {
        host.removeCallbacks(wrongStartCheck)
        wrongStartQueued = false
    }

    private fun sendStart() {
        startQueued = false
        val w = want ?: return
        val p = page ?: return
        val device = deviceId
        if (!w.playing || failedTrackId == w.trackId) return
        if (!p.ready || device == null) return // started again from onPageReady / onPageDevice
        if (starts >= PlayCountRules.MAX_STARTS) return
        val snapshot = host.currentSnapshot()
        val positionMs = snapshot?.positionMs ?: 0L
        if (starts == 0 && !landed && pageHas(w.trackId, again = startsAgain, positionMs)) {
            // The page went on to this song, by itself or on request, while the start waited.
            alreadyThere(w.trackId)
            return
        }
        if (leaveCounted()) return
        val shown = lastPage
        if (shown != null && PlayCountRules.stopsBeforeStart(shown.uri, w.uri, landedUri, shown.ad, shown.paused, first = starts == 0)) {
            log("the page plays ${shown.uri}: paused before the start")
            control("pause")
        }
        starts++
        pagePlay++
        lastStartAt = host.elapsed()
        pageLoadingSince = 0L
        idleSince = 0L
        replayUntil = 0L
        landed = false
        echo(PLAY_ECHO_MS)
        setHolds(true)
        p.run("lowQuality")
        val trackId = w.trackId
        // The page gets Spotishit's queue around the song. A start that failed is tried with the
        // song alone.
        val list = if (snapshot != null && listsWork && starts == 1) {
            MirrorList.of(w.uri, snapshot.queueUris, snapshot.queueIndex, snapshot.contextUri)
        } else {
            null
        }
        val options = snapshot?.let { PageOptions.of(it.shuffleEnabled, it.repeatMode) }
        pageList = list
        pageListShuffled = list != null && snapshot?.shuffleEnabled == true
        optionSync.reset()
        log("starting ${w.uri} at $positionMs ms (try $starts, ${list?.let { "row ${it.index} of ${it.tracks.size}" } ?: "alone"})")
        start(device, trackId, positionMs, list, options) { result ->
            log("start refused: ${result.message}")
            // A refused start (often right after the page's device joined) is tried again
            // soon instead of after the full landing wait.
            if (want === w && !landed) {
                val wait = if (result.retryAfterMs > 0L) result.retryAfterMs.coerceIn(1_000L, 8_000L) else REFUSED_RETRY_MS
                host.removeCallbacks(landCheck)
                host.postDelayed(landCheck, wait)
            }
        }
        host.removeCallbacks(landCheck)
        host.postDelayed(landCheck, PlayCountRules.LAND_MS)
    }

    /**
     * Asks Spotify to start [trackId] on the page's [device]; [refused] runs on the main thread when
     * that failed. Spotify Catchup starts its plays here as well: an answer can come after it gave
     * the page back, and must not be taken for a request of another app then (see [OwnStarts]).
     */
    fun start(
        device: String,
        trackId: String,
        positionMs: Long,
        list: MirrorList? = null,
        options: PageOptions? = null,
        refused: (ConnectResult) -> Unit,
    ) {
        val uri = TrackUri.TRACK_PREFIX + trackId
        val sentAt = host.elapsed()
        ownStarts.sent(uri, positionMs, list?.contextUri, sentAt)
        host.start(device, trackId, positionMs, list, options) { result ->
            ownStarts.replied(uri, sentAt, reply = !result.unanswered, host.elapsed())
            if (!result.isSuccess) refused(result)
        }
    }

    private fun checkLanded() {
        val w = want ?: return
        if (landed || !w.playing) return
        val now = host.elapsed()
        if (PlayCountRules.waitForAd(lastPage?.ad == true, adSince, now)) {
            // The player put an advertisement item before the track. Starting the track again
            // would only schedule the item again, so the start waits for the item to end.
            host.removeCallbacks(landCheck)
            host.postDelayed(landCheck, PlayCountRules.LAND_MS)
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
        control("pause")
        setHolds(false)
    }

    /** Stops mirroring the current song; the page is paused unless [pausePage] is false. */
    private fun release(reason: String, pausePage: Boolean = true) {
        cancelStart()
        host.removeCallbacks(landCheck)
        val w = want
        if (w != null) {
            log("stopped: $reason")
            if (pausePage && (landed || starts > 0)) {
                echo(PlayCountRules.ECHO_MS)
                control("pause")
            }
        }
        want = null
        landed = false
        starts = 0
        startingSince = 0L
        pageList = null
        ownStarts.clear()
        askedUri = null
        askedAt = 0L
        lastTrackState = null
        optionSync.reset()
        endedUri = null
        listOf(aheadCheck, stoppedCheck, endCheck).forEach(host::removeCallbacks)
        cancelWrongStartCheck()
        setHolds(false)
        // The idle timer starts when a mirrored song ends; idle ticks after that do not move it.
        if (w != null && page?.loaded == true) {
            host.removeCallbacks(unload)
            host.postDelayed(unload, PlayCountRules.IDLE_UNLOAD_MS)
        }
    }

    private fun unloadWhilePaused() {
        host.removeCallbacks(pausedUnload)
        host.postDelayed(pausedUnload, pausedUnloadDelay())
    }

    /**
     * How long a paused song keeps the page: [PAUSED_UNLOAD_MS] while Spotishit is on screen,
     * where the listener is likely to resume soon, and [HIDDEN_PAUSED_UNLOAD_MS] otherwise.
     */
    fun pausedUnloadDelay(): Long =
        if (host.onScreen()) PAUSED_UNLOAD_MS else HIDDEN_PAUSED_UNLOAD_MS

    /**
     * Spotishit left the screen. A song that is paused then keeps the page only for
     * [HIDDEN_PAUSED_UNLOAD_MS].
     */
    fun appHidden() {
        if (want?.playing != false || page == null) return
        host.removeCallbacks(pausedUnload)
        host.postDelayed(pausedUnload, HIDDEN_PAUSED_UNLOAD_MS)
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
        if (lent || want?.playing == true || state.paused || state.ad) return
        log("the page plays ${state.uri} without Spotishit: paused")
        pausedPageAt = host.elapsed()
        echo(PlayCountRules.ECHO_MS)
        control("pause")
    }

    private fun closePage(reason: String) {
        host.removeCallbacks(unload)
        val p = page ?: return
        if (want != null || lent) return
        log("page closed ($reason)")
        p.destroy()
        page = null
        forgetPage()
        // When the page's device leaves, Spotify may list no active device for a moment. Spotishit's
        // own device then sends its state again so it is the active player while music plays.
        host.postDelayed({ host.holdsChanged() }, DEVICE_LEFT_RESEND_MS)
    }

    private fun forgetPage() {
        deviceId = null
        lastPage = null
        lastTrackState = null
        askedUri = null
        pageLoadingSince = 0L
        idleSince = 0L
        adSince = 0L
        loopedAt = 0L
        refusedAt = 0L
    }

    private fun setHolds(value: Boolean) {
        if (holds == value) return
        holds = value
        host.holdsChanged()
    }

    private fun echo(ms: Long) {
        echoUntil = maxOf(echoUntil, host.elapsed() + ms)
    }

    private fun rememberLocal(trackId: String?, snapshot: ConnectSnapshot) {
        lastLocalTrack = trackId
        lastLocalPositionMs = snapshot.positionMs
        lastLocalRow = snapshot.queueIndex
        lastLocalEndMs = listOf(snapshot.durationMs, snapshot.endMs).filter { it > 0L }.minOrNull() ?: 0L
        lastLocalPlaying = snapshot.state == ConnectPlaybackState.PLAYING
        lastLocalAt = host.elapsed()
    }

    private fun log(line: String) = host.log(line)

    private companion object {
        /** The page has settled on a started song within this time. */
        const val PLAY_ECHO_MS = 6_000L

        /** The page is asked to pause again at most this often while Spotishit is paused. */
        const val PAUSE_GAP_MS = 1_000L

        /** The address of a Spotify Connect player command, and how long its own state may follow it. */
        const val PLAYER_COMMAND = "hm://connect-state/v1/player/command"
        const val COMMAND_STATE_MS = 1_500L

        /** After a command from another device, the page's track changes are its own for this long. */
        const val COMMAND_GRACE_MS = 6_000L

        /** A play command for the current track this soon after the page was started is the start itself. */
        const val OWN_START_MS = 8_000L

        /** After the page closes, Spotishit's device reports its state again after this long. */
        const val DEVICE_LEFT_RESEND_MS = 2_500L

        /** A start the page's device refused is tried again after this long. */
        const val REFUSED_RETRY_MS = 2_000L

        /** The end of a song counts as reached this long before the place where the page stops. */
        const val END_STEP_MS = 250L

        /** A page this close to the end of a song it repeats is waited for, and has told of the new play this much later. */
        const val LOOP_WAIT_MS = 3_000L
        const val LOOP_REPORT_MS = 1_000L

        /** [PageOptions.repeat] for one song. */
        const val REPEAT_SONG = 2

        /** A focus loss this soon after a start of the page may have come from the page. */
        const val FOCUS_WINDOW_MS = 5_000L

        /** How long the page may play without a mirrored song before it is paused. */
        const val STRAY_MS = 4_000L

        /** The page is closed this long after Spotify Catchup gave it back, unless a song plays. */
        const val CATCHUP_UNLOAD_MS = 20_000L

        const val PAUSED_UNLOAD_MS = 5 * 60_000L
        const val HIDDEN_PAUSED_UNLOAD_MS = 30_000L
        const val SWITCHED_OFF = "the setting was turned off"
    }
}
