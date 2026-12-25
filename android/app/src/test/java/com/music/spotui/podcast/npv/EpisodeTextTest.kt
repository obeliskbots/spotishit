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

package com.music.spotui.podcast.npv

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Checks which parts of an episode description can be tapped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EpisodeTextTest {
    private val hour = 3_600_000L

    private fun EpisodeText.shown(mark: EpisodeText.Mark) = text.substring(mark.start, mark.end)

    @Test
    fun linksOfTheHtmlKeepTheirPlaceInTheText() {
        val about = EpisodeText.of("""<p>Read <a href="https://example.com/a?b=1&amp;c=2" rel="nofollow">the notes</a> &amp; more.</p><p>Bye</p>""", hour)
        assertEquals("Read the notes & more.\n\nBye", about.text)
        val link = about.marks.single() as EpisodeText.Link
        assertEquals("the notes", about.shown(link))
        assertEquals("https://example.com/a?b=1&c=2", link.address)
    }

    @Test
    fun plainAddressesBecomeLinksWithoutTheirPunctuation() {
        val about = EpisodeText.of("See https://example.com/x). Or www.example.org, today", hour)
        assertEquals(listOf("https://example.com/x", "www.example.org"), about.marks.map { about.shown(it) })
        assertEquals("https://www.example.org", (about.marks[1] as EpisodeText.Link).address)
    }

    @Test
    fun timesOfATopicListArePlaces() {
        val about = EpisodeText.of("Topics:\n00:00 Intro\n(12:34) Guest\n- 1:02:03 Questions\nGoodbye 58:00\n[45:10] News", 2 * hour)
        assertEquals(
            listOf(0L, 754_000L, 3_723_000L, 3_480_000L, 2_710_000L),
            about.marks.map { (it as EpisodeText.Time).ms },
        )
    }

    @Test
    fun timesInsideASentenceStayText() {
        assertTrue(EpisodeText.of("We are live at 10:30 every day.\n9:00 am in New York", 20 * hour).marks.isEmpty())
    }

    @Test
    fun timesPastTheEndStayText() {
        assertTrue(EpisodeText.of("(1:30:00) After the show", hour).marks.isEmpty())
        assertEquals(1, EpisodeText.of("(1:30:00) Unknown length", 0L).marks.size)
    }

    @Test
    fun aLinkThatReadsAsATimeLeadsToThatMoment() {
        val about = EpisodeText.of("""<p><a href="https://example.com/watch?t=65">(01:05)</a> Start</p>""", hour)
        assertEquals(65_000L, (about.marks.single() as EpisodeText.Time).ms)
    }

    @Test
    fun aTimeInsideAnAddressIsPartOfTheLink() {
        val about = EpisodeText.of("https://example.com/12:34", hour)
        assertTrue(about.marks.single() is EpisodeText.Link)
    }
}
