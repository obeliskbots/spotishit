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

import com.music.spotui.connect.ConnectRepeatMode
import com.music.spotui.connect.protocol.TrackUri
import kotlin.math.abs

/**
 * The songs around the one the page is started with, in the order Spotishit plays them. Other
 * Spotify apps then show Spotishit's queue, and their Next and Previous lead to its songs.
 */
data class MirrorList(
    /** The playlist or album the queue comes from, or the started song's own address. */
    val contextUri: String,
    val tracks: List<String>,
    /** The row of [tracks] to start with. */
    val index: Int,
) {
    /** The song that follows [uri] in [tracks], or null. */
    fun after(uri: String): String? = tracks.indexOf(uri).takeIf { it >= 0 }?.let { tracks.getOrNull(it + 1) }

    companion object {
        /** How many songs before and after the current one the page is given. */
        const val BEFORE = 25
        const val AFTER = 75

        /**
         * The list for [uri] at row [index] of [queue], or null when the queue holds no other song
         * with a Spotify address. [contextUri] is the list the queue was started from, if known.
         */
        fun of(uri: String, queue: List<String>, index: Int, contextUri: String?): MirrorList? {
            val row = index.takeIf { queue.getOrNull(it) == uri } ?: queue.indexOf(uri)
            if (row < 0) return null
            val before = queue.subList((row - BEFORE).coerceAtLeast(0), row).filter(::isTrack)
            val after = queue.subList(row + 1, (row + 1 + AFTER).coerceAtMost(queue.size)).filter(::isTrack)
            if (before.isEmpty() && after.isEmpty()) return null
            val list = contextUri?.takeIf { it.startsWith("spotify:playlist:") || it.startsWith("spotify:album:") }
            return MirrorList(list ?: uri, before + uri + after, before.size)
        }

        /**
         * The row of [queue] a skip forward on the page leads to, when the page went to [uri]: the
         * row after [index], or with [shuffled] on the later row that holds [uri], because the
         * page shuffles the same list in an order of its own.
         */
        fun nextRow(uri: String?, queue: List<String>, index: Int, shuffled: Boolean): Int {
            val next = index + 1
            if (!shuffled || uri == null) return next
            return (next until queue.size).firstOrNull { queue[it] == uri } ?: next
        }

        private fun isTrack(uri: String): Boolean =
            uri.startsWith(TrackUri.TRACK_PREFIX) && TrackUri.extractTrackId(uri) != null
    }
}

/** Shuffle and repeat as the Web Player names them: [repeat] is 0 for off, 1 for the list, 2 for one song. */
data class PageOptions(val shuffle: Boolean, val repeat: Int) {
    /** [repeat] as Spotishit's Connect models name it (see [ConnectRepeatMode]). */
    val connectRepeat: Int
        get() = when (repeat) {
            1 -> ConnectRepeatMode.CONTEXT
            2 -> ConnectRepeatMode.TRACK
            else -> ConnectRepeatMode.OFF
        }

    companion object {
        /** The options of Spotishit's player in the Web Player's terms. */
        fun of(shuffle: Boolean, connectRepeat: Int): PageOptions = PageOptions(
            shuffle,
            when (connectRepeat) {
                ConnectRepeatMode.CONTEXT -> 1
                ConnectRepeatMode.TRACK -> 2
                else -> 0
            },
        )
    }
}

/**
 * Recognises the state Spotify sends in answer to a start that Spotishit asked for. Each start is
 * answered by one state. Every other state is a request of another Spotify app and is followed,
 * also right after a start. A request that was on its way when the connection was lost can reach
 * Spotify minutes later, when Spotishit plays another song already; its answer is told apart as
 * well ([LATE_MS]). Times are milliseconds.
 */
class OwnStarts {
    /** What a state is to the starts that were sent. */
    enum class Match {
        /** Not an answer: another Spotify app asked for it. */
        NONE,

        /** The answer to a start. */
        ANSWER,

        /** The answer to a start with one song, on another song than that one. */
        WRONG_SONG,

        /** The answer to a start with a list, on another song than the one asked for. */
        WRONG_SONG_OF_LIST,
    }

