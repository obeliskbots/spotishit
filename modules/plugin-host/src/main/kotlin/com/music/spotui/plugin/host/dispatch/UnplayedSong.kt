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

package com.music.spotui.plugin.host.dispatch

/**
 * What the starts of the song tapped last came to, as long as it has not been heard: the sources
 * that could not play it, and those that were still working when a start was given up. The next
 * start of the same song goes on with the other sources before it asks these again, so that a
 * source that refuses or hangs does not use up the time of every attempt.
 *
 * Any thread may use it. A source that answers late, for a song tapped before, is ignored.
 */
internal class UnplayedSong(private val nowMs: () -> Long = ::monotonicMs) {
    private var song = ""
    private var startedMs = 0L
    private var gaveUp = false

    /** Sources that were asked and have not failed. */
    private val working = HashSet<String>()
    private val failed = HashSet<String>()

    /** How many starts were given up while the source was still working. */
    private val cutOff = HashMap<String, Int>()

    /**
     * Notes a start of [song] in which the sources [leftOut] are not asked. Returns the place of the
     * sources that are asked after all others because of the starts before it: [AFTER_NEW] or
     * [AT_THE_END]. Every other source keeps its place in the order.
     */
    @Synchronized
    fun begin(song: String, leftOut: Set<String>): Map<String, Int> {
        if (song != this.song || nowMs() - startedMs > KEPT_MS) forget()
        this.song = song
        startedMs = nowMs()
        failed += leftOut
        if (!gaveUp) return emptyMap()
        return cutOff.mapValues { if (it.value > 1) AT_THE_END else AFTER_NEW } + failed.associateWith { AT_THE_END }
    }

    @Synchronized
    fun asked(song: String, source: String) {
        if (song == this.song) working += source
    }

    @Synchronized
    fun failed(song: String, source: String) {
        if (song != this.song) return
        working -= source
        failed += source
    }

    /** Notes that the song did not start in time, or that no source could play it. */
    @Synchronized
    fun giveUp() {
        gaveUp = true
        for (source in working) cutOff.merge(source, 1, Int::plus)
        working.clear()
    }

    /** Begins anew: the song is heard, or another connection may change what the sources answer. */
    @Synchronized
    fun forget() {
        song = ""
        gaveUp = false
        working.clear()
        failed.clear()
        cutOff.clear()
    }

    companion object {
        /** After the sources that were not asked yet: a start ended while the source was working. */
        const val AFTER_NEW = 1

        /** After all others: the source could not play the song, or hung in more than one start. */
        const val AT_THE_END = 2

        /** Longer than the longest wait between two automatic attempts. */
        private const val KEPT_MS = 10 * 60_000L
    }
}
