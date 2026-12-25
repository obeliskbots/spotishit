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
package com.music.spotui.releases

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which releases are announced, the artist rotation and the stored baseline format. */
class NewReleasesTest {

    private val today = LocalDate.of(2026, 12, 10)

    private fun release(id: String, date: String, type: String = "album") =
        Release(id, "Name $id", type, date, "", "artist", "Artist")

    @Test
    fun theFeedAnnouncesUnseenReleasesFromTheLastWeek() {
        val feed = listOf(
            release("today", "2026-12-10"),
            release("five", "2026-12-05T00:00:00Z"),
            release("old", "2026-11-20"),
            release("seen", "2026-12-09"),
            release("future", "2026-12-12"),
            release("year", "2026"),
        )
        val found = NewReleases.feedReleases(feed, setOf("seen"), today, firstCheck = false)
        assertEquals(listOf("today", "five"), found.map { it.id })
    }

    @Test
    fun theFirstFeedCheckAnnouncesOnlyTodayAndYesterday() {
        val feed = listOf(release("today", "2026-12-10"), release("yesterday", "2026-12-09"), release("five", "2026-12-05"))
        val found = NewReleases.feedReleases(feed, emptySet(), today, firstCheck = true)
        assertEquals(listOf("today", "yesterday"), found.map { it.id })
    }

    @Test
    fun firstCheckOfAnArtistOnlyRecords() {
        val found = NewReleases.newReleases(null, listOf(release("a", "2026-12-09")), today)
        assertTrue(found.isEmpty())
    }

    @Test
    fun unseenRecentReleaseIsAnnounced() {
        val found = NewReleases.newReleases(setOf("old"), listOf(release("old", "2026-01-01"), release("new", "2026-12-05")), today)
        assertEquals(listOf("new"), found.map { it.id })
    }

    @Test
    fun knownReleaseIsNotAnnouncedAgain() {
        val found = NewReleases.newReleases(setOf("new"), listOf(release("new", "2026-12-09")), today)
        assertTrue(found.isEmpty())
    }

    @Test
    fun oldOrFutureOrVagueDatesAreSkipped() {
        val releases = listOf(
            release("old", "2026-11-01"),
            release("future", "2026-12-20"),
            release("year", "2026"),
            release("edge", "2026-11-19"),
            release("today", "2026-12-10"),
        )
        val found = NewReleases.newReleases(emptySet(), releases, today)
        assertEquals(listOf("edge", "today"), found.map { it.id })
    }

    @Test
    fun aReleaseDatedTomorrowIsAnnouncedOnItsDay() {
        val feed = listOf(release("tomorrow", "2026-12-11"), release("today", "2026-12-10"))
        val seen = NewReleases.out(feed, today).map { it.id }.toSet()
        assertEquals(setOf("today"), seen)
        val found = NewReleases.feedReleases(feed, seen, today.plusDays(1), firstCheck = false)
        assertEquals(listOf("tomorrow"), found.map { it.id })
    }

    @Test
    fun dateParsing() {
        assertEquals(LocalDate.of(2026, 3, 4), NewReleases.parseDate("2026-03-04"))
        assertNull(NewReleases.parseDate("2026"))
        assertNull(NewReleases.parseDate("2026-03"))
        assertNull(NewReleases.parseDate("not-a-date"))
    }

    @Test
    fun rotationWrapsAroundAndNeverRepeats() {
        val artists = (0 until 5).map { FollowedArtist("id$it", "A$it") }
        assertEquals(listOf("id3", "id4", "id0"), NewReleases.rotation(artists, 3, 3).map { it.id })
        assertEquals(5, NewReleases.rotation(artists, 1, 30).size)
        assertEquals(5, NewReleases.rotation(artists, 1, 30).map { it.id }.toSet().size)
        assertTrue(NewReleases.rotation(emptyList(), 0, 10).isEmpty())
    }

    @Test
    fun baselineRoundTrip() {
        val map = mapOf("artist1" to setOf("r1", "r2"), "artist2" to emptySet())
        val read = NewReleases.readBaseline(NewReleases.writeBaseline(map))
        assertEquals(map, read)
        assertTrue(NewReleases.readBaseline("not json").isEmpty())
        assertTrue(NewReleases.readBaseline(null).isEmpty())
    }

    @Test
    fun titleNamesTheKindOfRelease() {
        assertEquals("New single from Artist", NewReleases.title(release("s", "2026-12-09", "single")))
        assertEquals("New EP from Artist", NewReleases.title(release("e", "2026-12-09", "ep")))
        assertEquals("New album from Artist", NewReleases.title(release("a", "2026-12-09", "album")))
    }
}
