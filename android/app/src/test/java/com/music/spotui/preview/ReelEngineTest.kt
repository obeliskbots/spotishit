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

package com.music.spotui.preview

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Random
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the ranker of the Previews feed: what it offers, how it learns and when it explores. */
class ReelEngineTest {

    private val start = 1_765_000_000_000L
    private var now = start

    private fun engine(seed: Long = 7L, taste: ReelTaste = ReelTaste.None) =
        ReelEngine(Random(seed), taste, clock = { now }, zone = TimeZone.getTimeZone("UTC"))

    private fun id(prefix: Char, n: Int): String = prefix + n.toString().padStart(21, '0')

    private fun song(prefix: Char, n: Int, artist: String = "$prefix artist $n", title: String = "$prefix song $n", explicit: Boolean = false) =
        ReelItem(id(prefix, n), title, artist, "$prefix album $n", "", 180_000, explicit)

    private fun lane(engine: ReelEngine, key: String, songs: List<ReelItem>): ReelLane {
        val lane = engine.addLane(ReelLane(key, "label $key"))
        engine.offer(key, songs)
        return lane
    }

    private fun view(item: ReelItem, heardMs: Long, loops: Int = 0, liked: Boolean = false) =
        ReelView(item, heardMs, 30_000L, loops, liked)

    @Test
    fun neverOffersSeenLikedTurnedDownBannedOrExplicitSongsWhenExplicitIsOff() {
        val taste = object : ReelTaste {
            override fun banned(id: String) = id == id('a', 4)
            override fun explicitOk() = false
        }
        val e = engine(taste = taste)
        e.markSeen(id('a', 1))
        e.liked += id('a', 2)
        e.rejected += id('a', 3)
        val songs = (1..12).map { n -> song('a', n, explicit = n == 5) }
        lane(e, "l:${id('s', 1)}", songs)
        // Marked after the songs were offered: the lane drops it when it is met.
        e.markSeen(id('a', 6))
        val shown = generateSequence { e.next() }.map { it.id }.toList()
        val excluded = setOf(1, 2, 3, 4, 5, 6).map { id('a', it) }
        assertTrue(shown.none { it in excluded })
        assertEquals(6, shown.size)
    }

