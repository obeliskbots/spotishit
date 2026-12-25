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

import com.music.spotui.connect.core.DealerFrame
import com.music.spotui.connect.core.RemoteCommandParser
import com.music.spotui.data.api.RetryPause
import java.util.Locale

/**
 * Sends the waiting plays of Spotify Catchup when nothing plays in Spotishit, the phone is on a
 * steady connection (Wi-Fi unless mobile data is allowed) and no other device plays on the account.
 * It borrows the mirror's page, starts each song at the first position heard, seeks through the
 * parts that were heard, pauses at the end and removes the play from the list. It yields at once
 * when Spotishit starts playing or when another Spotify app takes control. Main thread.
 */
internal class CatchupSender(private val host: CatchupHost, private val lender: () -> SongMirror) {
    enum class Phase { IDLE, CHECKING, PREPARING, STARTING, PLAYING, BETWEEN }

    var phase = Phase.IDLE
        private set

    /** One play being sent. */
    class Replay(
        val entryId: String,
        val trackId: String,
        val plan: List<CatchupRules.Segment>,
        val targetMs: Long,
        val number: Int,
        val total: Int,
    ) {
        val uri: String get() = "spotify:track:$trackId"
        var part = 0
        var heardMs = 0L
        var landed = false
        var starts = 0
        var startAt = 0L
        var lastTickAt = 0L
        var lastProgressAt = 0L
        var lastCheckAt = 0L
        var savedMs = 0L
        var seekUntil = 0L
        /** Since when the page reports that it is not the active device (elapsed time), or 0. */
        var inactiveSince = 0L
        /** Since when the page shows this song paused without Catchup asking (elapsed time), or 0. */
        var pausedSince = 0L
        /** True while Catchup asks Spotify whether another device took over. */
        var confirming = false
        /** When Spotify last refused the page the licence of a song (elapsed time), or 0. */
        var noLicenceAt = 0L
        /** Whether Spotify's servers failed the last start (see [CatchupTries.notStarted]). */
        var refused = false
    }

    /** The play being sent now, or null. */
    var replay: Replay? = null
        private set
    private var backoffUntil = 0L
    private var manualUntil = 0L
    /** Until when the listener paused Catchup (elapsed time), or 0. */
    private var pausedUntil = 0L
    private var otherPlaying = false
    private var otherCheckedAt = 0L
    private var sessionSent = 0
    var sessionNumber = 0
        private set
    var sessionTotal = 0
        private set
    private val triedThisSession = HashSet<String>()
    private val tries = CatchupTries()
    /** The rests after sessions that Spotify did not serve; they start over once a play was sent. */
    private val rests = RetryPause(CatchupTries.REST_MS, host::elapsed)
    /** The pauses while Spotify does not say whether another device plays. */
    private val answers = RetryPause(CatchupTries.ANSWER_MS, host::elapsed)

    /** A short line on what Catchup does or waits for; empty when there is nothing to say. */
    var status = ""
        private set
    private var wasOnline = true
    private var startedUp = false

    /** Whether Spotishit plays, and when it last did (elapsed time). */
    var localPlaying = false
        private set
    private var lastLocalPlayingAt = 0L

    private val page: SongMirror get() = lender()

    /** Whether a session holds the page: it opens, starts or plays a waiting play. */
    val active: Boolean get() = phase != Phase.IDLE && phase != Phase.CHECKING

    /** Whether the listener paused Catchup. */
    val paused: Boolean get() = host.elapsed() < pausedUntil

    private val evaluateRunnable = Runnable { evaluateNow() }

