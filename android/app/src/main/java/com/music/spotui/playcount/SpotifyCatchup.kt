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
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.connect.core.DealerFrame
import com.music.spotui.connect.core.RemoteCommandParser
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SongPlayer
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Spotify Catchup: plays that "Count plays on Spotify" ([PlayCountMirror]) could not pass on,
 * because the phone was offline, the connection was too weak for the hidden page, Data Saver held
 * background data or the song played at a speed the page does not follow (outside 0.5x to 2x), are
 * kept and played on the same hidden page later, for exactly as long as they were heard, once the
 * phone is back online.
 *
 * Two parts work together:
 *
 * - The recorder follows every listen in Spotishit (the mirror reports each player tick). It keeps
 *   the parts of the track that were heard and how long the hidden page played the same song. When
 *   the listen ends, [CatchupRules.decide] keeps it only if Spotify did not receive it. The listen
 *   in progress is saved every few seconds, so a listen survives the end of the process and is
 *   continued, not counted twice, when the same song resumes.
 * - The runner sends waiting plays when nothing plays in Spotishit, the phone is on a steady
 *   connection (Wi-Fi unless mobile data is allowed) and no other device plays on the account. It
 *   borrows the mirror's page, starts each song at the first position heard, seeks through the
 *   parts that were heard, pauses at the end and removes the play from the list. It yields at once
 *   when Spotishit starts playing or when another Spotify app takes control.
 *
 * Duplicate plays are avoided by construction: a listen is queued at most once (its key is kept),
 * a play leaves the list as soon as it was sent, a replay that stopped after Spotify may have
 * recorded it counts as sent ([CatchupRules.afterStop]), and plays are only sent to the account
 * that heard them. Everything runs on the main thread except network calls and file writes.
 */
object SpotifyCatchup {
    private const val TAG = "SpotishitCatchup"
    private const val PREFS = "spotishit_catchup"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_MOBILE_DATA = "mobile_data"
    private const val MAX_LOG = 80

    /** The listen in progress is saved at least this often while it plays. */
    private const val DRAFT_SAVE_MS = 8_000L

    /** A listen saved before the process ended waits this long for its song to resume. */
    private const val RECOVER_WAIT_MS = 90_000L

    /** After Spotishit stops playing, Catchup waits this long before it uses the page. */
    private const val IDLE_WAIT_MS = 45_000L

    /** Conditions are looked at again this often while plays wait. */
    private const val RECHECK_MS = 60_000L

    /** Whether another device plays is asked at most this often. */
    private const val OTHER_CHECK_MS = 60_000L

    /** The page must be ready this soon after Catchup asked for it. */
    private const val PAGE_TIMEOUT_MS = 40_000L

    /** A start shows on the page within this time, or it is sent again. */
    private const val LAND_MS = 12_000L

    /** How many starts one try of a play gets. */
    private const val START_TRIES = 2

    /** A start waits at most this long for an advertisement item to end. */
    private const val AD_WAIT_MS = 120_000L

    /** The replay is checked this often. */
    private const val TICK_MS = 500L

    /**
     * Most page time credited for one Connect sample when the page did not already play at the
     * previous sample. While the page holds playback, Connect samples Spotishit's player every
     * second, so the page started at most that long before; when it played at both samples, the
     * song's progress between them is credited, however far apart they were.
     */
    private const val PAGE_SAMPLE_CAP_MS = 6_000L

    /**
     * The page must report that it is not the active device for this long before Catchup takes it
     * as another device taking over. The page reads its active state every 2 seconds, so a report
     * right after a start can still carry the reading from before it.
     */
    private const val INACTIVE_CONFIRM_MS = 5_000L

    /** A pause on the page that Catchup did not ask for must last this long before Catchup yields. */
    private const val PAUSE_CONFIRM_MS = 3_000L

    /** A replay that makes no progress for this long is stopped. */
    private const val STALL_MS = 25_000L

    /** Pause between two plays. */
    private const val GAP_MS = 1_500L

    /** A command from another app this soon after Catchup's own start is the start itself. */
    private const val OWN_START_MS = 8_000L

    /** Catchup rests this long after another Spotify app took control. */
    private const val YIELD_BACKOFF_MS = 30 * 60_000L

    /** Catchup rests this long after the listener paused it, unless they start it again. */
    private const val USER_PAUSE_MS = 3 * 60 * 60_000L

    /** "Catch up now" lifts the Wi-Fi and battery saver checks for this long. */
    private const val MANUAL_MS = 4 * 60 * 60_000L

    /** The back-online notice is shown at most this often. */
    private const val ONLINE_NOTICE_MS = 20 * 60_000L

