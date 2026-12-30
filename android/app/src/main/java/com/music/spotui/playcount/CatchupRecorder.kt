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

import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectSnapshot
import java.util.Locale
import java.util.UUID

/**
 * Follows every listen in Spotishit for Spotify Catchup: which parts of the track were heard, and how
 * long the hidden page played the same song. When the listen ends, [CatchupRules.decide] keeps it
 * only if Spotify did not receive it. The listen in progress is saved every few seconds, so a listen
 * survives the end of the process and is continued, not counted twice, when the same song resumes.
 * Main thread.
 */
internal class CatchupRecorder(private val host: CatchupHost, private val sender: CatchupSender) {
    /** The listen being followed now. */
    private class Listen(
        var entry: CatchupStore.Entry,
        var lastPositionMs: Long,
        var lastTickAt: Long,
        /** The longest time the hidden page played this song at a stretch during this listen. */
        var pageMs: Long,
        /** The page's play that runs now, and how long it lasted so far. Each one starts at 0 for Spotify. */
        var pagePlay: Int,
        var pagePlayMs: Long,
        /** Time of this listen while the hidden page was still loading or starting the song. */
        var startingMs: Long,
        /** Whether the page played this song at the previous tick. */
        var pageWasCounting: Boolean,
        /** Counting was off by choice at some point of this listen. */
        var excluded: Boolean,
        /** Wall time of the last saved draft, or 0, and whether the page had counted the listen by then. */
        var savedAt: Long,
        var savedCounted: Boolean = false,
    )

    private var listen: Listen? = null

    /** The listen that was saved when the process ended, until its song resumes or it is finished. */
    private var recovered: CatchupStore.Draft? = null

    private var startedUp = false

    private val finishRecovered = Runnable {
        val draft = recovered ?: return@Runnable
        recovered = null
        finishDraft(draft)
        // Nothing else asks the sender to look when no song plays in this process.
        sender.onLocalStopped()
    }

    /** Whether the page has played [trackId] during this listen for so long that Spotify has it. */
    fun isCounted(trackId: String): Boolean =
        listen?.let { it.entry.trackId == trackId && it.pageMs >= CatchupRules.PAGE_COUNTED_MS } == true

    /** Whether the song that plays now is being kept for later. */
    val savingNow: Boolean
        get() = listen?.let {
            host.enabled() && sender.localPlaying && !it.excluded && it.entry.reason.isNotEmpty() &&
                it.entry.reason != REASON_WEAK && it.entry.reason != REASON_REFUSED && it.pageMs < CatchupRules.SAFE_COUNTED_MS
        } == true

    /** Takes over what the process before this one saved. Does its work once. */
    fun startUp() {
        if (startedUp) return
        startedUp = true
        sender.startUp()
        val draft = host.store.draft
        if (draft != null && listen == null) {
            recovered = draft
            // Its song can go on until then; a listen that was finished before would be a second play.
            val left = draft.savedAt + CatchupRules.RESUME_WINDOW_MS - host.clock()
            host.postDelayed(finishRecovered, left.coerceIn(RECOVER_WAIT_MS, CatchupRules.RESUME_WINDOW_MS))
        }
    }

    /** Catchup was turned off: the listen in progress is not kept. */
    fun forget() {
        listen = null
        recovered = null
        host.removeCallbacks(finishRecovered)
        host.store.saveDraft(null)
    }