    /** Settles what the process before this one left. Does its work once. */
    fun startUp() {
        if (startedUp) return
        val s = host.store
        startedUp = true
        // Replays cut short by the end of the process are settled by the same rules as any stop.
        val wall = host.clock()
        val cut = s.state.pending.filter { it.replaying }
        for (entry in cut) {
            val target = CatchupRules.listenedMs(CatchupRules.plan(entry.segments, entry.durationMs))
            val outcome = CatchupRules.afterStop(target, entry.replayedMs, entry.landed, entry.attempts)
            host.log("${entry.trackId} was being sent when the app ended (${seconds(entry.replayedMs)} heard): ${outcome.name.lowercase(Locale.US)}")
            settle(entry.id, outcome, entry.replayedMs)
        }
        // Plays that waited too long would land in the history far from when they were heard.
        val old = s.state.pending.filter { wall - it.startedAt > CatchupRules.MAX_AGE_MS }
        if (old.isNotEmpty()) {
            host.log("${old.size} plays older than 60 days let go")
            s.update { st -> st.copy(pending = st.pending.filterNot { it in old }) }
        }
        wasOnline = host.online()
        host.publish()
        scheduleEvaluate(5_000L)
    }

    /** Spotishit's player ticked: it plays [trackId] (null when that song is not counted) or nothing. */
    fun onLocal(playing: Boolean, trackId: String?) {
        localPlaying = playing
        if (playing) lastLocalPlayingAt = host.elapsed()
        if (playing && phase != Phase.IDLE) yieldForLocal(trackId)
    }

    /** Spotishit stopped playing: once it has been quiet for a while, waiting plays may go out. */
    fun onLocalStopped() {
        if (phase == Phase.IDLE) scheduleEvaluate(IDLE_WAIT_MS + 1_000L)
    }

    /** The connection changed. */
    fun onConnectivity() {
        val online = host.online()
        val cameOnline = online && !wasOnline
        wasOnline = online
        if (!startedUp) return
        sameLooks = 0
        if (cameOnline) {
            answers.over()
        }
        if (phase == Phase.IDLE) scheduleEvaluate(if (cameOnline) 8_000L else 2_000L)
        host.publish()
    }

    private fun scheduleEvaluate(delayMs: Long) {
        host.removeCallbacks(evaluateRunnable)
        host.postDelayed(evaluateRunnable, delayMs)
    }

    /** Why the last look had to wait, and how many looks in a row found the same. Main thread only. */
    private var waitReason = ""
    private var sameLooks = 0

    /** Looks whether waiting plays can be sent now, and begins or plans the next look. */
    fun evaluateNow() {
        host.removeCallbacks(evaluateRunnable)
        startUp()
        if (phase != Phase.IDLE) return
        val mine = mine()
        if (mine.isEmpty()) {
            status = ""
            host.showService(false)
            host.publish()
            return
        }
        val now = host.elapsed()
        val manual = now < manualUntil
        val reason = if (now < pausedUntil && !manual) "Paused"
        else CatchupRules.blocker(conditions(manual, otherPlaying && now - otherCheckedAt < OTHER_CHECK_MS))
        if (reason != null) {
            sameLooks = if (reason == waitReason) sameLooks + 1 else 1
            waitReason = reason
            status = reason
            host.publish()
            // After a pause the check comes when the idle wait ends rather than a minute later.
            val idleLeft = if (!localPlaying && lastLocalPlayingAt > 0L) IDLE_WAIT_MS - (now - lastLocalPlayingAt) else -1L
            scheduleEvaluate(
                when {
                    reason == CatchupRules.WAITS_FOR_BEDTIME -> BEDTIME_CHECK_MS
                    idleLeft in 0L until RECHECK_MS -> idleLeft + 1_000L
                    else -> CatchupRules.waitMs(sameLooks)
                },
            )
            return
        }
        if (answers.running() && !manual) {
            status = "Waiting for Spotify to answer"
            host.publish()
            scheduleEvaluate(RECHECK_MS)
            return
        }
        if (now - otherCheckedAt >= OTHER_CHECK_MS) {
            // Whether another device plays costs a request, so it is asked once a minute at most.
            phase = Phase.CHECKING
            status = "Getting ready"
            host.publish()
            host.otherDevicePlaying { playing ->
                otherCheckedAt = host.elapsed()
                if (playing == null) answers.failed() else answers.over()
                // An unknown answer counts as another device playing, except after "Catch up now":
                // the listener chose to send from this phone.
                otherPlaying = playing == true || (playing == null && host.elapsed() >= manualUntil)
                if (phase != Phase.CHECKING) return@otherDevicePlaying
                phase = Phase.IDLE
                if (playing == null && otherPlaying) {
                    status = "Waiting for Spotify to answer"
                    host.publish()
                    scheduleEvaluate(RECHECK_MS)
                } else {
                    evaluateNow()
                }
            }
            return
        }
        startSession(mine.size)
    }