    private class Start(val uri: String, val positionMs: Long, val list: String?, val at: Long) {
        /** Whether Spotify replied to the request, and when; null while it is under way. */
        var reply: Boolean? = null
        var repliedAt = 0L

        /** When the page first played the song, or 0. */
        var landedAt = 0L

        /** Whether a song that nobody asked for can still be where this start led to. */
        fun canMiss(now: Long): Boolean = landedAt == 0L && (reply == null || now - maxOf(at, repliedAt) <= WRONG_SONG_MS)

        fun isOver(now: Long): Boolean = when {
            reply != true -> now - at > LATE_MS
            landedAt > 0L -> now - maxOf(landedAt, repliedAt) > LANDED_ANSWER_MS
            else -> now - repliedAt > ANSWER_MS
        }

        /** Whether [state] can be the answer: the start's song, at its position. */
        fun leadsTo(state: TrackPlaybackCommand): Boolean = uri == state.uri &&
            (state.seekToMs == null || abs(state.seekToMs - positionMs) <= POSITION_MS) &&
            // A song that was heard since then can be paused and resumed on another device.
            (reply != false || !state.transportOnly)
    }

    private val open = ArrayList<Start>()

    /** A start of [uri] at [positionMs] was sent at [now], in the list [list] or alone. */
    fun sent(uri: String, positionMs: Long, list: String?, now: Long) {
        open.removeAll { it.isOver(now) || (it.uri == uri && it.reply == true) }
        open += Start(uri, positionMs, list, now)
    }

    /** The request for the start of [uri] sent at [at] ended at [now], with a [reply] from Spotify or without one. */
    fun replied(uri: String, at: Long, reply: Boolean, now: Long = at) {
        open.firstOrNull { it.uri == uri && it.at == at }?.let {
            it.reply = reply
            it.repliedAt = now
        }
    }

    /**
     * The page plays [uri]. Its start is answered with that once Spotify has replied to it; until
     * then the page can have come to the song by itself, and the answer is still on its way. A start
     * sent only just before [now] has not reached Spotify yet.
     */
    fun landed(uri: String, now: Long) {
        open.forEach { if (it.uri == uri && it.landedAt == 0L && now - it.at >= ON_ITS_WAY_MS) it.landedAt = now }
    }

    /** Whether a start of another song than [uri] can still reach the page. */
    fun leadElsewhere(uri: String, now: Long): Boolean =
        open.any { it.uri != uri && it.reply != false && now - it.at < ANSWER_MS }

    /** Nothing is mirrored any more. A start without a reply is kept, since its answer can still come. */
    fun clear() {
        open.removeAll { it.reply == true }
    }

    /** Whether [state] answers a start. An answered start is forgotten. */
    fun match(state: TrackPlaybackCommand, now: Long): Match {
        open.removeAll { it.isOver(now) }
        // An advertisement item before the song is not the answer yet: the song follows it.
        if (state.uri == null || state.paused || state.uri.startsWith(AD_PREFIX)) return Match.NONE
        // Of several tries for a song the one from that position counts as answered, and of equal ones
        // the newest: an older one without a reply can still be answered for longer.
        val answered = open.filter { it.leadsTo(state) }
            .minWithOrNull(compareBy({ abs((state.seekToMs ?: 0L) - it.positionMs) / POSITION_MS }, { -it.at }))
        if (answered != null) {
            open.remove(answered)
            return Match.ANSWER
        }
        if (state.move != null || state.transportOnly) return Match.NONE
        // A song that is started alone is its own context.
        val missed = open.lastOrNull { (it.list ?: it.uri) == state.contextUri && it.canMiss(now) }
            ?: return Match.NONE
        open.remove(missed)
        return if (missed.list == null) Match.WRONG_SONG else Match.WRONG_SONG_OF_LIST
    }

    companion object {
        /** A start Spotify replied to is answered within this time, or this soon when the page plays the song. */
        const val ANSWER_MS = 8_000L
        const val LANDED_ANSWER_MS = 1_000L

        /** A start without a reply can be answered this much later, once the phone is online again. */
        const val LATE_MS = 180_000L
        const val WRONG_SONG_MS = 3_000L
        const val POSITION_MS = 1_500L
        const val ON_ITS_WAY_MS = 100L
        private const val AD_PREFIX = "spotify:ad:"
    }
}