    /**
     * A tick of Spotishit's player, reported by [SongMirror.onLocal] before it acts on it.
     * [trackId] is the Spotify track playing (null for other content), [skipReason] why the mirror
     * does not count it (null when it does), [restarted] whether the same track began again,
     * [pageCounting] whether the hidden page plays this very track right now, [pageStarting]
     * whether the page is still loading or starting it within its allowed time, [pagePlay] the
     * number of the page's play: each start on the page is a play of its own to Spotify, and
     * [pageRefused] whether Spotify gave the page no licence for the song.
     */
    fun onLocal(
        snapshot: ConnectSnapshot,
        trackId: String?,
        skipReason: String?,
        restarted: Boolean,
        pageCounting: Boolean,
        pageStarting: Boolean,
        pagePlay: Int,
        pageRefused: Boolean,
    ) {
        val now = host.elapsed()
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        val active = playing || snapshot.state == ConnectPlaybackState.PAUSED
        val wasPlaying = sender.localPlaying
        sender.onLocal(playing, trackId)
        startUp()

        val current = listen
        if (current != null && (!active || trackId == null || current.entry.trackId != trackId || restarted)) {
            listen = null
            finish(current)
        }
        // Once Spotishit has been quiet for a while, waiting plays may go out.
        if (wasPlaying && !playing) sender.onLocalStopped()
        if (!active || trackId == null) {
            host.publish()
            return
        }

        var l = listen
        if (l == null) {
            // A paused song (for example the one restored at start-up) begins no listen.
            if (!playing) return
            l = begin(trackId, snapshot, now, pagePlay)
            listen = l
        } else {
            // Nothing was heard since the last tick when the song stood still then.
            val elapsed = if (wasPlaying) (now - l.lastTickAt).coerceAtLeast(0L) else 0L
            if (l.pagePlay != pagePlay) {
                l.pagePlay = pagePlay
                l.pagePlayMs = 0L
            }
            if (playing) {
                val before = CatchupRules.listenedMs(l.entry.segments)
                l.entry = l.entry.copy(
                    segments = CatchupRules.advance(
                        l.entry.segments, l.lastPositionMs, snapshot.positionMs, elapsed, host.localSpeed(),
                    ),
                )
                // The page time follows the time heard in this step. When the page already played at
                // the previous tick, all of the step is credited, even when ticks were far apart (the
                // phone may sample less often with the screen off); otherwise the page started
                // within the step and at most PAGE_SAMPLE_CAP_MS of it is credited. The page plays
                // at the listener's speed, so its share is measured in song time as the listen is.
                val heard = (CatchupRules.listenedMs(l.entry.segments) - before).coerceAtLeast(0L)
                val songElapsed = (elapsed * host.localSpeed().coerceIn(0.25f, 4f)).toLong()
                val step = minOf(songElapsed, heard + CatchupRules.SEEK_SLACK_MS)
                if (pageCounting) {
                    l.pagePlayMs += if (l.pageWasCounting) step else step.coerceAtMost(PAGE_SAMPLE_CAP_MS)
                    l.pageMs = maxOf(l.pageMs, l.pagePlayMs)
                } else if (pageStarting && skipReason == null) {
                    l.startingMs += step.coerceAtMost(PAGE_SAMPLE_CAP_MS)
                }
            }
            l.lastPositionMs = snapshot.positionMs
            l.lastTickAt = now
        }
        l.pageWasCounting = playing && pageCounting

        when {
            skipReason == null -> if (playing && !pageCounting && !pageStarting && l.lastTickAt > 0L) {
                if (pageRefused && (l.entry.reason.isEmpty() || l.entry.reason == REASON_WEAK)) {
                    l.entry = l.entry.copy(reason = REASON_REFUSED)
                } else if (l.entry.reason.isEmpty()) {
                    l.entry = l.entry.copy(reason = REASON_WEAK)
                }
            }
            PlayCountRules.catchable(skipReason) -> {
                val label = reasonLabel(skipReason)
                if (l.entry.reason != label) l.entry = l.entry.copy(reason = label)
            }
            else -> l.excluded = true
        }
        if (l.entry.durationMs <= 0L && snapshot.durationMs > 0L) l.entry = l.entry.copy(durationMs = snapshot.durationMs)
        if (CatchupRules.listenedMs(l.entry.segments) < 6_000L) refreshDetails(l)

        // The listen is saved until the page has counted it, and then only when it is paused. That
        // copy tells the next process not to start the same listen on the page again.
        val s = host.store
        val wall = host.clock()
        val counted = l.pageMs >= CatchupRules.PAGE_COUNTED_MS
        if (l.excluded) {
            if (s.draft?.entry?.id == l.entry.id) s.saveDraft(null)
        } else if (counted != l.savedCounted || (wasPlaying && !playing) || (!counted && wall - l.savedAt !in 0L until DRAFT_SAVE_MS)) {
            l.savedAt = wall
            l.savedCounted = counted
            s.saveDraft(CatchupStore.Draft(l.entry, l.lastPositionMs, l.pageMs, l.excluded, wall, l.startingMs))
        }
        host.publish(if (wasPlaying != playing) 0L else PUBLISH_MS)
    }

    /**
     * A tick of Spotishit's player while "Count plays on Spotify" is off. Every listen would then
     * be excluded (the reason "setting off" is not one Catchup sends later), so no listen is kept
     * and no song details are looked up. Only what a catch-up needs from the player is followed:
     * a running catch-up waits while Spotishit plays, and waiting plays may go out once Spotishit
     * has been quiet. A listen still open from before the setting changed ends as excluded.
     */
    fun onLocalUncounted(playing: Boolean) {
        val wasPlaying = sender.localPlaying
        sender.onLocal(playing, null)
        if (!host.enabled()) {
            if (listen != null) forget()
            return
        }
        startUp()
        val current = listen
        if (current != null) {
            listen = null
            current.excluded = true
            finish(current)
        }
        if (wasPlaying && !playing) sender.onLocalStopped()
        host.publish(if (wasPlaying != playing) 0L else PUBLISH_MS)
    }

