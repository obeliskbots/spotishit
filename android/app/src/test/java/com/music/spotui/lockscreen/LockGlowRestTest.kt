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

package com.music.spotui.lockscreen

import android.app.Application
import android.graphics.Typeface
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks how long the lock screen glow may wait before it draws the words again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LockGlowRestTest {
    private fun words(vararg times: Pair<Long, Long>) =
        Array(times.size) { longArrayOf(it * 5L, it * 5L + 4L, times[it].first, times[it].second) }

    private fun lyrics(vararg lines: LockGlowLyrics.Line) =
        LockGlowLyrics(1f, Typeface.DEFAULT).apply { setLines("song", lines.toList()) }

    private val timed = lyrics(
        LockGlowLyrics.Line(1_000L, 3_000L, "aaaa bbbb", words(1_000L to 1_500L, 2_000L to 3_000L)),
        LockGlowLyrics.Line(4_000L, 6_000L, "cccc", words(4_000L to 6_000L)),
    )

    @Test
    fun aWordThatIsSungNeedsEveryFrame() {
        assertEquals(0L, timed.restAfter(1_000L))
        assertEquals(0L, timed.restAfter(2_999L))
    }

    @Test
    fun betweenWordsTheTextRestsUntilTheNextWord() {
        assertEquals(500L, timed.restAfter(1_500L))
    }

    @Test
    fun afterTheLastWordTheTextRestsUntilTheNextLineArrives() {
        // The next line arrives 140 ms before it is sung.
        assertEquals(560L, timed.restAfter(3_300L))
    }

    @Test
    fun theLastLineRestsUntilItLeaves() {
        assertEquals(2_360L, timed.restAfter(6_000L))
        assertEquals(LockGlowLyrics.RESTS, timed.restAfter(20_000L))
    }

    @Test
    fun aLineWithoutWordTimesRestsUntilTheNextOne() {
        val plain = lyrics(
            LockGlowLyrics.Line(0L, 3_000L, "one two", null),
            LockGlowLyrics.Line(3_500L, 5_000L, "three", null),
        )
        assertEquals(1_360L, plain.restAfter(2_000L))
    }
}