    @Test
    fun keepsTheSameArtistApartAndLimitsItInAWindow() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", (1..10).map { song('a', it, artist = "Same Artist") })
        lane(e, "l:${id('s', 2)}", (1..20).map { song('b', it) })
        lane(e, "l:${id('s', 3)}", (1..20).map { song('c', it) })
        val shown = (1..16).mapNotNull { e.next() }
        val positions = shown.indices.filter { shown[it].lead == "same artist" }
        assertTrue("at most two songs of one artist in the window: $positions", positions.size <= 2)
        positions.zipWithNext().forEach { (a, b) -> assertTrue(b - a > ReelEngine.ARTIST_COOLDOWN) }
    }

    @Test
    fun offersOnlyOneVersionOfASong() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", listOf(song('a', 1, artist = "Band", title = "Anthem"), song('a', 2, artist = "Band", title = "Anthem - Remastered 2011")))
        lane(e, "l:${id('s', 2)}", (1..10).map { song('b', it) })
        val shown = generateSequence { e.next() }.toList()
        assertEquals(1, shown.count { it.artist == "Band" })
    }

    @Test
    fun oneLaneDoesNotFillTheFeedOnItsOwn() {
        val e = engine()
        // The first lane's songs rank far higher, yet other lanes still get places.
        val strong = object : ReelTaste {
            override fun artistAffinity(artist: String) = if (artist.startsWith("a ")) 1.0 else 0.0
        }
        e.taste = strong
        lane(e, "d:dj", (1..30).map { song('a', it) })
        lane(e, "l:${id('s', 2)}", (1..30).map { song('b', it) })
        lane(e, "l:${id('s', 3)}", (1..30).map { song('c', it) })
        val lanes = (1..12).mapNotNull { e.next() }.map { it.lane }
        var run = 1
        lanes.zipWithNext().forEach { (a, b) ->
            run = if (a == b) run + 1 else 1
            assertTrue("run of $run from $b in $lanes", run <= ReelEngine.LANE_RUN)
        }
    }

    @Test
    fun learnsToPreferTheLaneTheListenerEngagesWith() {
        val e = engine(seed = 11L)
        val skipped = "l:${id('s', 1)}"
        val loved = "l:${id('s', 2)}"
        val neutral = "l:${id('s', 3)}"
        lane(e, skipped, (1..200).map { song('a', it) })
        lane(e, loved, (1..200).map { song('b', it) })
        lane(e, neutral, (1..200).map { song('c', it) })
        fun react(item: ReelItem) = when (item.lane) {
            skipped -> e.record(view(item, 400))
            loved -> e.record(view(item, 30_000, loops = 1))
            else -> e.record(view(item, 9_000))
        }
        repeat(30) { react(e.next()!!) }
        val later = (1..20).map { e.next()!!.also(::react).lane }
        val lovedCount = later.count { it == loved }
        val skippedCount = later.count { it == skipped }
        assertTrue("loved $lovedCount, skipped $skippedCount in $later", lovedCount >= 9 && skippedCount <= 3)
        val skippedSong = song('a', 999).copy(lane = skipped)
        val lovedSong = song('b', 999).copy(lane = loved)
        assertTrue(e.predict(lovedSong) > e.predict(skippedSong))
    }

    @Test
    fun aLikedArtistComesBackSoonerThanOthers() {
        val e = engine()
        val liked = song('a', 1, artist = "Favourite").copy(lane = "l:${id('s', 1)}")
        lane(e, "l:${id('s', 1)}", listOf(liked) + (2..20).map { song('a', it) })
        lane(e, "l:${id('s', 2)}", (1..20).map { song('b', it) } + listOf(song('b', 50, artist = "Favourite", title = "Another one")))
        val before = e.predict(song('b', 50, artist = "Favourite", title = "Another one").copy(lane = "l:${id('s', 2)}"))
        e.like(liked)
        e.record(view(liked, 12_000, liked = true))
        val after = e.predict(song('b', 50, artist = "Favourite", title = "Another one").copy(lane = "l:${id('s', 2)}"))
        assertTrue("$before -> $after", after > before + 0.1)
    }

    @Test
    fun theSameSeedGivesTheSameFeed() {
        fun build(): List<String> {
            now = start
            val e = engine(seed = 42L)
            lane(e, "l:${id('s', 1)}", (1..30).map { song('a', it) })
            lane(e, "o:${id('s', 2)}", (1..30).map { song('b', it) })
            lane(e, "g:pop", (1..30).map { song('c', it) })
            return (1..15).mapNotNull { e.next()?.also { item -> e.record(view(item, if (item.lane == "g:pop") 500 else 20_000)) }?.id }
        }
        assertEquals(build(), build())
    }

    @Test
    fun fastSkipsInARowStartAnExplorationThatTakesTheNextSongs() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", (1..40).map { song('a', it) })
        var reason: ExploreReason? = null
        var views = 0
        while (reason == null && views < 10) {
            reason = e.record(view(e.next()!!, 300)).explore
            views++
        }
        assertEquals(ExploreReason.FAST_SKIPS, reason)
        assertEquals(3, views)
        val genre = e.chooseGenre()
        val key = "g:${genre.key}"
        e.addLane(ReelLane(key, "picks", genre.key))
        e.offer(key, (1..10).map { song('g', it) })
        e.explore(genre, key, reason!!)
        val next = (1..ReelEngine.EXPLORE_RUN).map { e.next()!! }
        assertTrue(next.all { it.lane == key })
        assertNull(e.exploring)
        assertNotEquals(key, e.next()!!.lane)
    }

    @Test
    fun anExplorationKeepsItsPlacesWhenTheSongsAfterTheNextAreChosenAgain() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", (1..40).map { song('a', it) })
        lane(e, "o:${id('s', 2)}", (1..40).map { song('b', it) })
        repeat(2) { e.next() }
        val genre = ReelGenre.byKey("jazz")!!
        e.addLane(ReelLane("g:jazz", "Jazz picks", "jazz"))
        e.offer("g:jazz", (1..10).map { song('j', it) })
        e.explore(genre, "g:jazz", ExploreReason.NO_LIKES)
        repeat(5) { e.next() }
        assertNull(e.exploring)
        assertEquals(listOf("g:jazz", "g:jazz", "g:jazz"), e.items.drop(2).take(3).map { it.lane })
        // A new lane arrives and the songs after the next are chosen again: the genre's songs
        // that were taken back are chosen again first, so the exploration is not lost.
        lane(e, "f:${id('s', 3)}", (1..40).map { song('c', it) })
        e.takeBackFrom(3)
        val left = e.exploring?.left ?: 0
        assertTrue("left $left", left >= 2)
        val again = (1..left).map { e.next()!!.lane }
        assertTrue("$again", again.all { it == "g:jazz" })
        assertNull(e.exploring)
    }

    @Test
    fun anExplorationEndsWhenItsLaneHasNoSongsLeft() {
        val e = engine()
        e.addLane(ReelLane("g:jazz", "Jazz picks", "jazz"))
        e.offer("g:jazz", listOf(song('j', 1)))
        e.addLane(ReelLane("g:pop", "Pop picks", "pop"))
        e.offer("g:pop", (1..4).map { song('p', it) })
        e.explore(ReelGenre.ALL.first { it.key == "jazz" }, "g:jazz", ExploreReason.NO_LIKES)

        assertEquals("g:jazz", e.next()?.lane)
        assertNotNull(e.exploring)
        assertEquals("g:pop", e.next()?.lane)
        assertNull(e.exploring)
    }

    @Test
    fun theNextGenreAvoidsGenresJustExploredOrShown() {
        val e = engine()
        val explored = mutableListOf<String>()
        repeat(4) {
            val genre = e.chooseGenre()
            assertFalse("${genre.key} repeated in $explored", genre.key in explored)
            explored += genre.key
            e.explore(genre, "g:${genre.key}", ExploreReason.NO_LIKES, count = 0)
        }
        val pop = "g:pop"
        e.addLane(ReelLane(pop, "Pop picks", "pop"))
        e.offer(pop, (1..3).map { song('p', it) })
        e.next()
        repeat(20) { assertNotEquals("pop", e.chooseGenre().key) }
    }

    @Test
    fun takenBackSongsReturnToTheirLanes() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", (1..10).map { song('a', it) })
        lane(e, "l:${id('s', 2)}", (1..10).map { song('b', it) })
        repeat(6) { e.next() }
        val tail = e.items.drop(2).map { it.id }.toSet()
        assertEquals(4, e.takeBackFrom(2))
        assertEquals(2, e.items.size)
        val again = generateSequence { e.next() }.map { it.id }.toSet()
        assertTrue(again.containsAll(tail))
    }

    @Test
    fun likesCountTowardsTheGoalAndCompleteIt() {
        val e = engine()
        val songs = (1..5).map { song('a', it).copy(lane = "l:${id('s', 1)}") }
        val completed = songs.map { e.like(it) }
        assertEquals(listOf(false, false, false, false, true), completed)
        assertEquals(1, e.goals.level)
        assertEquals(8, e.goals.target)
        assertEquals(5, e.goals.total)
        assertEquals(songs.map { it.id }, e.likedSeeds.map { it.id })
        e.unlike(songs[4])
        assertEquals(4, e.goals.total)
    }

    @Test
    fun whatWasLearnedSurvivesARestart() {
        val e = engine()
        lane(e, "l:${id('s', 1)}", (1..20).map { song('a', it) })
        lane(e, "o:${id('s', 2)}", (1..20).map { song('b', it) })
        repeat(8) {
            e.next()!!.also {
                e.markSeen(it.id)
                e.record(view(it, if (it.lane.startsWith("l")) 400 else 30_000, loops = 1))
            }
        }
        e.like(e.items.last())
        e.hintShown = true
        val probe = song('b', 77).copy(lane = "o:${id('s', 2)}")
        val snapshot = ReelStore.snapshot(e, current = 5, now = now)

        val restored = engine(seed = 99L)
        val saved = ReelStore.Saved(
            org.json.JSONObject(snapshot.state),
            snapshot.model,
            snapshot.seen.lines(),
            org.json.JSONObject(snapshot.queue),
        )
        val resume = ReelStore.restore(restored, saved, now + 60_000L)
        assertEquals(e.items.drop(5).map { it.id }, resume.map { it.id })
        assertTrue(restored.hintShown)
        assertEquals(e.goals.total, restored.goals.total)
        assertEquals(e.likedSeeds.map { it.id }, restored.likedSeeds.map { it.id })
        e.items.forEach { assertTrue(restored.wasSeen(it.id)) }
        assertEquals(e.model.predict(e.features(probe)), restored.model.predict(restored.features(probe)), 1e-4)
        // A queue older than a day is not resumed.
        assertTrue(ReelStore.restore(engine(), saved, now + 2 * 86_400_000L).isEmpty())
        // Nor is one that was saved while the device had a later date.
        assertTrue(ReelStore.restore(engine(), saved, now - 2 * 86_400_000L).isEmpty())
    }

    @Test
    fun theRegressionLearnsAndRoundTrips() {
        val model = FtrlModel()
        val good = FtrlModel.Features().add("a:good").add("bias")
        val bad = FtrlModel.Features().add("a:bad").add("bias")
        repeat(40) {
            model.update(good, 0.95)
            model.update(bad, 0.02)
        }
        assertTrue(model.predict(good) > 0.75)
        assertTrue(model.predict(bad) < 0.25)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { model.write(it) }
        val copy = FtrlModel()
        assertTrue(DataInputStream(bytes.toByteArray().inputStream()).use { copy.read(it) })
        assertEquals(model.predict(good), copy.predict(good), 1e-6)
        assertFalse(FtrlModel().read(DataInputStream(byteArrayOf(1, 2, 3, 4).inputStream())))
    }

    @Test
    fun banditArmsFollowRewardsAndForgetSlowly() {
        val arms = BetaArms(capacity = 8, discount = 0.9)
        arms.ensure("good", 1.0, 1.0)
        arms.ensure("bad", 1.0, 1.0)
        repeat(20) {
            arms.reward("good", 1.0)
            arms.reward("bad", 0.0)
        }
        assertTrue(arms.mean("good") > 0.8)
        assertTrue(arms.mean("bad") < 0.2)
        val random = Random(3)
        val draws = (1..200).count { arms.sample("good", random) > arms.sample("bad", random) }
        assertTrue(draws > 190)
        // Rewards to one arm pull the others back towards their prior.
        repeat(40) { arms.reward("good", 1.0) }
        assertTrue(arms.mean("bad") > 0.3)
        assertNotNull(arms.toJson())
    }

    @Test
    fun betaSamplesHaveTheRightMean() {
        val random = Random(5)
        val mean = (1..4000).sumOf { BetaArms.betaSample(2.0, 6.0, random) } / 4000
        assertEquals(0.25, mean, 0.02)
        val small = (1..4000).sumOf { BetaArms.betaSample(0.5, 0.5, random) } / 4000
        assertEquals(0.5, small, 0.03)
    }
}
