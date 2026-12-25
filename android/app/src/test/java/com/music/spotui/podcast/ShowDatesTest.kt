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

package com.music.spotui.podcast

import android.app.Application
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.screens.LibrarySortOrder
import com.music.spotui.ui.screens.sortedShows
import java.time.Instant
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks where the dates behind the Library's order "Recently updated" come from and how rarely they are asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShowDatesTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val feedDefault = ShowDates.feedSource
    private val showDefault = ShowDates.showSource
    private var feed: Result<List<SpotifyEpisodeDetails>> = Result.success(emptyList())
    private var newest = mapOf<String, String>()
    private var feedReads = 0
    private val alone = Collections.synchronizedList(mutableListOf<String>())
    private var now = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()

    private fun show(id: String, publisher: String = "") = ShowInfo(id, "Show $id", publisher, "", "", true)

    private fun episode(showId: String, date: String) = SpotifyEpisodeDetails(id = "e-$showId-$date", name = "", showId = showId, releaseDate = date)

    @Suppress("UNCHECKED_CAST")
    private fun follow(vararg ids: String) {
        val field = Podcasts::class.java.getDeclaredField("_followed").apply { isAccessible = true }
        (field.get(null) as MutableStateFlow<List<ShowInfo>?>).value = ids.map { show(it) }
    }

    private fun refresh() = runBlocking { ShowDates.refresh(app) }

    private fun order(): String =
        sortedShows(Podcasts.followed.value.orEmpty(), LibrarySortOrder.UPDATED, ShowDates.latest.value).joinToString("") { it.id }

    @Before
    fun setUp() {
        ShowDates.forgetForTests()
        ShowDates.clock = { now }
        ShowDates.signedIn = { true }
        ShowDates.feedSource = { feedReads++; feed }
        ShowDates.showSource = { id -> alone += id; Result.success(listOfNotNull(newest[id]?.let { episode(id, it) })) }
    }

    @After
    fun tearDown() {
        ShowDates.forgetForTests()
        ShowDates.clock = System::currentTimeMillis
        ShowDates.signedIn = { SpotifyTokenProvider.ensureToken(it) }
        ShowDates.feedSource = feedDefault
        ShowDates.showSource = showDefault
        Podcasts.forgetAccount(null)
    }

    @Test
    fun podcastsAreOrderedByTheirLatestEpisode() {
        follow("a", "b", "c", "d")
        feed = Result.success(listOf(episode("c", "2026-12-20T08:00:00Z"), episode("b", "2026-12-18T08:00:00Z"), episode("c", "2026-12-13T08:00:00Z")))
        newest = mapOf("a" to "2026-11-02T08:00:00Z")
        refresh()
        assertEquals("cbad", order())
        assertEquals("only those the feed does not name", setOf("a", "d"), alone.toSet())
    }

    @Test
    fun aLaterVisitAsksTheFeedAloneAndOnlyAfterFiveMinutes() {
        follow("a", "b")
        feed = Result.success(listOf(episode("b", "2026-12-18T08:00:00Z")))
        newest = mapOf("a" to "2026-11-02T08:00:00Z")
        refresh()
        alone.clear()
        now += 60_000L
        refresh()
        assertEquals(1, feedReads)
        now += 24 * 3_600_000L
        feed = Result.success(listOf(episode("a", "2026-12-21T08:00:00Z"), episode("b", "2026-12-18T08:00:00Z")))
        refresh()
        assertEquals("ab", order())
        assertEquals(2, feedReads)
        assertEquals("no podcast is asked for by itself", emptyList<String>(), alone)
    }

    @Test
    fun theDatesAreKeptOverARestart() {
        follow("a", "b")
        feed = Result.success(listOf(episode("b", "2026-12-18T08:00:00Z")))
        newest = mapOf("a" to "2026-12-19T08:00:00Z")
        refresh()
        ShowDates.forgetForTests()
        alone.clear()
        ShowDates.load(app)
        assertEquals("ab", order())
        refresh()
        assertEquals(emptyList<String>(), alone)
    }

    @Test
    fun aDateFromBeforeTheClockWasSetBackIsReadAgain() {
        follow("a")
        val right = now
        now += 3 * 365 * 24 * 3_600_000L
        newest = mapOf("a" to "2026-12-01T08:00:00Z")
        refresh()
        now = right
        newest = mapOf("a" to "2026-12-19T08:00:00Z")
        refresh()
        assertEquals("the feed is asked", 2, feedReads)
        assertEquals("and a podcast that is not in it", 2, alone.size)
        assertEquals(Instant.parse("2026-12-19T08:00:00Z").toEpochMilli(), ShowDates.latest.value["a"])
    }

    @Test
    fun aPodcastTheFeedNoLongerCoversIsAskedForAgain() {
        follow("a", "b")
        feed = Result.success(listOf(episode("b", "2026-12-18T08:00:00Z")))
        newest = mapOf("a" to "2026-11-02T08:00:00Z")
        refresh()
        alone.clear()
        // Two months later the feed holds only the last days; "a" had an episode before them.
        now = Instant.parse("2027-02-20T12:00:00Z").toEpochMilli()
        feed = Result.success(listOf(episode("b", "2027-02-20T08:00:00Z"), episode("b", "2027-02-18T08:00:00Z")))
        newest = mapOf("a" to "2027-02-01T08:00:00Z")
        refresh()
        assertEquals(listOf("a"), alone.toList())
        assertEquals(Instant.parse("2027-02-01T08:00:00Z").toEpochMilli(), ShowDates.latest.value["a"])
    }

    @Test
    fun withoutAnAnswerOfTheFeedTheDatesStandForADay() {
        follow("a")
        newest = mapOf("a" to "2026-11-02T08:00:00Z")
        refresh()
        alone.clear()
        feed = Result.failure(java.io.IOException("offline"))
        now += 3_600_000L
        refresh()
        assertEquals(emptyList<String>(), alone.toList())
        now += 24 * 3_600_000L
        refresh()
        assertEquals(listOf("a"), alone.toList())
    }

    @Test
    fun aVisitThatEndsBeforeTheAnswerDoesNotCount() {
        follow("a")
        for (stopped in listOf("feed", "show")) {
            ShowDates.feedSource = { feedReads++; if (stopped == "feed") throw CancellationException() else feed }
            ShowDates.showSource = { throw CancellationException() }
            runCatching { refresh() }
        }
        assertEquals("the feed is asked again", 2, feedReads)
        newest = mapOf("a" to "2026-12-19T08:00:00Z")
        ShowDates.showSource = { id -> alone += id; Result.success(listOf(episode(id, newest.getValue(id)))) }
        refresh()
        assertEquals("and so is the podcast", listOf("a"), alone.toList())
    }

    @Test
    fun theFirstPageOfAShowGivesItsDate() {
        follow("a", "b")
        val song = SongsModel(1, "", "", "", "", "episode:x")
        ShowDates.note(app, "a", listOf("2026-12-01T00:00:00Z", "2026-12-05T00:00:00Z").map {
            EpisodeInfo("x", "", "", 0L, it, "", "a", "", false, true, song)
        })
        ShowDates.note(app, "z", emptyList())
        assertEquals(mapOf("a" to Instant.parse("2026-12-05T00:00:00Z").toEpochMilli()), ShowDates.latest.value)
    }

    @Test
    fun theOtherOrdersOfPodcasts() {
        val shows = listOf(show("b", "Zeta"), show("c", "alpha"), show("a", "Alpha"))
        fun ids(order: LibrarySortOrder) = sortedShows(shows, order, emptyMap()).joinToString("") { it.id }
        assertEquals("bca", ids(LibrarySortOrder.RECENTS))
        assertEquals("abc", ids(LibrarySortOrder.ALPHABETICAL))
        assertEquals("acb", ids(LibrarySortOrder.CREATOR))
        assertEquals("without dates the order stays", "bca", ids(LibrarySortOrder.UPDATED))
    }
}
