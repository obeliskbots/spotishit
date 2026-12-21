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

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks how views become engagement, when the feed decides to explore, the goals and clip parsing. */
class ReelSignalsTest {

    private val item = ReelItem("4uLU6hMCjMI75M1A2tKUQC", "Song", "Artist", "Album", "", 200_000, false, "l:x")

    private fun view(heard: Long, loops: Int = 0, liked: Boolean = false, full: Boolean = false, rejected: Boolean = false) =
        ReelView(item, heard, 30_000L, loops, liked, full, rejected = rejected)

    @Test
    fun engagementOrdersWhatTheListenerDid() {
        val pace = SkipPace()
        val liked = Engagement.reward(view(3_000, liked = true), pace)
        val full = Engagement.reward(view(3_000, full = true), pace)
        val looped = Engagement.reward(view(32_000, loops = 1), pace)
        val whole = Engagement.reward(view(29_500), pace)
        val half = Engagement.reward(view(15_000), pace)
        val short = Engagement.reward(view(4_000), pace)
        val fast = Engagement.reward(view(600), pace)
        val rejected = Engagement.reward(view(20_000, rejected = true), pace)
        val order = listOf(liked, full, looped, whole, half, short, fast, rejected)
        assertEquals(order.sortedDescending(), order)
        assertTrue(looped >= 0.8)
        assertTrue(fast < 0.05)
        assertEquals(0.0, rejected, 0.0)
        assertTrue(Engagement.fast(view(600), pace))
        assertFalse(Engagement.fast(view(600, liked = true), pace))
    }

    @Test
    fun engagementIsJudgedAgainstTheListenersPace() {
        val quick = SkipPace(typicalMs = 3_000.0)
        val patient = SkipPace(typicalMs = 25_000.0)
        assertTrue(Engagement.reward(view(10_000), quick) > Engagement.reward(view(10_000), patient))
    }

    @Test
    fun aFastSkipDependsOnTheUsualPace() {
        val pace = SkipPace()
        assertTrue(pace.isFast(1_200))
        assertFalse(pace.isFast(1_600))
        // A listener who usually moves on within a second is not treated as skipping fast every time.
        repeat(40) { pace.record(1_000) }
        assertFalse(pace.isFast(1_000))
        assertTrue(pace.isFast(400))
    }

    @Test
    fun threeFastSkipsInARowAskToExplore() {
        val boredom = ReelBoredom()
        assertNull(boredom.record(0.02, fast = true))
        assertNull(boredom.record(0.02, fast = true))
        assertEquals(ExploreReason.FAST_SKIPS, boredom.record(0.02, fast = true))
        // After a move the feed waits a few songs before moving again.
        repeat(5) { assertNull(boredom.record(0.02, fast = true)) }
        assertEquals(ExploreReason.FAST_SKIPS, boredom.record(0.02, fast = true))
    }

    @Test
    fun aGoodSongOrASlowerSkipBreaksTheStreak() {
        val boredom = ReelBoredom()
        boredom.record(0.02, fast = true)
        boredom.record(0.02, fast = true)
        assertNull(boredom.record(0.9, fast = false))
        assertNull(boredom.record(0.02, fast = true))
        assertNull(boredom.record(0.02, fast = true))
        assertNull(boredom.record(0.2, fast = false))
        assertEquals(0, boredom.fastStreak)
        assertNull(boredom.record(0.02, fast = true, noClip = true))
    }

    @Test
    fun manySongsWithoutALikeAskToExplore() {
        val boredom = ReelBoredom()
        val reasons = (1..9).map { boredom.record(0.2, fast = false) }
        assertEquals(listOf<ExploreReason?>(null, null, null, null, null, null, null, null, ExploreReason.NO_LIKES), reasons)
        val listening = ReelBoredom()
        assertTrue((1..12).all { listening.record(0.5, fast = false) == null })
    }

    @Test
    fun goalsClimbAndStreaksCountDays() {
        val goals = ReelGoals()
        val day = 20_000L
        repeat(4) { assertFalse(goals.like(day)) }
        assertTrue(goals.like(day))
        assertEquals(8, goals.target)
        assertEquals(0, goals.progress)
        assertEquals(1, goals.streakDays)
        goals.like(day + 1)
        assertEquals(2, goals.streakDays)
        goals.like(day + 3)
        assertEquals(1, goals.streakDays)
        val restored = ReelGoals.from(goals.toJson(), day + 4)
        assertEquals(goals.total, restored.total)
        assertEquals(1, restored.streakDays)
        assertEquals(0, ReelGoals.from(goals.toJson(), day + 6).streakDays)
        assertEquals(15, ReelGoals.targetOf(40))
    }

    @Test
    fun readsTheClipColourAndYearFromAnEmbedPage() {
        val entity = JSONObject()
            .put("isPlayable", true)
            .put("audioPreview", JSONObject().put("url", "https://p.scdn.co/mp3-preview/abc123"))
            .put("visualIdentity", JSONObject().put("backgroundTintedBase", JSONObject().put("red", 120).put("green", 16).put("blue", 32)))
            .put("releaseDate", JSONObject().put("isoString", "2019-11-29T00:00:00Z"))
        val data = JSONObject().put("props", JSONObject().put("pageProps", JSONObject().put("state", JSONObject().put("data", JSONObject().put("entity", entity)))))
        val html = "<html><body><script id=\"__NEXT_DATA__\" type=\"application/json\">$data</script></body></html>"
        val clip = PreviewClips.parseEmbed(html)!!
        assertEquals("https://p.scdn.co/mp3-preview/abc123", clip.url)
        assertEquals(0xFF781020.toInt(), clip.color)
        assertEquals(2019, clip.year)
        assertEquals(PreviewClips.SPOTIFY, clip.source)
    }

    @Test
    fun anEmbedPageOfATrackThatCannotPlayGivesNoClip() {
        val entity = JSONObject().put("isPlayable", false).put("audioPreview", JSONObject().put("url", "https://p.scdn.co/mp3-preview/abc"))
        val data = JSONObject().put("props", JSONObject().put("pageProps", JSONObject().put("state", JSONObject().put("data", JSONObject().put("entity", entity)))))
        assertNull(PreviewClips.parseEmbed("<script id=\"__NEXT_DATA__\" type=\"application/json\">$data</script>"))
        assertNull(PreviewClips.parseEmbed("<html>nothing here</html>"))
        val loose = PreviewClips.parseEmbed("x \"audioPreview\":{\"url\":\"https://p.scdn.co/mp3-preview/f00d?cid=1\"} y")
        assertEquals("https://p.scdn.co/mp3-preview/f00d", loose?.url)
    }

    @Test
    fun itemsKnowTheirLeadArtistAndVersionlessTitle() {
        val a = ReelItem("4uLU6hMCjMI75M1A2tKUQC", "Anthem (feat. Guest) - Remastered", "Band & Friend", "", "", 0, false, "r:4uLU6hMCjMI75M1A2tKUQC")
        assertEquals("band", a.lead)
        assertEquals(listOf("band", "friend"), a.artists)
        assertEquals("anthem|band", a.titleKey)
        assertEquals(LaneKind.FEED_LIKE, a.kind)
        assertTrue(ReelItem.validId(a.id))
        assertFalse(ReelItem.validId("short"))
        val back = ReelEngine.itemFrom(ReelEngine.itemJson(a))
        assertEquals(a, back)
    }
}