    /** Outcomes of finished plays, as stored in [CatchupStore.Done.outcome]. */
    const val SENT = "sent"
    const val PARTIAL = "partial"
    const val UNAVAILABLE = "unavailable"

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SpotishitCatchup").apply { isDaemon = true }
    }
    private val logRing = ArrayDeque<String>()

    private var app: Context? = null
    private var storeOrNull: CatchupStore? = null

    // ---- what the screens read ------------------------------------------------------------

    /** The play being sent now. */
    data class Running(
        val entryId: String,
        val title: String,
        val artist: String,
        val cover: String,
        val heardMs: Long,
        val targetMs: Long,
        val number: Int,
        val total: Int,
        /** Whether the page plays it already (false while it starts). */
        val playing: Boolean,
    )

    /** Everything the Catchup page, the sidebar and Settings show. */
    data class Snapshot(
        /** This account's waiting plays, oldest first. */
        val pending: List<CatchupStore.Entry> = emptyList(),
        /** Waiting plays that another sign-in heard. */
        val otherAccount: Int = 0,
        /** Finished plays, newest first. */
        val recent: List<CatchupStore.Done> = emptyList(),
        val running: Running? = null,
        /** A short line on what Catchup does or waits for; empty when there is nothing to say. */
        val status: String = "",
        val sentCount: Int = 0,
        val sentMs: Long = 0L,
        val enabled: Boolean = true,
        val mobileData: Boolean = false,
        /** True while the song playing now is being kept for later. */
        val savingNow: Boolean = false,
        /** True while the listener paused Catchup. */
        val paused: Boolean = false,
        /**
         * True while a catch-up session holds Spotify's page: it opens, starts or plays a waiting
         * play. The mini player's place shows Catchup's bar then.
         */
        val active: Boolean = false,
        /** The play number and the session's total while [active], also before [running] exists. */
        val sessionNumber: Int = 0,
        val sessionTotal: Int = 0,
    ) {
        val pendingMs: Long get() = pending.sumOf { it.listenedMs }
    }

    private val _state = MutableStateFlow(Snapshot())

    /** The current [Snapshot]; updated on the main thread. */
    @JvmStatic
    val state: StateFlow<Snapshot> get() = _state.asStateFlow()

    // ---- set-up and settings --------------------------------------------------------------

    /** Called once from [PlayCountMirror.init] in the main process. */
    @JvmStatic
    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        // Reading the saved state waits until the app has started; nothing needs it before.
        main.postDelayed({ startUp() }, 4_000L)
        com.music.spotui.update.NetworkNotice.addConnectivityListener { main.post { onConnectivity() } }
    }

    private val store: CatchupStore?
        get() {
            storeOrNull?.let { return it }
            val context = app ?: return null
            return CatchupStore(context).also { storeOrNull = it }
        }

    @JvmStatic
    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    /** Turns Catchup on or off. Off stops a replay and stops keeping new listens; waiting plays stay. */
    @JvmStatic
    fun setEnabled(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
        main.post {
            if (!value) {
                listen = null
                store?.saveDraft(null)
                if (phase != Phase.IDLE) stopReplay("Spotify Catchup is off", 0L, pausePage = true)
            }
            evaluateNow()
            publish()
        }
    }

    @JvmStatic
    fun mobileData(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MOBILE_DATA, false)

    /** Whether Catchup may send plays over mobile data, not only Wi-Fi. */
    @JvmStatic
    fun setMobileData(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MOBILE_DATA, value).apply()
        main.post { evaluateNow(); publish() }
    }

    /** One line for Settings rows and the sidebar. */
    @JvmStatic
    fun summary(): String {
        val s = _state.value
        return when {
            !s.enabled -> "Off"
            s.running != null -> "Sending ${s.running.number} of ${s.running.total}"
            s.pending.isNotEmpty() -> plays(s.pending.size) + " waiting"
            s.sentCount > 0 -> "All caught up"
            else -> "On"
        }
    }

    @JvmStatic
    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    // ---- actions from the screens ---------------------------------------------------------

    /** Starts sending now, also on mobile data and in battery saver. Conditions that protect playback still apply. */
    @JvmStatic
    fun catchUpNow() {
        main.post {
            manualUntil = SystemClock.elapsedRealtime() + MANUAL_MS
            backoffUntil = 0L
            pausedUntil = 0L
            otherCheckedAt = 0L
            log("Catch up now")
            evaluateNow()
            publish()
        }
    }

    /** Pauses Catchup until [catchUpNow] or for a few hours. */
    @JvmStatic
    fun pause() {
        main.post {
            pausedUntil = SystemClock.elapsedRealtime() + USER_PAUSE_MS
            manualUntil = 0L
            if (phase != Phase.IDLE) stopReplay("Paused", 0L, pausePage = true)
            status = "Paused"
            publish()
        }
    }

    /** Removes the waiting play [id]; it will not be sent. A play that is being sent stays. */
    @JvmStatic
    fun remove(id: String) {
        main.post {
            if (replay?.entryId == id) return@post
            store?.update { it.copy(pending = it.pending.filterNot { entry -> entry.id == id }) }
            publish()
        }
    }

    /** Removes every waiting play of this account except one being sent. */
    @JvmStatic
    fun removeAll() {
        main.post {
            val context = app ?: return@post
            val owner = owner(context)
            val keep = replay?.entryId
            store?.update { st -> st.copy(pending = st.pending.filter { it.owner != owner || it.id == keep }) }
            publish()
        }
    }

    /**
     * Gives the waiting plays of an earlier sign-in to the account signed in now, for a listener who
     * signed in again to the same account. They are then sent like the others.
     */
    @JvmStatic
    fun adoptOtherSignIn() {
        main.post {
            val context = app ?: return@post
            val owner = owner(context)
            if (owner.isEmpty()) return@post
            store?.update { st -> st.copy(pending = st.pending.map { if (it.owner == owner) it else it.copy(owner = owner) }) }
            log("plays of an earlier sign-in given to this account")
            evaluateNow()
            publish()
        }
    }

    /** Asks Catchup to look at its conditions now, for example when its page opens. */
    @JvmStatic
    fun refresh() {
        main.post {
            otherCheckedAt = 0L.takeIf { phase == Phase.IDLE } ?: otherCheckedAt
            evaluateNow()
            publish()
        }
    }

    // ---- the recorder -----------------------------------------------------------------------

    /** The listen being followed now. */
    private class Listen(
        var entry: CatchupStore.Entry,
        var lastPositionMs: Long,
        var lastTickAt: Long,
        /** Time the hidden page played this song during this listen. */
        var pageMs: Long,
        /** Time of this listen while the hidden page was still loading or starting the song. */
        var startingMs: Long,
        /** Whether the page played this song at the previous tick. */
        var pageWasCounting: Boolean,
        /** Counting was off by choice at some point of this listen. */
        var excluded: Boolean,
        /** Wall time of the last saved draft, or 0. */
        var savedAt: Long,
    )

    private var listen: Listen? = null
    private var recovered: CatchupStore.Draft? = null
    private var localPlaying = false
    private var lastLocalPlayingAt = 0L
    private var startedUp = false

    private val finishRecovered = Runnable {
        val draft = recovered ?: return@Runnable
        recovered = null
        finishDraft(draft)
    }

    /**
     * A tick of Spotishit's player, reported by [PlayCountMirror.onLocal] before it acts on it.
     * [trackId] is the Spotify track playing (null for other content), [skipReason] why the mirror
     * does not count it (null when it does), [restarted] whether the same track began again,
     * [pageCounting] whether the hidden page plays this very track right now, and [pageStarting]
     * whether the page is still loading or starting it within its allowed time.
     */
    internal fun onLocal(
        snapshot: ConnectSnapshot,
        trackId: String?,
        skipReason: String?,
        restarted: Boolean,
        pageCounting: Boolean,
        pageStarting: Boolean = false,
    ) {
        val context = app ?: return
        val now = SystemClock.elapsedRealtime()
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        val active = playing || snapshot.state == ConnectPlaybackState.PAUSED
        val wasPlaying = localPlaying
        localPlaying = playing
        if (playing) lastLocalPlayingAt = now
        if (playing && phase != Phase.IDLE) yieldForLocal()
        if (!enabled(context)) {
            if (listen != null) {
                listen = null
                store?.saveDraft(null)
            }
            return
        }
        if (!startedUp) startUp()

        val current = listen
        if (current != null && (!active || trackId == null || current.entry.trackId != trackId || restarted)) {
            listen = null
            finish(current)
        }
        // Once Spotishit has been quiet for a while, waiting plays may go out.
        if (wasPlaying && !playing && phase == Phase.IDLE) scheduleEvaluate(IDLE_WAIT_MS + 1_000L)
        if (!active || trackId == null) {
            publish()
            return
        }

        var l = listen
        if (l == null) {
            // A paused song (for example the one restored at start-up) begins no listen.
            if (!playing) return
            l = begin(context, trackId, snapshot, now)
            listen = l
        } else {
            val elapsed = (now - l.lastTickAt).coerceAtLeast(0L)
            if (playing) {
                val before = CatchupRules.listenedMs(l.entry.segments)
                l.entry = l.entry.copy(
                    segments = CatchupRules.advance(
                        l.entry.segments, l.lastPositionMs, snapshot.positionMs, elapsed, PlayCountMirror.localSpeed(),
                    ),
                )
                // The page time follows the time heard in this step. When the page already played at
                // the previous tick, all of the step is credited, even when ticks were far apart (the
                // phone may sample less often with the screen off); otherwise the page started
                // within the step and at most PAGE_SAMPLE_CAP_MS of it is credited. The page plays
                // at the listener's speed, so its share is measured in song time as the listen is.
                val heard = (CatchupRules.listenedMs(l.entry.segments) - before).coerceAtLeast(0L)
                val songElapsed = (elapsed * PlayCountMirror.localSpeed().coerceIn(0.25f, 4f)).toLong()
                val step = minOf(songElapsed, heard + CatchupRules.SEEK_SLACK_MS)
                if (pageCounting) {
                    l.pageMs += if (l.pageWasCounting) step else step.coerceAtMost(PAGE_SAMPLE_CAP_MS)
                } else if (pageStarting && skipReason == null) {
                    l.startingMs += step.coerceAtMost(PAGE_SAMPLE_CAP_MS)
                }
            }
            l.lastPositionMs = snapshot.positionMs
            l.lastTickAt = now
        }
        l.pageWasCounting = playing && pageCounting

        when {
            skipReason == null -> if (playing && !pageCounting && !pageStarting && l.entry.reason.isEmpty() && l.lastTickAt > 0L) {
                l.entry = l.entry.copy(reason = REASON_WEAK)
            }
            PlayCountRules.catchable(skipReason) -> {
                val label = reasonLabel(skipReason)
                if (l.entry.reason != label) l.entry = l.entry.copy(reason = label)
            }
            else -> l.excluded = true
        }
        if (l.entry.durationMs <= 0L && snapshot.durationMs > 0L) l.entry = l.entry.copy(durationMs = snapshot.durationMs)
        if (CatchupRules.listenedMs(l.entry.segments) < 6_000L) refreshDetails(l)

        // The listen is saved while Spotify may still miss it; one the page counted needs no copy.
        val s = store ?: return
        val wall = System.currentTimeMillis()
        if (l.excluded || l.pageMs >= CatchupRules.SAFE_COUNTED_MS) {
            if (s.draft?.entry?.id == l.entry.id) s.saveDraft(null)
        } else if (wall - l.savedAt >= DRAFT_SAVE_MS || (wasPlaying && !playing)) {
            l.savedAt = wall
            s.saveDraft(CatchupStore.Draft(l.entry, l.lastPositionMs, l.pageMs, l.excluded, wall, l.startingMs))
        }
        if (wasPlaying != playing || now - lastPublishAt >= 2_000L) publish()
    }

    /**
     * A tick of Spotishit's player while "Count plays on Spotify" is off. Every listen would then
     * be excluded (the reason "setting off" is not one Catchup sends later), so no listen is kept
     * and no song details are looked up. Only what a catch-up needs from the player is followed:
     * a running catch-up waits while Spotishit plays, and waiting plays may go out once Spotishit
     * has been quiet. A listen still open from before the setting changed ends as excluded.
     */
    internal fun onLocalUncounted(playing: Boolean) {
        val context = app ?: return
        val now = SystemClock.elapsedRealtime()
        val wasPlaying = localPlaying
        localPlaying = playing
        if (playing) lastLocalPlayingAt = now
        if (playing && phase != Phase.IDLE) yieldForLocal()
        if (!enabled(context)) {
            if (listen != null) {
                listen = null
                store?.saveDraft(null)
            }
            return
        }
        if (!startedUp) startUp()
        val current = listen
        if (current != null) {
            listen = null
            current.excluded = true
            finish(current)
        }
        if (wasPlaying && !playing && phase == Phase.IDLE) scheduleEvaluate(IDLE_WAIT_MS + 1_000L)
        if (wasPlaying != playing || now - lastPublishAt >= 2_000L) publish()
    }

    private fun begin(context: Context, trackId: String, snapshot: ConnectSnapshot, now: Long): Listen {
        val owner = owner(context)
        val wall = System.currentTimeMillis()
        val position = snapshot.positionMs
        val draft = recovered
        if (draft != null) {
            recovered = null
            main.removeCallbacks(finishRecovered)
            if (draft.entry.owner == owner &&
                CatchupRules.continues(draft.entry.trackId, draft.lastPositionMs, draft.savedAt, trackId, position, wall)
            ) {
                log("${draft.entry.trackId} resumed after the app restarted: the same listen continues")
                return Listen(
                    entry = draft.entry.copy(segments = draft.entry.segments + CatchupRules.Segment(position, position)),
                    lastPositionMs = position,
                    lastTickAt = now,
                    pageMs = draft.pageMs,
                    startingMs = draft.startingMs,
                    pageWasCounting = false,
                    excluded = draft.excluded,
                    savedAt = 0L,
                )
            }
            finishDraft(draft)
        }
        val entry = CatchupStore.Entry(
            id = UUID.randomUUID().toString(),
            key = CatchupRules.key(owner, trackId, wall),
            owner = owner,
            trackId = trackId,
            title = "",
            artist = "",
            cover = "",
            startedAt = wall,
            durationMs = snapshot.durationMs,
            segments = listOf(CatchupRules.Segment(position, position)),
            reason = "",
        )
        return Listen(
            entry, position, now, pageMs = 0L, startingMs = 0L, pageWasCounting = false,
            excluded = owner.isEmpty(), savedAt = 0L,
        ).also { refreshDetails(it) }
    }

    /** Takes the song's title, artist and cover from the player when it shows this track. */
    private fun refreshDetails(l: Listen) {
        val state = SongPlayer.currentState() ?: return
        val song = state.queue.value.getOrNull(state.songIndex.value)
        val matches = song != null && (song.spotifyTrackId == l.entry.trackId || song.url.contains(l.entry.trackId))
        if (!matches) return
        val title = state.title.value
        val artist = state.singer.value
        val cover = state.coverUri.value
        if (title != l.entry.title || artist != l.entry.artist || cover != l.entry.cover) {
            l.entry = l.entry.copy(title = title, artist = artist, cover = cover)
        }
    }

    private fun finish(l: Listen) {
        val s = store ?: return
        finishEntry(l.entry, l.pageMs, l.excluded, l.startingMs)
        if (s.draft?.entry?.id == l.entry.id) s.saveDraft(null)
    }

    private fun finishDraft(draft: CatchupStore.Draft) {
        val s = store ?: return
        finishEntry(draft.entry, draft.pageMs, draft.excluded, draft.startingMs)
        if (s.draft?.entry?.id == draft.entry.id) s.saveDraft(null)
    }

    /** Applies [CatchupRules.decide] to a finished listen and queues it when Spotify missed it. */
    private fun finishEntry(raw: CatchupStore.Entry, pageMs: Long, excluded: Boolean, startingMs: Long) {
        val s = store ?: return
        val entry = raw.copy(segments = CatchupRules.cleaned(raw.segments))
        val decision = CatchupRules.decide(entry.listenedMs, pageMs, excluded || entry.owner.isEmpty(), startingMs)
        if (entry.listenedMs >= CatchupRules.MIN_LISTEN_MS || decision == CatchupRules.Decision.QUEUE) {
            val why = if (decision == CatchupRules.Decision.QUEUE) " (${entry.reason.ifEmpty { REASON_WEAK }})" else ""
            log(
                "${entry.trackId}: heard ${seconds(entry.listenedMs)}, on Spotify ${seconds(pageMs)}, " +
                    "starting ${seconds(startingMs)}: ${decision.name.lowercase(Locale.US)}$why",
            )
        }
        if (decision != CatchupRules.Decision.QUEUE) return
        var queued = false
        s.update { st ->
            if (entry.key in st.keys || st.pending.any { it.id == entry.id }) {
                st
            } else {
                queued = true
                st.copy(
                    pending = (st.pending + entry.copy(reason = entry.reason.ifEmpty { REASON_WEAK }))
                        .takeLast(CatchupRules.MAX_PENDING),
                    keys = CatchupStore.withKey(st.keys, entry.key),
                )
            }
        }
        if (!queued) return
        val st = s.state
        if (!st.introduced) {
            s.update { it.copy(introduced = true) }
            AppNotice.show(
                "✨ Spotify Catchup saved a play Spotify missed. It's sent when you're back online.",
                AppNoticeKind.INFO,
                7_000L,
                "How",
                Runnable { open() },
            )
        }
        publish()
    }

    // ---- the runner -------------------------------------------------------------------------

    private enum class Phase { IDLE, CHECKING, PREPARING, STARTING, PLAYING, BETWEEN }

    private var phase = Phase.IDLE

    /** One play being sent. */
    private class Replay(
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
    }

    private var replay: Replay? = null
    private var backoffUntil = 0L
    private var manualUntil = 0L
    /** Until when the listener paused Catchup (elapsed time), or 0. */
    private var pausedUntil = 0L
    private var otherPlaying = false
    private var otherCheckedAt = 0L
    private var sessionSent = 0
    private var sessionNumber = 0
    private var sessionTotal = 0
    private val triedThisSession = HashSet<String>()
    private var status = ""
    private var wasOnline = true
    private var lastOnlineNoticeAt = 0L

    private val evaluateRunnable = Runnable { evaluateNow() }

    private fun startUp() {
        if (startedUp) return
        val s = store ?: return
        startedUp = true
        // Replays cut short by the end of the process are settled by the same rules as any stop.
        val wall = System.currentTimeMillis()
        val cut = s.state.pending.filter { it.replaying }
        for (entry in cut) {
            val target = CatchupRules.listenedMs(CatchupRules.plan(entry.segments, entry.durationMs))
            val outcome = CatchupRules.afterStop(target, entry.replayedMs, entry.landed, entry.attempts)
            log("${entry.trackId} was being sent when the app ended (${seconds(entry.replayedMs)} heard): ${outcome.name.lowercase(Locale.US)}")
            settle(entry.id, outcome, entry.replayedMs)
        }
        // Plays that waited too long would land in the history far from when they were heard.
        val old = s.state.pending.filter { wall - it.startedAt > CatchupRules.MAX_AGE_MS }
        if (old.isNotEmpty()) {
            log("${old.size} plays older than 60 days let go")
            s.update { st -> st.copy(pending = st.pending.filterNot { it in old }) }
        }
        val draft = s.draft
        if (draft != null && listen == null) {
            recovered = draft
            main.postDelayed(finishRecovered, RECOVER_WAIT_MS)
        }
        wasOnline = online(app ?: return)
        publish()
        scheduleEvaluate(5_000L)
    }

    private fun onConnectivity() {
        val context = app ?: return
        val online = online(context)
        val cameOnline = online && !wasOnline
        wasOnline = online
        if (!startedUp) return
        if (cameOnline) {
            val waiting = mine(owner(context)).size
            val now = SystemClock.elapsedRealtime()
            if (waiting > 0 && enabled(context) && now - lastOnlineNoticeAt > ONLINE_NOTICE_MS) {
                lastOnlineNoticeAt = now
                AppNotice.show(
                    "✨ Back online: Spotify Catchup has ${plays(waiting)} to send",
                    AppNoticeKind.SUCCESS,
                    6_000L,
                    "View",
                    Runnable { open() },
                )
            }
        }
        if (phase == Phase.IDLE) scheduleEvaluate(if (cameOnline) 8_000L else 2_000L)
        publish()
    }

    private fun scheduleEvaluate(delayMs: Long) {
        main.removeCallbacks(evaluateRunnable)
        main.postDelayed(evaluateRunnable, delayMs)
    }

    private fun evaluateNow() {
        val context = app ?: return
        main.removeCallbacks(evaluateRunnable)
        if (!startedUp) startUp()
        if (phase != Phase.IDLE) return
        val owner = owner(context)
        val mine = mine(owner)
        if (mine.isEmpty()) {
            status = ""
            setService(false)
            publish()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val manual = now < manualUntil
        val reason = if (now < pausedUntil && !manual) "Paused"
        else CatchupRules.blocker(conditions(context, manual, otherPlaying && now - otherCheckedAt < OTHER_CHECK_MS))
        if (reason != null) {
            status = reason
            publish()
            // After a pause the check comes when the idle wait ends rather than a minute later.
            val idleLeft = if (!localPlaying && lastLocalPlayingAt > 0L) IDLE_WAIT_MS - (now - lastLocalPlayingAt) else -1L
            scheduleEvaluate(if (idleLeft in 0L until RECHECK_MS) idleLeft + 1_000L else RECHECK_MS)
            return
        }
        if (now - otherCheckedAt >= OTHER_CHECK_MS) {
            // Whether another device plays costs a request, so it is asked once a minute at most.
            phase = Phase.CHECKING
            status = "Getting ready"
            publish()
            worker.execute {
                val playing = runCatching { ConnectManager.otherDevicePlaying() }.getOrNull()
                main.post {
                    otherCheckedAt = SystemClock.elapsedRealtime()
                    // An unknown answer counts as another device playing, except after "Catch up now":
                    // the listener chose to send from this phone.
                    otherPlaying = playing == true || (playing == null && SystemClock.elapsedRealtime() >= manualUntil)
                    if (phase != Phase.CHECKING) return@post
                    phase = Phase.IDLE
                    if (playing == null && otherPlaying) {
                        status = "Waiting for Spotify to answer"
                        publish()
                        scheduleEvaluate(RECHECK_MS)
                    } else {
                        evaluateNow()
                    }
                }
            }
            return
        }
        startSession(context, mine.size)
    }

    private fun startSession(context: Context, count: Int) {
        if (PlayCountMirror.lendPage(context) == null) {
            status = "Waiting while you listen"
            publish()
            scheduleEvaluate(RECHECK_MS)
            return
        }
        phase = Phase.PREPARING
        sessionSent = 0
        sessionNumber = 0
        sessionTotal = count
        triedThisSession.clear()
        status = "Opening Spotify"
        log("sending ${plays(count)}")
        setService(true)
        main.removeCallbacks(pageTimeout)
        main.postDelayed(pageTimeout, PAGE_TIMEOUT_MS)
        publish()
        pageCheck()
    }

    private val pageTimeout = Runnable {
        if (phase == Phase.PREPARING) endSession("Spotify didn't open; trying again soon", 5 * 60_000L)
    }

    /** The page became ready or got its device: the first play can start. */
    internal fun onPageReadyChanged() {
        if (phase == Phase.PREPARING) pageCheck()
    }

    private fun pageCheck() {
        if (phase != Phase.PREPARING) return
        if (!PlayCountMirror.lentPageReady()) return
        main.removeCallbacks(pageTimeout)
        startNext()
    }

    private fun startNext() {
        val context = app ?: return
        if (phase != Phase.PREPARING && phase != Phase.BETWEEN) return
        val now = SystemClock.elapsedRealtime()
        val reason = CatchupRules.blocker(conditions(context, now < manualUntil, false))
        if (reason != null) {
            endSession(reason, 0L)
            return
        }
        val s = store ?: return
        val entry = mine(owner(context)).firstOrNull { it.id !in triedThisSession }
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
            main.post { startNext() }
            return
        }
        sessionNumber++
        s.update { st ->
            st.copy(pending = st.pending.map {
                if (it.id == entry.id) {
                    it.copy(replaying = true, attempts = it.attempts + 1, replayedMs = 0L, landed = false, triedAt = System.currentTimeMillis())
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
        updateService()
        publish()
    }

    private fun sendStart(r: Replay) {
        val device = PlayCountMirror.lentDevice()
        if (device == null) {
            stopReplay("Spotify lost its player; trying again soon", 2 * 60_000L, pausePage = false)
            return
        }
        r.starts++
        r.startAt = SystemClock.elapsedRealtime()
        val position = r.plan[r.part].startMs
        PlayCountMirror.lentRun("lowQuality")
        log("starting ${r.uri} at $position ms (try ${r.starts})")
        val trackId = r.trackId
        worker.execute {
            val result = ConnectManager.playOnMirrorDevice(device, trackId, position)
            if (!result.isSuccess) {
                main.post {
                    if (replay === r && !r.landed) {
                        log("start refused: ${result.message}")
                        main.removeCallbacks(landCheck)
                        main.postDelayed(landCheck, 3_000L)
                    }
                }
            }
        }
        main.removeCallbacks(landCheck)
        main.postDelayed(landCheck, LAND_MS)
    }

    private val landCheck: Runnable = Runnable { checkLanded() }

    /** Runs [LAND_MS] after a start: tries the start again, waits out an ad, or gives the play up. */
    private fun checkLanded() {
        val r = replay ?: return
        if (r.landed) return
        val state = PlayCountMirror.lentState()
        if (state?.ad == true && SystemClock.elapsedRealtime() - r.startAt < AD_WAIT_MS) {
            main.removeCallbacks(landCheck)
            main.postDelayed(landCheck, LAND_MS)
            return
        }
        if (r.starts < START_TRIES) sendStart(r) else stopReplay("Spotify didn't play it", 0L, pausePage = true, next = true)
    }

    /** The page's player state, while Catchup holds the page. */
    internal fun onPageState(state: PlayCountPage.PageState) {
        val r = replay ?: return
        val now = SystemClock.elapsedRealtime()
        if (state.ad) return
        if (!r.landed) {
            if (state.uri == r.uri && !state.paused) {
                r.landed = true
                phase = Phase.PLAYING
                r.lastTickAt = now
                r.lastProgressAt = now
                r.lastCheckAt = now
                main.removeCallbacks(landCheck)
                saveProgress(r, force = true)
                log("${r.uri} plays on Spotify")
                main.removeCallbacks(ticker)
                main.postDelayed(ticker, TICK_MS)
                publish()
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
            if (atEnd || r.heardMs >= CatchupRules.SAFE_COUNTED_MS) {
                log("the song ended on the page and Spotify went on to $other")
                complete(r)
            } else {
                // No command from another app came first (that ends the play in onPageCommand), so
                // the page's player went on by itself; the play is settled by what was heard.
                log("Spotify went on to $other on the page before the song ended")
                stopReplay("Spotify went on to another song", 0L, pausePage = true, next = true)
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
        worker.execute {
            val other = runCatching { ConnectManager.otherDevicePlaying() }.getOrNull()
            main.post {
                if (replay !== r) return@post
                r.confirming = false
                if (PlayCountMirror.lentState()?.active != false) {
                    r.inactiveSince = 0L
                    return@post
                }
                if (other == false) {
                    stopReplay("Spotify stopped playing on this phone; trying again soon", 2 * 60_000L, pausePage = true)
                } else {
                    stopReplay("Paused because Spotify plays on another device", YIELD_BACKOFF_MS, pausePage = false)
                }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val r = replay ?: return
            if (phase != Phase.PLAYING) return
            val context = app ?: return
            val now = SystemClock.elapsedRealtime()
            val state = PlayCountMirror.lentState()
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
                val reason = CatchupRules.blocker(conditions(context, now < manualUntil, false))
                if (reason != null) {
                    stopReplay(reason, 0L, pausePage = true)
                    return
                }
            }
            if (now - r.lastProgressAt > STALL_MS) {
                stopReplay("Spotify stopped playing; trying again soon", 5 * 60_000L, pausePage = true)
                return
            }
            if (r.heardMs >= r.targetMs + 2_000L) {
                complete(r)
                return
            }
            if (hearing && state != null && now >= r.seekUntil) {
                val position = state.positionAt(System.currentTimeMillis())
                if (position >= r.plan[r.part].endMs - 250L) {
                    if (r.part + 1 < r.plan.size) {
                        r.part++
                        r.seekUntil = now + 3_000L
                        PlayCountMirror.lentRun("seek", mapOf("positionMs" to r.plan[r.part].startMs))
                    } else {
                        complete(r)
                        return
                    }
                }
            }
            if (now - lastPublishAt >= 1_000L) publish()
            // The notification's progress moves every few seconds; Android limits faster updates.
            if (now - lastServiceAt >= 5_000L) updateService()
            main.postDelayed(this, TICK_MS)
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
        store?.update { st ->
            st.copy(pending = st.pending.map {
                if (it.id == r.entryId) it.copy(replayedMs = r.heardMs, landed = r.landed || it.landed) else it
            })
        }
    }

    private fun complete(r: Replay) {
        main.removeCallbacks(ticker)
        main.removeCallbacks(landCheck)
        PlayCountMirror.lentRun("pause")
        log("${r.uri} sent: ${seconds(r.heardMs)} of ${seconds(r.targetMs)}")
        settle(r.entryId, CatchupRules.Outcome.SENT, r.heardMs, complete = true)
        sessionSent++
        replay = null
        phase = Phase.BETWEEN
        status = "Sending to Spotify"
        publish()
        main.postDelayed({ if (phase == Phase.BETWEEN) startNext() }, GAP_MS)
    }

    /**
     * Stops the play being sent for [reason]. Its fate follows [CatchupRules.afterStop]. With
     * [next] the session goes on with the next play; otherwise it ends and Catchup rests [backoffMs].
     */
    private fun stopReplay(reason: String, backoffMs: Long, pausePage: Boolean, next: Boolean = false) {
        main.removeCallbacks(ticker)
        main.removeCallbacks(landCheck)
        val r = replay
        if (r != null) {
            if (pausePage) PlayCountMirror.lentRun("pause")
            val entry = store?.state?.pending?.firstOrNull { it.id == r.entryId }
            if (entry != null) {
                val outcome = CatchupRules.afterStop(r.targetMs, r.heardMs, r.landed, entry.attempts)
                log("${r.uri} stopped ($reason) after ${seconds(r.heardMs)}: ${outcome.name.lowercase(Locale.US)}")
                settle(r.entryId, outcome, r.heardMs)
                if (outcome == CatchupRules.Outcome.SENT) sessionSent++
            }
        }
        replay = null
        if (next && phase != Phase.IDLE) {
            phase = Phase.BETWEEN
            main.postDelayed({ if (phase == Phase.BETWEEN) startNext() }, GAP_MS)
            publish()
        } else {
            endSession(reason, backoffMs)
        }
    }

    /** Applies [outcome] to the waiting play [id]: removed as sent or given up, or ready to try again. */
    private fun settle(id: String, outcome: CatchupRules.Outcome, heardMs: Long, complete: Boolean = false) {
        val s = store ?: return
        s.update { st ->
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
                        doneAt = System.currentTimeMillis(),
                        outcome = if (!sent) UNAVAILABLE else if (complete) SENT else PARTIAL,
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
        main.removeCallbacks(pageTimeout)
        main.removeCallbacks(ticker)
        main.removeCallbacks(landCheck)
        replay = null
        val wasRunning = phase != Phase.IDLE && phase != Phase.CHECKING
        phase = Phase.IDLE
        if (backoffMs > 0L) backoffUntil = SystemClock.elapsedRealtime() + backoffMs
        if (wasRunning) PlayCountMirror.returnPage()
        setService(false)
        if (sessionSent > 0) {
            AppNotice.show(
                "✨ Spotify Catchup sent ${plays(sessionSent)} to Spotify",
                AppNoticeKind.SUCCESS,
                5_000L,
            )
            log("session ended: ${plays(sessionSent)} sent")
        }
        sessionSent = 0
        triedThisSession.clear()
        status = reason.orEmpty()
        publish()
        scheduleEvaluate(if (backoffMs > 0L) backoffMs.coerceAtMost(RECHECK_MS * 30) else RECHECK_MS)
    }

    /** Spotishit plays again: the page goes back to the mirror at once. */
    private fun yieldForLocal() {
        log("Spotishit plays: catch-up waits")
        stopReplay("Waiting while you listen", 0L, pausePage = false)
    }

    /** A message from Spotify to the page while Catchup holds it. */
    internal fun onPageCommand(dealerText: String) {
        if (TrackPlaybackCommand.parse(dealerText) != null) return
        val r = replay
        if (r != null && SystemClock.elapsedRealtime() - r.startAt < OWN_START_MS) return
        if (phase == Phase.IDLE) return
        // Commands sent by this phone's own devices (Spotishit's Connect device, its observer and
        // the page) are not another app taking control.
        val sender = runCatching {
            (RemoteCommandParser.parseDealerFrame(dealerText) as? DealerFrame.Request)?.envelope?.sentByDeviceId
        }.getOrNull()
        if (sender != null && ConnectManager.isOwnDevice(sender)) return
        log("another Spotify app sent a command to the page: catch-up rests")
        stopReplay("Paused because Spotify was used on another device", YIELD_BACKOFF_MS, pausePage = true)
    }

    /** The page closed (renderer gone or signed out) while Catchup held it. */
    internal fun onPageGone() {
        if (phase == Phase.IDLE) return
        stopReplay("Spotify closed; trying again soon", 2 * 60_000L, pausePage = false)
    }

    // ---- the notification while plays are sent ---------------------------------------------

    private var serviceOn = false

    private fun setService(on: Boolean) {
        val context = app ?: return
        if (on == serviceOn) return
        serviceOn = on
        if (on) CatchupService.start(context, notificationLine()) else CatchupService.stop(context)
    }

    private fun updateService() {
        val context = app ?: return
        if (serviceOn) CatchupService.update(context, notificationLine())
    }

    private var lastServiceAt = 0L

    /** The notification's lines: the song being sent with its progress, or the opening step. */
    private fun notificationLine(): CatchupService.Companion.Line {
        lastServiceAt = SystemClock.elapsedRealtime()
        val r = replay
        val entry = r?.let { rr -> storeOrNull?.state?.pending?.firstOrNull { it.id == rr.entryId } }
        if (r == null || entry == null) {
            return CatchupService.Companion.Line("Spotify Catchup", "Opening Spotify to send plays it missed", -1)
        }
        val count = if (r.total > 1) " · ${r.number} of ${r.total}" else ""
        val progress = ((r.heardMs * 100L) / r.targetMs.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
        val who = entry.artist.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
        return CatchupService.Companion.Line(entry.title.ifBlank { "Spotify Catchup" }, "${who}Catching up on Spotify$count", progress)
    }

    // ---- helpers ------------------------------------------------------------------------------

    private var lastPublishAt = 0L

    private fun publish() {
        val context = app ?: return
        val s = storeOrNull
        lastPublishAt = SystemClock.elapsedRealtime()
        if (s == null) {
            _state.value = Snapshot(enabled = enabled(context), mobileData = mobileData(context), status = status)
            return
        }
        val owner = owner(context)
        val all = s.state.pending
        val mine = all.filter { it.owner == owner }.sortedBy { it.startedAt }
        val r = replay
        val running = r?.let { rr ->
            mine.firstOrNull { it.id == rr.entryId }?.let {
                Running(it.id, it.title, it.artist, it.cover, rr.heardMs, rr.targetMs, rr.number, rr.total.coerceAtLeast(rr.number), rr.landed)
            }
        }
        val l = listen
        _state.value = Snapshot(
            pending = mine,
            otherAccount = all.size - mine.size,
            recent = s.state.recent.asReversed(),
            running = running,
            status = status,
            sentCount = s.state.sentCount,
            sentMs = s.state.sentMs,
            enabled = enabled(context),
            mobileData = mobileData(context),
            savingNow = l != null && localPlaying && !l.excluded && l.entry.reason.isNotEmpty() &&
                l.entry.reason != REASON_WEAK && l.pageMs < CatchupRules.SAFE_COUNTED_MS,
            paused = SystemClock.elapsedRealtime() < pausedUntil,
            active = phase != Phase.IDLE && phase != Phase.CHECKING,
            sessionNumber = sessionNumber,
            sessionTotal = sessionTotal,
        )
    }

    private fun mine(owner: String): List<CatchupStore.Entry> =
        store?.state?.pending.orEmpty().filter { it.owner == owner && owner.isNotEmpty() }.sortedBy { it.startedAt }

    private var ownerSpDc: String? = null
    private var ownerHash = ""

    /** The signed-in account, as the hash of its session that the app's caches also use. */
    private fun owner(context: Context): String {
        val spDc = SpotifySession.spDc(context)
        if (spDc == ownerSpDc) return ownerHash
        ownerSpDc = spDc
        ownerHash = runCatching { com.music.spotui.data.api.Api.HomeCache.accountOwner(context) }.getOrDefault("")
        return ownerHash
    }

    private fun conditions(context: Context, manual: Boolean, otherDevice: Boolean): CatchupRules.Conditions {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !com.music.spotui.net.DataMode.offlineNow()
        val metered = runCatching { cm?.isActiveNetworkMetered }.getOrNull() ?: true
        // Android's Data Saver, or Spotishit's Data saver: on mobile data the page waits for Wi-Fi.
        val dataSaver = metered && (runCatching { cm?.restrictBackgroundStatus }.getOrNull() ==
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED ||
            com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER)
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull() ?: 100
        val charging = runCatching { battery?.isCharging }.getOrNull() ?: false
        val now = SystemClock.elapsedRealtime()
        val spDc = SpotifySession.spDc(context)
        return CatchupRules.Conditions(
            enabled = enabled(context),
            countingOn = PlayCountSettings.enabled(context),
            signedIn = spDc.isNotBlank() && owner(context).isNotEmpty(),
            pageSupported = PlayCountPage.supported(),
            online = online,
            steady = !runCatching { com.music.spotui.update.NetworkNotice.isPoorOrOffline(context) }.getOrDefault(false),
            metered = metered,
            mobileAllowed = mobileData(context),
            dataSaver = dataSaver,
            batterySaver = com.music.spotui.power.PowerMode.saving(context),
            batteryLow = level in 0..14 && !charging,
            listening = localPlaying || (lastLocalPlayingAt > 0L && now - lastLocalPlayingAt < IDLE_WAIT_MS) ||
                PlayCountMirror.holdsPlayingSong(),
            otherDevicePlaying = otherDevice,
            backedOff = now < backoffUntil,
            manual = manual,
        )
    }

    private fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /** Opens the Spotify Catchup page; while the app's navigation is still starting it tries again for a few seconds. */
    @JvmStatic
    fun open() = open(0)

    private fun open(tries: Int) {
        val nav = com.music.spotui.ui.AppWindow.nav()
        if (nav == null) {
            if (tries < 10) main.postDelayed({ open(tries + 1) }, 400L)
            return
        }
        runCatching { nav.navigate(CATCHUP_ROUTE) { launchSingleTop = true } }
    }

    /** The navigation route of the Catchup page. */
    const val CATCHUP_ROUTE = "catchup"

    /** Reason labels shown with each waiting play. */
    private const val REASON_WEAK = "Weak connection"

    private fun reasonLabel(reason: String): String = when {
        reason == PlayCountRules.REASON_OFFLINE -> "Listened offline"
        reason == PlayCountRules.REASON_DATA_SAVER -> "Data Saver was on"
        reason.startsWith(PlayCountRules.REASON_SPEED_PREFIX) -> "Played at another speed"
        else -> REASON_WEAK
    }

    /** "1 play" or "N plays". */
    @JvmStatic
    fun plays(count: Int): String = if (count == 1) "1 play" else "$count plays"

    private fun seconds(ms: Long): String = String.format(Locale.US, "%.1f s", ms / 1000f)

    private fun log(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", System.currentTimeMillis(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG) logRing.removeFirst()
        }
        runCatching { Log.i(TAG, line) }
    }
}