    private fun startSession(count: Int) {
        if (!page.lendPage()) {
            status = "Waiting while you listen"
            host.publish()
            scheduleEvaluate(RECHECK_MS)
            return
        }
        phase = Phase.PREPARING
        sessionSent = 0
        sessionNumber = 0
        sessionTotal = count
        triedThisSession.clear()
        tries.begin()
        status = "Opening Spotify"
        host.log("sending ${CatchupRules.plays(count)}")
        host.showService(true)
        host.removeCallbacks(pageTimeout)
        host.postDelayed(pageTimeout, PAGE_TIMEOUT_MS)
        host.publish()
        pageCheck()
    }

    private val pageTimeout = Runnable {
        if (phase == Phase.PREPARING) endSession("Spotify didn't open; trying again soon", rests.failed().coerceAtLeast(5 * 60_000L))
    }

    /** The page became ready or got its device: the first play can start. */
    fun onPageReadyChanged() {
        if (phase == Phase.PREPARING) pageCheck()
    }

    private fun pageCheck() {
        if (phase != Phase.PREPARING) return
        if (!page.lentPageReady()) return
        host.removeCallbacks(pageTimeout)
        startNext()
    }

    private fun startNext() {
        if (phase != Phase.PREPARING && phase != Phase.BETWEEN) return
        val now = host.elapsed()
        val reason = CatchupRules.blocker(conditions(now < manualUntil, false))
        if (reason != null) {
            endSession(reason, 0L)
            return
        }
        val s = host.store
        val waiting = mine().filter { it.id !in triedThisSession }
        val entry = tries.next(waiting.map { it.id })?.let { id -> waiting.first { it.id == id } }
        if (entry == null) {
            endSession(null, 0L)
            return
        }
        triedThisSession += entry.id
        val plan = CatchupRules.plan(entry.segments, entry.durationMs)
        val target = CatchupRules.listenedMs(plan)
        if (plan.isEmpty() || target < 1_000L) {
            s.update { st -> st.copy(pending = st.pending.filterNot { it.id == entry.id }) }
            phase = Phase.BETWEEN
            host.postDelayed({ startNext() }, 0L)
            return
        }
        sessionNumber++
        s.update { st ->
            st.copy(pending = st.pending.map {
                if (it.id == entry.id) {
                    it.copy(replaying = true, attempts = it.attempts + 1, replayedMs = 0L, landed = false, triedAt = host.clock())
                } else {
                    it
                }
            })
        }
        val r = Replay(entry.id, entry.trackId, plan, target, sessionNumber, sessionTotal)
        replay = r
        phase = Phase.STARTING
        status = "Sending to Spotify"
        sendStart(r)
        host.updateService(0L)
        host.publish()
    }

    private fun sendStart(r: Replay) {
        val device = page.lentDevice()
        if (device == null) {
            stopReplay("Spotify lost its player; trying again soon", 2 * 60_000L, pausePage = false)
            return
        }
        r.starts++
        r.refused = false
        r.startAt = host.elapsed()
        val position = r.plan[r.part].startMs
        page.lentRun("lowQuality")
        host.log("starting ${r.uri} at $position ms (try ${r.starts})")
        page.start(device, r.trackId, position) { result ->
            if (replay === r && !r.landed) {
                host.log("start refused: ${result.message}")
                r.refused = result.retryable
                host.removeCallbacks(landCheck)
                host.postDelayed(landCheck, 3_000L)
            }
        }
        host.removeCallbacks(landCheck)
        host.postDelayed(landCheck, LAND_MS)
    }

