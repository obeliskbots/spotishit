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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionPrefetchSchedulerTest {

    private fun directCandidate(): ProviderCandidate.BuiltIn = ProviderCandidate.BuiltIn(
        provider = object : BuiltInProvider {
            override val providerId: String = ProviderDefaults.DIRECT_ID
            override val displayName: String = "Direct (built in)"
            override val capabilities: Set<ProviderCapability> = setOf(ProviderCapability.STREAM)
        },
    )

    private fun extCandidate(id: String, canPrefetch: Boolean = true): ProviderCandidate.External {
        val caps = PluginContract.Capability.CAP_MEDIA_STREAM or
            if (canPrefetch) PluginContract.Capability.CAP_PREFETCH else 0
        return ProviderCandidate.External(
            plugin = TestPluginFixtures.discoveredPlugin(id, capabilities = caps),
            cachedInfo = null,
            approvedCapabilities = caps,
        )
    }

    private fun track(id: String, quality: String = PluginContract.Quality.HIGH) = TrackDescriptor(
        spotishitTrackId = "spotify:track:$id",
        title = "Track $id",
        preferredQuality = quality,
    )

    @Test
    fun skipsBuiltInDirectAndRespectsProviderAndTrackBudgets() {
        val now = 10_000L
        val scheduler = ExtensionPrefetchScheduler(
            maxTracksPerOffer = 3,
            maxProvidersPerOffer = 2,
            maxVisibleProvidersPerOffer = 2,
            trackCooldownMs = 30_000L,
            maxDispatchesPerWindow = 10,
            windowMs = 60_000L,
            clockMs = { now },
        )
        val ordered = listOf(
            directCandidate(),
            extCandidate(ProviderDefaults.NOTEBURNER_ID),
            extCandidate(ProviderDefaults.YOUTUBE_ID),
            extCandidate("com.music.spotui.plugin.extra"),
        )
        val plan = scheduler.plan(
            tracks = listOf(track("1"), track("2"), track("3"), track("4"), track("1")),
            orderedCandidates = ordered,
            urgent = false,
        )
        assertNotNull(plan)
        assertEquals(
            listOf(ProviderDefaults.NOTEBURNER_ID, ProviderDefaults.YOUTUBE_ID),
            plan!!.providers.map { it.id },
        )
        assertEquals(listOf("spotify:track:1", "spotify:track:2", "spotify:track:3"), plan.tracks.map { it.spotishitTrackId })
    }

    @Test
    fun screenOffersWarmOnlyTheFirstExtensionWhileQueueOffersWarmTwo() {
        val scheduler = ExtensionPrefetchScheduler(clockMs = { 5_000L })
        val ordered = listOf(
            directCandidate(),
            extCandidate(ProviderDefaults.NOTEBURNER_ID),
            extCandidate(ProviderDefaults.YOUTUBE_ID),
        )
        val visible = scheduler.plan(listOf(track("v")), ordered, urgent = false)!!
        assertEquals(listOf(ProviderDefaults.NOTEBURNER_ID), visible.providers.map { it.id })
        val urgent = scheduler.plan(listOf(track("u")), ordered, urgent = true)!!
        assertEquals(
            listOf(ProviderDefaults.NOTEBURNER_ID, ProviderDefaults.YOUTUBE_ID),
            urgent.providers.map { it.id },
        )
    }

    @Test
    fun newestVisibleOfferSupersedesOlderOfferWhileUrgentStaysCurrent() {
        var now = 1_000L
        val scheduler = ExtensionPrefetchScheduler(clockMs = { now })
        val ordered = listOf(extCandidate(ProviderDefaults.MONOCHROME_ID))

        val urgent = scheduler.plan(listOf(track("next")), ordered, urgent = true)!!
        val visible1 = scheduler.plan(listOf(track("a")), ordered, urgent = false)!!
        assertTrue(scheduler.isCurrent(visible1))
        assertTrue(scheduler.isCurrent(urgent))

        now += 500L
        val visible2 = scheduler.plan(listOf(track("b")), ordered, urgent = false)!!
        assertFalse(scheduler.isCurrent(visible1))
        assertTrue(scheduler.isCurrent(visible2))
        assertTrue(scheduler.isCurrent(urgent))
    }

    @Test
    fun enforcesCooldownAndSlidingWindowBudgetWithoutStarvingUrgent() {
        var now = 5_000L
        val scheduler = ExtensionPrefetchScheduler(
            maxTracksPerOffer = 8,
            maxProvidersPerOffer = 1,
            trackCooldownMs = 30_000L,
            maxDispatchesPerWindow = 2,
            windowMs = 60_000L,
            clockMs = { now },
        )
        val ordered = listOf(extCandidate(ProviderDefaults.YOUTUBE_ID))

        val first = scheduler.plan(listOf(track("t1"), track("t2")), ordered, urgent = false)
        assertNotNull(first)
        assertNull(scheduler.plan(listOf(track("t1")), ordered, urgent = false))
        // Window full for non-urgent visible scroll.
        assertNull(scheduler.plan(listOf(track("t3")), ordered, urgent = false))

        // Urgent next-track still gets a 1-track slot.
        now += 5_000L
        val urgent = scheduler.plan(listOf(track("t1")), ordered, urgent = true)
        assertNotNull(urgent)
        assertEquals(listOf("spotify:track:t1"), urgent!!.tracks.map { it.spotishitTrackId })

        // After sliding window expires, new non-urgent tracks dispatch again.
        now += 61_000L
        assertNotNull(scheduler.plan(listOf(track("t3")), ordered, urgent = false))
    }

    @Test
    fun deduplicatesAcrossScreenSpecificQuerySuffixesUsingCanonicalTrackId() {
        val now = 20_000L
        val scheduler = ExtensionPrefetchScheduler(clockMs = { now })
        val ordered = listOf(extCandidate(ProviderDefaults.NOTEBURNER_ID))

        val playlistTrack = TrackDescriptor(
            spotishitTrackId = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1",
            spotifyTrackId = "4WMdoLdaXyKO8cPjt5T0D1",
            title = "hymn for the weekend - sped up + reverb",
            preferredQuality = PluginContract.Quality.HIGH,
        )
        val likedTrack = TrackDescriptor(
            spotishitTrackId = "spotify:track:4WMdoLdaXyKO8cPjt5T0D1|hymn for the weekend - sped up + reverb pearl",
            spotifyTrackId = "4WMdoLdaXyKO8cPjt5T0D1",
            title = "hymn for the weekend - sped up + reverb",
            preferredQuality = PluginContract.Quality.HIGH,
        )
        val first = scheduler.plan(listOf(playlistTrack, likedTrack), ordered, urgent = false)
        assertNotNull(first)
        assertEquals(1, first!!.tracks.size)
        assertNull(scheduler.plan(listOf(likedTrack), ordered, urgent = false))
    }
}
