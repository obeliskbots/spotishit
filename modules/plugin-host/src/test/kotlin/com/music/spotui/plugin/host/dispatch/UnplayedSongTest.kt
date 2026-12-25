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

import com.music.spotui.plugin.host.dispatch.UnplayedSong.Companion.AFTER_NEW
import com.music.spotui.plugin.host.dispatch.UnplayedSong.Companion.AT_THE_END
import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies in which order a song that did not start is looked for the next time. */
class UnplayedSongTest {
    private var nowMs = 0L
    private val unplayed = UnplayedSong { nowMs }

    private fun begin(song: String = "a", leftOut: Set<String> = emptySet()) = unplayed.begin(song, leftOut)

    @Test
    fun aSourceCutOffComesAfterTheNewOnesAndAFailedOneLast() {
        assertEquals(emptyMap<String, Int>(), begin())
        unplayed.asked("a", "failed")
        unplayed.failed("a", "failed")
        unplayed.asked("a", "slow")
        unplayed.giveUp()
        assertEquals(mapOf("slow" to AFTER_NEW, "failed" to AT_THE_END), begin())
    }

    @Test
    fun aSourceThatIsCutOffAgainNoLongerComesBeforeTheFailedOnes() {
        begin()
        unplayed.failed("a", "failed")
        repeat(2) {
            unplayed.asked("a", "slow")
            unplayed.giveUp()
        }
        assertEquals(mapOf("slow" to AT_THE_END, "failed" to AT_THE_END), begin())
    }

    @Test
    fun aSecondTapThatEndsAStartEarlyChangesNothing() {
        begin()
        unplayed.asked("a", "slow")
        unplayed.failed("a", "failed")
        assertEquals(emptyMap<String, Int>(), begin())
    }

    @Test
    fun theSourcesLeftOutBecauseTheirStreamFailedComeLast() {
        begin()
        begin(leftOut = setOf("broken"))
        unplayed.asked("a", "slow")
        unplayed.giveUp()
        assertEquals(mapOf("slow" to AFTER_NEW, "broken" to AT_THE_END), begin())
    }

    @Test
    fun anotherSongTheSoundOrALongTimeBeginsAnew() {
        fun fail() {
            begin()
            unplayed.failed("a", "failed")
            unplayed.failed("before", "other")
            unplayed.giveUp()
        }
        fail()
        assertEquals(mapOf("failed" to AT_THE_END), begin())
        assertEquals(emptyMap<String, Int>(), begin("b"))
        assertEquals(emptyMap<String, Int>(), begin("a"))
        fail()
        unplayed.forget()
        assertEquals(emptyMap<String, Int>(), begin())
        fail()
        nowMs += 11 * 60_000L
        assertEquals(emptyMap<String, Int>(), begin())
    }
}
