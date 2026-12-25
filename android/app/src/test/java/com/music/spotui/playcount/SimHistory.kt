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

/**
 * Compares the history Spotify would write with what was heard in Spotishit, once a session is
 * over and Spotify Catchup has sent what waited. Every difference is one line, by kind:
 *
 * - `MISSING`: a song heard for 30 seconds or more stands in the history neither way.
 * - `NEARLY`: the same for a song the page played for 18 to 30 seconds. Spotify may have it, so it
 *   counts as recorded (see [CatchupRules.SAFE_COUNTED_MS]).
 * - `TWICE`: one listen stands there more than once.
 * - `UNHEARD`: a song stands there that was not heard then.
 * - `STRAY`: the page played a song that was not heard then, for longer than it may be ahead.
 * - `BRIEF`: the same for more than a second. The page went on to the next song, which it may do a
 *   few seconds before Spotishit, and the listener then did something else.
 * - `SHORT`: a song heard for much less than 30 seconds stands there.
 */
internal object SimHistory {
    /** Spotify records a play from here on. */
    private const val COUNTS_MS = 30_000L

    /** Around that point the two players' small differences decide, which no listener notices. */
    private const val EDGE_MS = 6_000L

    private const val NEARLY_MS = 18_000L

    /** The page may be this much before or after Spotishit with the same song. */
    private const val APART_MS = 10_000L

    /** The page is stopped once it has been ahead on another song for [PlayCountRules.AHEAD_MS]; it is asked a moment later. */
    private const val AHEAD_MS = 12_000L

    fun compare(phone: SimPhone): List<Pair<String, String>> {
        val found = ArrayList<Pair<String, String>>()
        val heard = phone.player.ledger.plays
        val end = phone.time.now
        val page = phone.spotify.ledger.plays
        val mirrored = page.filter { it.catchup == null }
        val listens = HashMap<SimPlay, ArrayList<SimPlay>>()
        for (play in mirrored) {
            val listen = heard.filter { it.uri == play.uri && shared(play, it, APART_MS) > 0L }
                .maxWithOrNull(compareBy({ shared(play, it, 0L) }, { shared(play, it, APART_MS) }))
            if (listen != null) {
                listens.getOrPut(listen) { ArrayList() } += play
                continue
            }
            val what = "${play.name()} for ${play.songMs} ms from ${at(play.startedAt)}"
            when {
                play.songMs >= COUNTS_MS -> found += "UNHEARD" to what
                play.songMs > AHEAD_MS -> found += "STRAY" to what
                play.songMs > 1_000L -> found += "BRIEF" to what
            }
        }
        val done = phone.store.state
        val begun = phone.time.clock() - end
        val sent = page.filter { it.catchup != null }.groupBy { it.catchup }
        val kept = phone.queued.groupBy { entry -> heard.lastOrNull { it.uri.endsWith(entry.trackId) && begun + it.startedAt <= entry.startedAt } }
        for (listen in heard) {
            val plays = listens[listen].orEmpty()
            val entries = kept[listen].orEmpty()
            val replays = entries.flatMap { sent[it.id].orEmpty() }
            val counted = (plays + replays).filter { it.songMs >= COUNTS_MS }
            // A listen that is paused at the end of the session is still open, and saved as a draft.
            val open = phone.store.draft?.entry?.let { listen === heard.last() && it.uri == listen.uri } == true
            val waits = open || entries.any { entry -> done.pending.any { it.id == entry.id } }
            val name = "${listen.name()} from ${at(listen.startedAt)}, heard ${listen.songMs} ms, on the page ${plays.map { it.songMs }}" +
                if (entries.isNotEmpty()) ", sent later ${replays.map { it.songMs }}" else ""
            when {
                counted.count { !it.picked } > 1 && listen.eligible -> found += "TWICE" to name
                counted.isEmpty() && !waits && listen.eligible && listen.songMs >= COUNTS_MS + EDGE_MS ->
                    found += (if ((plays + replays).any { it.songMs >= NEARLY_MS }) "NEARLY" else "MISSING") to name
                counted.isNotEmpty() && listen.songMs < COUNTS_MS - AHEAD_MS -> found += "SHORT" to name
            }
        }
        return found
    }

    /** How long [play] was on the page while [listen] was heard, or at most [apartMs] before or after that. */
    private fun shared(play: SimPlay, listen: SimPlay, apartMs: Long): Long = play.stretches.sumOf { on ->
        listen.stretches.sumOf { (minOf(on.last, it.last + apartMs) - maxOf(on.first, it.first - apartMs)).coerceAtLeast(0L) }
    }

    private fun at(time: Long): String = "%.1f s".format((time - 1_000_000L) / 1000f)
}