/**
 * Keeps shuffle and repeat the same on the page and on Spotishit's player. The side that changed
 * since both last agreed is followed by the other one, so a change on another device reaches
 * Spotishit and a change in Spotishit shows on the other devices. A request counts as agreed once
 * it is made: the side that was asked is not always read again before the next change (Spotishit
 * is not sampled while it is paused). Times are milliseconds.
 */
class OptionSync {
    sealed class Step {
        data object None : Step()

        /** The page is set to [options]. */
        data class ToPage(val options: PageOptions) : Step()

        /** Spotishit's player is set to [options]. */
        data class ToLocal(val options: PageOptions) : Step()
    }

    private var agreed: PageOptions? = null
    private var asked: Step = Step.None
    private var askedAt = 0L
    private var askedFor: Pair<PageOptions, PageOptions>? = null

    /** What the page was asked for in the last [ANSWER_MS], and when. It shows one after the other. */
    private val requests = ArrayList<Pair<PageOptions, Long>>()
    private var tries = 0

    /** Another song or list starts on the page; Spotishit's settings count from there. */
    fun reset() {
        agreed = null
        asked = Step.None
        askedFor = null
        tries = 0
    }

    /** What to do when the page shows [page] and Spotishit has [local]. */
    fun step(page: PageOptions?, local: PageOptions, now: Long): Step {
        if (page == null) return Step.None
        if (page == local) {
            agreed = page
            // The page may still take over an earlier request, which was withdrawn since.
            if (isComing(local, now)) return Step.None
            asked = Step.None
            askedFor = null
            tries = 0
            return Step.None
        }
        // The page shows a request that was withdrawn before it got there.
        requests.removeAll { now - it.second >= ANSWER_MS }
        val late = requests.any { it.first == page }
        // A request without an effect ends with the page on Spotishit's settings.
        val again = askedFor == page to local || partlyAnswered(page, local)
        // The page answers one setting after the other, and may still answer the request before.
        val answering = asked is Step.ToPage && askedFor?.second == local && now - askedAt < ANSWER_MS
        if (answering) return Step.None
        if (again) {
            // The last request is still on its way, or was not taken over.
            if (now - askedAt < ANSWER_MS || tries >= MAX_TRIES) return Step.None
        } else {
            tries = 0
        }
        val before = agreed
        // Spotishit may still show what it had before the last request.
        val taking = asked is Step.ToLocal && askedFor?.second == local && now - askedAt < ANSWER_MS
        val unchanged = local == before || taking
        val step = if (before != null && !again && !late && page != before && unchanged) Step.ToLocal(page) else Step.ToPage(local)
        agreed = if (step is Step.ToLocal) page else local
        asked = step
        askedAt = now
        if (step is Step.ToPage) requests += local to now
        askedFor = page to local
        tries++
        return step
    }

    /**
     * Whether the page, which shows [page], has to be asked for the [setting] of [wanted]. It has to
     * as well when it was asked for another one a moment ago, which it does not show yet.
     */
    fun <T> needs(page: PageOptions, wanted: PageOptions, setting: (PageOptions) -> T): Boolean =
        setting(page) != setting(wanted) || requests.any { setting(it.first) != setting(wanted) }

    /** Whether the page was asked a moment ago for settings that Spotishit, on [local] now, no longer has. */
    private fun isComing(local: PageOptions, now: Long): Boolean =
        (asked as? Step.ToPage)?.let { it.options != local } == true && now - askedAt < ANSWER_MS

    /** Whether the page took one of the two settings it was asked for and kept the other as it was. */
    private fun partlyAnswered(page: PageOptions, local: PageOptions): Boolean {
        val (had, wanted) = askedFor ?: return false
        return asked is Step.ToPage && wanted == local &&
            (page.shuffle == had.shuffle || page.shuffle == wanted.shuffle) &&
            (page.repeat == had.repeat || page.repeat == wanted.repeat)
    }

    companion object {
        const val ANSWER_MS = 2_000L
        const val MAX_TRIES = 3
    }
}