    private val landCheck: Runnable = Runnable { checkLanded() }

    /** Runs [LAND_MS] after a start: tries the start again, waits out an ad, or gives the play up. */
    private fun checkLanded() {
        val r = replay ?: return
        if (r.landed) return
        val state = page.lentState()
        if (state?.ad == true && host.elapsed() - r.startAt < AD_WAIT_MS) {
            host.removeCallbacks(landCheck)
            host.postDelayed(landCheck, LAND_MS)
            return
        }
        if (r.starts < START_TRIES) {
            sendStart(r)
            return
        }
        val verdict = tries.notStarted(r.entryId, r.refused)
        if (verdict.rests) {
            stopReplay("Waiting for Spotify to answer", rests.failed(), pausePage = true)
        } else {
            stopReplay("Spotify didn't play it", 0L, pausePage = true, next = true, counts = verdict.counts)
        }
    }

    /** The page's player state, while Catchup holds the page. */
    fun onPageState(state: PlayCountPage.PageState) {
        val r = replay ?: return
        val now = host.elapsed()
        if (state.ad) return
        if (!r.landed) {
            if (state.uri == r.uri && !state.paused) {
                r.landed = true
                tries.started().forEach(::countTry)
                phase = Phase.PLAYING
                r.lastTickAt = now
                r.lastProgressAt = now
                r.lastCheckAt = now
                host.removeCallbacks(landCheck)
                saveProgress(r, force = true)
                host.log("${r.uri} plays on Spotify")
                host.removeCallbacks(ticker)
                host.postDelayed(ticker, TICK_MS)
                host.publish()
            }
            return
        }
        checkPage(r, state, now)
    }

    /**
     * Looks at the page while [r] plays there: the song reached its end, it was paused from
     * another Spotify app, Spotify went on to another song, or another device took the active
     * slot. A single report can carry an active state read before the start, so a takeover and a
     * pause count only once they lasted [INACTIVE_CONFIRM_MS] and [PAUSE_CONFIRM_MS], and a
     * takeover is confirmed with Spotify. Returns false when the play was finished or stopped.
     */
    private fun checkPage(r: Replay, state: PlayCountPage.PageState?, now: Long): Boolean {
        if (state == null || state.ad) {
            r.inactiveSince = 0L
            r.pausedSince = 0L
            return true
        }
        if (state.active == false) {
            if (r.inactiveSince == 0L) r.inactiveSince = now
            if (now - r.inactiveSince >= INACTIVE_CONFIRM_MS && !r.confirming) confirmTakeover(r)
            // While the page is not the active device it shows the other device's playback, so
            // nothing else is judged from it.
            return true
        }
        r.inactiveSince = 0L
        val atEnd = r.heardMs >= r.targetMs - 3_000L
        if (state.uri == r.uri && state.paused && now >= r.seekUntil) {
            if (state.positionMs >= r.plan.last().endMs - 2_000L || atEnd) {
                // The song reached its end on the page.
                complete(r)
                return false
            }
            // Catchup itself pauses only after it let go of the play, so a lasting pause came from elsewhere.
            if (r.pausedSince == 0L) r.pausedSince = now
            if (now - r.pausedSince >= PAUSE_CONFIRM_MS) {
                stopReplay("Paused from another Spotify app", YIELD_BACKOFF_MS, pausePage = false)
                return false
            }
            return true
        }
        r.pausedSince = 0L
        val other = state.uri
        if (other != null && other != r.uri && other.startsWith("spotify:track:") && !state.paused) {
            if (r.noLicenceAt >= r.startAt && r.noLicenceAt > 0L && r.heardMs < CatchupRules.MIN_LISTEN_MS && !atEnd) {
                // A phone without licences plays none of the waiting songs. The try is held against
                // this one only when another play of the session went through.
                val songAlone = sessionSent > 0
                if (!songAlone) tries.stalled(r.entryId)
                stopReplay("Spotify didn't play it", if (songAlone) 0L else rests.failed(), pausePage = true, next = songAlone, counts = songAlone)
            } else if (atEnd || r.heardMs >= CatchupRules.SAFE_COUNTED_MS) {
                host.log("the song ended on the page and Spotify went on to $other")
                complete(r)
            } else {
                // No command from another app came first (that ends the play in onPageCommand), so
                // the page's player went on by itself; the play is settled by what was heard.
                host.log("Spotify went on to $other on the page before the song ended")
                stopReplay("Spotify went on to another song", 0L, pausePage = true, next = true, counts = true)
            }
            return false
        }
        return true
    }