    private fun begin(trackId: String, snapshot: ConnectSnapshot, now: Long, pagePlay: Int): Listen {
        val owner = host.owner()
        val wall = host.clock()
        val position = snapshot.positionMs
        val draft = recovered
        if (draft != null) {
            recovered = null
            host.removeCallbacks(finishRecovered)
            if (draft.entry.owner == owner &&
                CatchupRules.continues(draft.entry.trackId, draft.lastPositionMs, draft.savedAt, trackId, position, wall)
            ) {
                host.log("${draft.entry.trackId} resumed after the app restarted: the same listen continues")
                return Listen(
                    entry = draft.entry.copy(segments = draft.entry.segments + CatchupRules.Segment(position, position)),
                    lastPositionMs = position,
                    lastTickAt = now,
                    pageMs = draft.pageMs,
                    pagePlay = pagePlay,
                    pagePlayMs = 0L,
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
            entry, position, now, pageMs = 0L, pagePlay = pagePlay, pagePlayMs = 0L, startingMs = 0L, pageWasCounting = false,
            excluded = owner.isEmpty(), savedAt = 0L,
        ).also { refreshDetails(it) }
    }

    /** Takes the song's title, artist and cover from the player when it shows this track. */
    private fun refreshDetails(l: Listen) {
        val (title, artist, cover) = host.songDetails(l.entry.trackId) ?: return
        if (title != l.entry.title || artist != l.entry.artist || cover != l.entry.cover) {
            l.entry = l.entry.copy(title = title, artist = artist, cover = cover)
        }
    }

    private fun finish(l: Listen) {
        val s = host.store
        finishEntry(l.entry, l.pageMs, l.excluded, l.startingMs)
        if (s.draft?.entry?.id == l.entry.id) s.saveDraft(null)
    }

    private fun finishDraft(draft: CatchupStore.Draft) {
        val s = host.store
        finishEntry(draft.entry, draft.pageMs, draft.excluded, draft.startingMs)
        if (s.draft?.entry?.id == draft.entry.id) s.saveDraft(null)
    }

    /** Applies [CatchupRules.decide] to a finished listen and queues it when Spotify missed it. */
    private fun finishEntry(raw: CatchupStore.Entry, pageMs: Long, excluded: Boolean, startingMs: Long) {
        val s = host.store
        val entry = raw.copy(segments = CatchupRules.cleaned(raw.segments))
        val decision = CatchupRules.decide(entry.listenedMs, pageMs, excluded || entry.owner.isEmpty(), startingMs)
        if (entry.listenedMs >= CatchupRules.MIN_LISTEN_MS || decision == CatchupRules.Decision.QUEUE) {
            val why = if (decision == CatchupRules.Decision.QUEUE) " (${entry.reason.ifEmpty { REASON_WEAK }})" else ""
            host.log(
                "${entry.trackId}: heard ${seconds(entry.listenedMs)}, on Spotify ${seconds(pageMs)}, " +
                    "starting ${seconds(startingMs)}: ${decision.name.lowercase(Locale.US)}$why",
            )
        }
        if (decision != CatchupRules.Decision.QUEUE || !host.enabled()) return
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
            host.noticeSaved()
        }
        host.publish()
    }

    private companion object {
        /** The listen in progress is saved at least this often while it plays. */
        const val DRAFT_SAVE_MS = 8_000L

        /** A listen saved before the process ended waits at least this long for its song to resume. */
        const val RECOVER_WAIT_MS = 90_000L

        /**
         * Most page time credited for one Connect sample when the page did not already play at the
         * previous sample. While the page holds playback, Connect samples Spotishit's player every
         * second, so the page started at most that long before; when it played at both samples, the
         * song's progress between them is credited, however far apart they were.
         */
        const val PAGE_SAMPLE_CAP_MS = 6_000L

        /** While a song plays the screens are told about it this often. */
        const val PUBLISH_MS = 2_000L

        /** Reason labels shown with each waiting play. */
        const val REASON_WEAK = "Weak connection"
        const val REASON_REFUSED = "Spotify didn't play it"

        fun reasonLabel(reason: String): String = when {
            reason == PlayCountRules.REASON_OFFLINE -> "Listened offline"
            reason == PlayCountRules.REASON_DATA_SAVER -> "Data Saver was on"
            reason.startsWith(PlayCountRules.REASON_SPEED_PREFIX) -> "Played at another speed"
            else -> REASON_WEAK
        }
    }
}