    /**
     * The page has not been the active device for [INACTIVE_CONFIRM_MS]: asks Spotify whether
     * another device plays. Catchup yields to another device for [YIELD_BACKOFF_MS]; when no other
     * device plays, the page lost its place by itself and the play is tried again soon.
     */
    private fun confirmTakeover(r: Replay) {
        r.confirming = true
        host.otherDevicePlaying { other ->
            if (replay !== r) return@otherDevicePlaying
            r.confirming = false
            if (page.lentState()?.active != false) {
                r.inactiveSince = 0L
                return@otherDevicePlaying
            }
            if (other == false) {
                stopReplay("Spotify stopped playing on this phone; trying again soon", 2 * 60_000L, pausePage = true)
            } else {
                stopReplay("Paused because Spotify plays on another device", YIELD_BACKOFF_MS, pausePage = false)
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val r = replay ?: return
            if (phase != Phase.PLAYING) return
            val now = host.elapsed()
            val state = page.lentState()
            val dt = (now - r.lastTickAt).coerceIn(0L, 1_500L)
            r.lastTickAt = now
            val hearing = state != null && state.uri == r.uri && !state.paused && !state.ad && !state.buffering
            if (hearing) {
                r.heardMs += dt
                r.lastProgressAt = now
            } else if (state?.ad == true) {
                // An advertisement item plays first; that is not a stall.
                r.lastProgressAt = now
            }
            saveProgress(r, force = false)
            if (!checkPage(r, state, now)) return
            if (now - r.lastCheckAt >= 4_000L) {
                r.lastCheckAt = now
                val reason = CatchupRules.blocker(conditions(now < manualUntil, false))
                if (reason != null) {
                    stopReplay(reason, 0L, pausePage = true)
                    return
                }
            }
            if (now - r.lastProgressAt > STALL_MS) {
                tries.stalled(r.entryId)
                stopReplay("Spotify stopped playing; trying again soon", 5 * 60_000L, pausePage = true)
                return
            }
            if (r.heardMs >= r.targetMs + 2_000L) {
                complete(r)
                return
            }
            if (hearing && state != null && now >= r.seekUntil) {
                val position = state.positionAt(host.clock())
                if (position >= CatchupRules.stopAt(r.plan[r.part].endMs, state.durationMs)) {
                    if (r.part + 1 < r.plan.size) {
                        r.part++
                        r.seekUntil = now + 3_000L
                        page.lentRun("seek", mapOf("positionMs" to r.plan[r.part].startMs))
                    } else {
                        complete(r)
                        return
                    }
                }
            }
            host.publish(1_000L)
            // The notification's progress moves every few seconds; Android limits faster updates.
            host.updateService(5_000L)
            host.postDelayed(this, TICK_MS)
        }
    }

    /**
     * Saves how much of [r] Spotify heard. Around the point where Spotify records a play the
     * progress is saved every second, so that a sudden end of the process never leaves a saved
     * value far below the real one.
     */
    private fun saveProgress(r: Replay, force: Boolean) {
        val near = r.heardMs in (CatchupRules.SAFE_COUNTED_MS - 8_000L)..(CatchupRules.SPOTIFY_COUNT_MS + 5_000L)
        val step = if (near) 1_000L else 5_000L
        if (!force && r.heardMs - r.savedMs < step) return
        r.savedMs = r.heardMs
        host.store.update { st ->
            st.copy(pending = st.pending.map {
                if (it.id == r.entryId) it.copy(replayedMs = r.heardMs, landed = r.landed || it.landed) else it
            })
        }
    }

    private fun complete(r: Replay) {
        host.removeCallbacks(ticker)
        host.removeCallbacks(landCheck)
        page.lentRun("pause")
        rests.over()
        host.log("${r.uri} sent: ${seconds(r.heardMs)} of ${seconds(r.targetMs)}")
        settle(r.entryId, CatchupRules.Outcome.SENT, r.heardMs, complete = true)
        sessionSent++
        replay = null
        phase = Phase.BETWEEN
        status = "Sending to Spotify"
        host.publish()
        host.postDelayed({ if (phase == Phase.BETWEEN) startNext() }, GAP_MS)
    }

    /**
     * Stops the play being sent for [reason]. Its fate follows [CatchupRules.afterStop]. With
     * [next] the session goes on with the next play; otherwise it ends and Catchup rests [backoffMs].
     * Only a try that [counts], one that failed because of the play itself, brings it closer to
     * being given up.
     */
    private fun stopReplay(reason: String, backoffMs: Long, pausePage: Boolean, next: Boolean = false, counts: Boolean = false) {
        host.removeCallbacks(ticker)
        host.removeCallbacks(landCheck)
        val r = replay
        if (r != null) {
            if (pausePage) page.lentRun("pause")
            val entry = host.store.state.pending.firstOrNull { it.id == r.entryId }
            if (entry != null) {
                if (!counts) editEntry(r.entryId) { it.copy(attempts = (it.attempts - 1).coerceAtLeast(0)) }
                val outcome = CatchupRules.afterStop(r.targetMs, r.heardMs, r.landed, if (counts) entry.attempts else 0)
                host.log("${r.uri} stopped ($reason) after ${seconds(r.heardMs)}: ${outcome.name.lowercase(Locale.US)}")
                settle(r.entryId, outcome, r.heardMs)
                if (outcome == CatchupRules.Outcome.SENT) sessionSent++
            }
        }
        replay = null
        if (next && phase != Phase.IDLE) {
            phase = Phase.BETWEEN
            host.postDelayed({ if (phase == Phase.BETWEEN) startNext() }, GAP_MS)
            host.publish()
        } else {
            endSession(reason, backoffMs)
        }
    }

    /** The earlier try of the waiting play [id] counts after all, now that Spotify plays another one. */
    private fun countTry(id: String) {
        editEntry(id) { it.copy(attempts = it.attempts + 1) }
        val entry = host.store.state.pending.firstOrNull { it.id == id } ?: return
        settle(id, CatchupRules.afterStop(entry.listenedMs, 0L, landed = false, attempts = entry.attempts), 0L)
    }

    private fun editEntry(id: String, change: (CatchupStore.Entry) -> CatchupStore.Entry) {
        host.store.update { st -> st.copy(pending = st.pending.map { if (it.id == id) change(it) else it }) }
    }

    /** Applies [outcome] to the waiting play [id]: removed as sent or given up, or ready to try again. */
    private fun settle(id: String, outcome: CatchupRules.Outcome, heardMs: Long, complete: Boolean = false) {
        host.store.update { st ->
            val entry = st.pending.firstOrNull { it.id == id } ?: return@update st
            when (outcome) {
                CatchupRules.Outcome.RETRY -> st.copy(pending = st.pending.map {
                    if (it.id == id) it.copy(replaying = false, replayedMs = 0L, landed = false) else it
                })
                CatchupRules.Outcome.SENT, CatchupRules.Outcome.GIVE_UP -> {
                    val sent = outcome == CatchupRules.Outcome.SENT
                    val done = CatchupStore.Done(
                        id = entry.id,
                        trackId = entry.trackId,
                        title = entry.title,
                        artist = entry.artist,
                        cover = entry.cover,
                        listenedMs = entry.listenedMs,
                        sentMs = if (sent) heardMs else 0L,
                        doneAt = host.clock(),
                        outcome = if (!sent) SpotifyCatchup.UNAVAILABLE else if (complete) SpotifyCatchup.SENT else SpotifyCatchup.PARTIAL,
                    )
                    st.copy(
                        pending = st.pending.filterNot { it.id == id },
                        recent = CatchupStore.withRecent(st.recent, done),
                        sentCount = st.sentCount + if (sent) 1 else 0,
                        sentMs = st.sentMs + if (sent) heardMs else 0L,
                    )
                }
            }
        }
    }

    private fun endSession(reason: String?, backoffMs: Long) {
        host.removeCallbacks(pageTimeout)
        host.removeCallbacks(ticker)
        host.removeCallbacks(landCheck)
        replay = null
        val wasRunning = phase != Phase.IDLE && phase != Phase.CHECKING
        phase = Phase.IDLE
        if (backoffMs > 0L) backoffUntil = host.elapsed() + backoffMs
        if (wasRunning) page.returnPage()
        host.showService(false)
        if (sessionSent > 0) host.log("session ended: ${CatchupRules.plays(sessionSent)} sent")
        sessionSent = 0
        triedThisSession.clear()
        status = reason.orEmpty()
        host.publish()
        scheduleEvaluate(if (backoffMs > 0L) backoffMs.coerceAtMost(RECHECK_MS * 30) else RECHECK_MS)
    }

    /**
     * Spotishit plays [trackId] (null when that song is not counted): the page goes back to the
     * mirror at once. The page stops, unless it plays that same song and the mirror goes on with it.
     */
    private fun yieldForLocal(trackId: String?) {
        host.log("Spotishit plays: catch-up waits")
        stopReplay("Waiting while you listen", 0L, pausePage = trackId == null || replay?.trackId != trackId)
    }

    /** A message from Spotify to the page while Catchup holds it. */
    fun onPageCommand(dealerText: String) {
        if (TrackPlaybackCommand.parse(dealerText) != null) return
        val r = replay
        if (r != null && host.elapsed() - r.startAt < OWN_START_MS) return
        if (phase == Phase.IDLE) return
        // Commands sent by this phone's own devices (Spotishit's Connect device, its observer and
        // the page) are not another app taking control.
        val sender = runCatching {
            (RemoteCommandParser.parseDealerFrame(dealerText) as? DealerFrame.Request)?.envelope?.sentByDeviceId
        }.getOrNull()
        if (sender != null && host.isOwnDevice(sender)) return
        host.log("another Spotify app sent a command to the page: catch-up rests")
        stopReplay("Paused because Spotify was used on another device", YIELD_BACKOFF_MS, pausePage = true)
    }

    /** Spotify refused the page the licence of a song. What follows is decided once the page leaves the song. */
    fun onPageRefused() {
        replay?.noLicenceAt = host.elapsed()
    }

    /** The page closed (renderer gone or signed out) while Catchup held it. */
    fun onPageGone() {
        if (phase == Phase.IDLE) return
        stopReplay("Spotify closed; trying again soon", 2 * 60_000L, pausePage = false)
    }

    // ---- what the listener asks -------------------------------------------------------------

    /** See [SpotifyCatchup.catchUpNow]. */
    fun catchUpNow() {
        manualUntil = host.elapsed() + MANUAL_MS
        backoffUntil = 0L
        pausedUntil = 0L
        otherCheckedAt = 0L
        host.log("Catch up now")
        evaluateNow()
        host.publish()
    }

    /** See [SpotifyCatchup.pause]. */
    fun pause() {
        pausedUntil = host.elapsed() + USER_PAUSE_MS
        manualUntil = 0L
        if (phase != Phase.IDLE) stopReplay("Paused", 0L, pausePage = true)
        status = "Paused"
        host.publish()
    }

    /** See [SpotifyCatchup.refresh]. */
    fun refresh() {
        if (phase == Phase.IDLE) otherCheckedAt = 0L
        sameLooks = 0
        evaluateNow()
        host.publish()
    }

    /** Catchup was turned off: the play being sent stops. */
    fun switchOff() {
        if (phase != Phase.IDLE) stopReplay("Spotify Catchup is off", 0L, pausePage = true)
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** The waiting plays of the account signed in now, oldest first. */
    private fun mine(): List<CatchupStore.Entry> {
        val owner = host.owner()
        return host.store.state.pending.filter { it.owner == owner && owner.isNotEmpty() }.sortedBy { it.startedAt }
    }

    private fun conditions(manual: Boolean, otherDevice: Boolean): CatchupRules.Conditions {
        val now = host.elapsed()
        return host.conditions(
            manual = manual,
            otherDevicePlaying = otherDevice,
            listening = localPlaying || (lastLocalPlayingAt > 0L && now - lastLocalPlayingAt < IDLE_WAIT_MS) ||
                page.holdsPlayingSong(),
            backedOff = now < backoffUntil,
            oldestAt = mine().firstOrNull()?.startedAt ?: 0L,
        )
    }

    private companion object {
        /** After Spotishit stops playing, Catchup waits this long before it uses the page. */
        const val IDLE_WAIT_MS = 45_000L

        /** Conditions are looked at again this often while plays wait. */
        const val RECHECK_MS = 60_000L

        /** While plays wait for the night, whose job begins it, conditions are looked at this often. */
        const val BEDTIME_CHECK_MS = 15 * 60_000L

        /** Whether another device plays is asked at most this often. */
        const val OTHER_CHECK_MS = 60_000L

        /** The page must be ready this soon after Catchup asked for it. */
        const val PAGE_TIMEOUT_MS = 40_000L

        /** A start shows on the page within this time, or it is sent again. */
        const val LAND_MS = 12_000L

        /** How many starts one try of a play gets. */
        const val START_TRIES = 2

        /** A start waits at most this long for an advertisement item to end. */
        const val AD_WAIT_MS = 120_000L

        /** The replay is checked this often. */
        const val TICK_MS = 500L

        /**
         * The page must report that it is not the active device for this long before Catchup takes it
         * as another device taking over. The page reads its active state every 2 seconds, so a report
         * right after a start can still carry the reading from before it.
         */
        const val INACTIVE_CONFIRM_MS = 5_000L

        /** A pause on the page that Catchup did not ask for must last this long before Catchup yields. */
        const val PAUSE_CONFIRM_MS = 3_000L

        /** A replay that makes no progress for this long is stopped. */
        const val STALL_MS = 25_000L

        /** Pause between two plays. */
        const val GAP_MS = 1_500L

        /** A command from another app this soon after Catchup's own start is the start itself. */
        const val OWN_START_MS = 8_000L

        /** Catchup rests this long after another Spotify app took control. */
        const val YIELD_BACKOFF_MS = 30 * 60_000L

        /** Catchup rests this long after the listener paused it, unless they start it again. */
        const val USER_PAUSE_MS = 3 * 60 * 60_000L

        /** "Catch up now" lifts the Wi-Fi and battery saver checks for this long. */
        const val MANUAL_MS = 4 * 60 * 60_000L

        /** The back-online notice is shown at most this often. */
        const val ONLINE_NOTICE_MS = 20 * 60_000L
    }
}
