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
package com.music.spotui.cache

import com.music.spotui.update.NetworkBannerState
import com.music.spotui.update.NetworkNoticeStore
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host tests for the playback cache's scoring and eviction planning. */
class PlaybackCacheLogicTest {

    private val mb = 1024L * 1024L
    private val day = TimeUnit.DAYS.toMillis(1)

    @Test
    fun cachedExtensionAssetFindsPreferredOrCustomMediaKeys() {
        val prefix = PlaybackCache.extensionKey("com.music.spotui.plugin.youtube", "lossless", "spotify:track:abc", "")
        val preferred = PlaybackCache.externalAssetKey("com.music.spotui.plugin.youtube", "lossless", "abc")
        val customKey = "${prefix}yt:dQw4w9WgXcQ:HIGH"
        val keys = setOf(customKey)
        assertEquals(
            "yt:dQw4w9WgXcQ:HIGH",
            PlaybackCache.cachedExtensionAsset({ keys }, prefix, preferred) { it == customKey },
        )
        assertNull(PlaybackCache.cachedExtensionAsset({ keys }, prefix, preferred) { false })
        val preferredKey = prefix + preferred
        assertEquals(
            preferred,
            PlaybackCache.cachedExtensionAsset({ error("the preferred copy needs no list") }, prefix, preferred) { true },
        )
    }

    @Test
    fun playlistWarmupKeepsLargeListsWithinABoundedBudget() {
        val wifi = BackgroundBudget.Conditions(
            screenOn = true, unmetered = true, powerSave = false, dataSaver = false,
            charging = false, batteryPercent = 80,
        )
        assertEquals(64, PrefetchPlan.playlistIntroCount(wifi, 1_200, true, 5 * CacheSettings.GB))
        assertEquals(64, PrefetchPlan.playlistIntroCount(wifi, 1_200, true, 512 * mb))
        assertEquals(8, PrefetchPlan.playlistIntroCount(wifi, 1_200, false, 5 * CacheSettings.GB))
        assertEquals(64, PrefetchPlan.playlistIntroCount(wifi, 120, false, 5 * CacheSettings.GB))
        assertEquals(8, PrefetchPlan.playlistIntroCount(wifi.copy(unmetered = false), 1_200, true, 5 * CacheSettings.GB))
    }

    @Test
    fun offlineUnavailableTracksOnlyDimUncachedRemoteSongsWhileOffline() {
        val downloaded = com.music.spotui.data.entity.SongsModel(id = 1, title = "DL", album = "", singer = "A", coverUri = "", url = "spotify:track:1111111111111111111111", spotifyTrackId = "1111111111111111111111")
        val directCached = com.music.spotui.data.entity.SongsModel(id = 2, title = "Dir", album = "", singer = "A", coverUri = "", url = "spotify:track:2222222222222222222222", spotifyTrackId = "2222222222222222222222")
        val extCached = com.music.spotui.data.entity.SongsModel(id = 3, title = "Ext", album = "", singer = "A", coverUri = "", url = "spotify:track:3333333333333333333333", spotifyTrackId = "3333333333333333333333")
        val localFile = com.music.spotui.data.entity.SongsModel(id = 4, title = "Local", album = "", singer = "A", coverUri = "", url = "file:///music/a.mp3", spotifyTrackId = "")
        val uncached = com.music.spotui.data.entity.SongsModel(id = 5, title = "Remote", album = "", singer = "A", coverUri = "", url = "spotify:track:5555555555555555555555", spotifyTrackId = "5555555555555555555555")
        val all = listOf(downloaded, directCached, extCached, localFile, uncached)

        assertTrue(
            com.music.spotui.ui.components.offlineUnavailableTrackIds(
                offline = false,
                songs = all,
                downloadedIds = emptySet(),
                directCachedSongIds = emptySet(),
                directCachedSpotifyIds = emptySet(),
                completeExtensionSpotifyIds = emptySet(),
            ).isEmpty(),
        )
        assertEquals(
            setOf(5),
            com.music.spotui.ui.components.offlineUnavailableTrackIds(
                offline = true,
                songs = all,
                downloadedIds = setOf(1),
                directCachedSongIds = setOf(2),
                directCachedSpotifyIds = emptySet(),
                completeExtensionSpotifyIds = setOf("3333333333333333333333"),
            ),
        )
    }

    @Test
    fun deferredEarlyLookupCancelClosesResolvedStreamAndReturnsNull() {
        var closed = false
        val ready = java.util.concurrent.CountDownLatch(1)
        val factory = DeferredStreamDataSource.Factory(
            label = "test-track",
            resolver = {
                DeferredStreamDataSource.Resolved(
                    url = "",
                    contentLength = 1024L,
                    customDataSource = androidx.media3.datasource.PlaceholderDataSource.INSTANCE,
                    onClose = { closed = true },
                ).also { ready.countDown() }
            },
            expectedLength = 1024L,
            onLengthMismatch = {},
            lookAhead = true,
            startDelayMs = 0L,
        )
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        Thread.sleep(50)
        factory.cancel()
        assertTrue(closed)
    }

    @Test
    fun dataSaverFetchesOnlyTheStartOfTheNextSong() {
        val wifi = BackgroundBudget.Conditions(
            screenOn = true, unmetered = true, powerSave = false, dataSaver = false,
            charging = false, batteryPercent = 80,
        )
        val mobile = wifi.copy(unmetered = false)
        val saver = mobile.copy(dataSaver = true)
        val next = PredictiveCache.Tier.NEXT
        val queue = PredictiveCache.Tier.QUEUE
        assertTrue(PrefetchPlan.wantsWholeSong(true, queue, wifi, onMobileData = false))
        assertTrue(PrefetchPlan.wantsWholeSong(true, next, mobile, onMobileData = false))
        assertTrue(PrefetchPlan.wantsWholeSong(true, queue, mobile, onMobileData = true))
        assertFalse(PrefetchPlan.wantsWholeSong(true, queue, mobile, onMobileData = false))
        assertFalse(PrefetchPlan.wantsWholeSong(true, next, saver, onMobileData = true))
        assertFalse(PrefetchPlan.wantsWholeSong(false, next, wifi, onMobileData = true))
    }

    @Test
    fun WiFiWarmsMoreOfTheQueueWithinTheForegroundBudget() {
        val wifi = BackgroundBudget.Conditions(
            screenOn = true, unmetered = true, powerSave = false, dataSaver = false,
            charging = false, batteryPercent = 80,
        )
        assertEquals(if (com.music.spotui.BuildConfig.IS_TV) 5 else 9, PrefetchPlan.queueIntroCount(wifi))
        assertEquals(5, PrefetchPlan.queueIntroCount(wifi.copy(unmetered = false)))
        assertEquals(if (com.music.spotui.BuildConfig.IS_TV) 5 else 7, PrefetchPlan.queueIntroCount(wifi.copy(powerSave = true)))
        assertEquals(5, PrefetchPlan.queueIntroCount(wifi.copy(batteryPercent = 10)))
        assertEquals(5, PrefetchPlan.queueIntroCount(wifi.copy(dataSaver = true)))
        assertEquals(5, PrefetchPlan.queueIntroCount(wifi.copy(lowEnd = true)))
        assertEquals(5, PrefetchPlan.queueIntroCount(wifi.copy(screenOn = false)))
    }

    @Test
    fun lowEndScreenOffDefersLibraryPassEvenWhileChargingUnlessRemoteOrScreenOn() {
        val chargingLowEndOff = BackgroundBudget.Conditions(
            screenOn = false, unmetered = true, powerSave = false, dataSaver = false,
            charging = true, batteryPercent = 100, lowEnd = true,
        )
        assertFalse(PrefetchPlan.allowsLibraryPass(chargingLowEndOff))
        assertTrue(PrefetchPlan.allowsLibraryPass(chargingLowEndOff.copy(lowEnd = false)))
        assertTrue(PrefetchPlan.allowsLibraryPass(chargingLowEndOff.copy(screenOn = true)))
    }

    @Test
    fun largePlaylistWarmsTheMiddleBeforeFinishingTheTop() {
        val order = PrefetchPlan.playlistWarmOrder(1_980).toList()
        assertEquals((0..7).toList(), order.take(8))
        assertEquals((990..997).toList(), order.drop(8).take(8))
        assertEquals((0 until 1_980).toList(), order.sorted())
    }

    @Test
    fun likedIntroOutlastsOrdinaryCacheEntriesWithoutKeepingItsTail() {
        val resources = listOf(
            SmartCacheEvictor.Resource("liked", mb, 20 * mb, 0.0, keepIntro = true),
            SmartCacheEvictor.Resource("ordinary", mb, 0L, 8.0),
        )
        val plan = SmartCacheEvictor.plan(resources, 21 * mb)
        assertEquals(listOf("liked" to true, "ordinary" to false), plan.map { it.key to it.tail })
    }

    @Test
    fun decayHalvesEachHalfLife() {
        assertEquals(4.0, Decay.at(8.0, 0L, 10 * day, 10 * day), 1e-9)
        assertEquals(2.0, Decay.at(8.0, 0L, 20 * day, 10 * day), 1e-9)
        assertEquals(8.0, Decay.at(8.0, 5L, 5L, 10 * day), 1e-9)
        assertEquals(0.0, Decay.at(0.0, 0L, 10 * day, 10 * day), 1e-9)
    }

    @Test
    fun skippedSongsScoreLowerThanFinishedOnes() {
        val finished = AffinityModel.score(playScore = 3.0, seenScore = 0.0, sinceLastPlayMs = day, plays = 3, skips = 0, contextWeight = 1.0)
        val skipped = AffinityModel.score(playScore = 3.0, seenScore = 0.0, sinceLastPlayMs = day, plays = 3, skips = 3, contextWeight = 1.0)
        assertTrue(finished > skipped)
        assertEquals(finished * 0.4, skipped, 1e-9)
    }

    @Test
    fun recentPlaysAndStrongContextsRaiseTheScore() {
        val stale = AffinityModel.score(1.0, 0.0, 60 * day, 1, 0, 0.0)
        val recent = AffinityModel.score(1.0, 0.0, 0L, 1, 0, 0.0)
        assertEquals(1.5, recent - stale, 1e-3)
        val unseen = AffinityModel.score(0.0, 0.0, -1L, 0, 0, 0.0)
        assertEquals(0.0, unseen, 1e-9)
        val inFavouritePlaylist = AffinityModel.score(0.0, 0.0, -1L, 0, 0, 5.0)
        assertEquals(3.0, inFavouritePlaylist, 1e-9)
    }

    @Test
    fun positionFactorFavoursTheTopOfAList() {
        assertEquals(1.0, AffinityModel.positionFactor(0), 1e-9)
        assertTrue(AffinityModel.positionFactor(5) > AffinityModel.positionFactor(50))
        assertEquals(0.35, AffinityModel.positionFactor(-1), 1e-9)
    }

    @Test
    fun freshnessFadesOverAnHour() {
        assertEquals(4.0, SmartCacheEvictor.resourceValue(0.0, 0L), 1e-9)
        assertEquals(2.0, SmartCacheEvictor.resourceValue(0.0, 1_800_000L), 1e-9)
        assertEquals(1.0, SmartCacheEvictor.resourceValue(1.0, 7_200_000L), 1e-9)
    }

    @Test
    fun evictionTrimsColdTailsBeforeAnyIntro() {
        val resources = listOf(
            SmartCacheEvictor.Resource("favourite", introBytes = 2 * mb, tailBytes = 30 * mb, value = 8.0),
            SmartCacheEvictor.Resource("cold", introBytes = 2 * mb, tailBytes = 30 * mb, value = 0.2),
            SmartCacheEvictor.Resource("scrolled", introBytes = 2 * mb, tailBytes = 0L, value = 0.1),
        )
        val plan = SmartCacheEvictor.plan(resources, excessBytes = 20 * mb)
        assertEquals(1, plan.size)
        assertEquals("cold", plan[0].key)
        assertTrue(plan[0].tail)
    }

    @Test
    fun evictionRemovesWholeColdSongsBeforeFavouriteTails() {
        val resources = listOf(
            SmartCacheEvictor.Resource("favourite", introBytes = 2 * mb, tailBytes = 30 * mb, value = 8.0),
            SmartCacheEvictor.Resource("cold", introBytes = 2 * mb, tailBytes = 30 * mb, value = 0.0),
            SmartCacheEvictor.Resource("scrolled1", introBytes = 2 * mb, tailBytes = 0L, value = 0.0),
            SmartCacheEvictor.Resource("scrolled2", introBytes = 2 * mb, tailBytes = 0L, value = 0.1),
        )
        val plan = SmartCacheEvictor.plan(resources, excessBytes = 34 * mb)
        val keys = plan.map { it.key }.toSet()
        assertFalse("favourite" in keys)
        assertTrue("cold" in keys)
        assertTrue(plan.any { it.key.startsWith("scrolled") && !it.tail })
    }

    @Test
    fun evictionPlansNothingWhenUnderTheLimit() {
        val resources = listOf(SmartCacheEvictor.Resource("a", 2 * mb, 10 * mb, 0.0))
        assertTrue(SmartCacheEvictor.plan(resources, 0L).isEmpty())
    }

    @Test
    fun extensionKeysMatchThePlaybackKeyAndNameTheTrack() {
        val key = PlaybackCache.extensionKey(
            providerId = "orpheon.audio.lossless.flac",
            tier = "320",
            canonicalTrack = "spotify:track:2pZzFS8rgn06WxMti5Or3M",
            asset = "audio.lossless.flac|2pZzFS8rgn06WxMti5Or3M|high",
        )
        assertEquals(
            "extension|orpheon.audio.lossless.flac|320|spotify:track:2pZzFS8rgn06WxMti5Or3M|" +
                "match-v2:audio.lossless.flac|2pZzFS8rgn06WxMti5Or3M|high",
            key,
        )
        assertEquals("2pZzFS8rgn06WxMti5Or3M", PlaybackCache.spotifyIdOf(key))
        assertEquals(null, PlaybackCache.spotifyIdOf("https://example.invalid/audio.mp3"))
    }

    @Test
    fun copiesStoredUnderOlderRulesAreOutdated() {
        val track = "spotify:track:2pZzFS8rgn06WxMti5Or3M"
        for (provider in listOf("com.music.spotui.plugin.youtube", "orpheon.audio.lossless.flac", "com.music.spotui.plugin.noteburner")) {
            assertFalse(PlaybackCache.isOutdated(PlaybackCache.extensionKey(provider, "320", track, "a|b")))
        }
        assertTrue(PlaybackCache.isOutdated("extension|com.music.spotui.plugin.youtube|320|$track|match-v2:yt:abc"))
        assertTrue(PlaybackCache.isOutdated("extension|orpheon.audio.lossless.flac|320|$track|audio.lossless.flac|abc|cd"))
        assertFalse(PlaybackCache.isOutdated("https://example.invalid/audio.mp3"))
    }

    @Test
    fun aCopyStoredUnderEarlierRulesPlaysOnlyOffline() {
        val provider = "com.music.spotui.plugin.youtube"
        val earlier = "extension|$provider|320|spotify:track:3pZzFS8rgn06WxMti5Or3M|match-v2:yt:abc"
        fun key(track: String) = PlaybackCache.extensionKey(provider, "320", "spotify:track:$track", "yt:abc")
        PlaybackCache.playOfflineOnly(earlier)
        assertTrue(earlier != key("3pZzFS8rgn06WxMti5Or3M"))
        NetworkNoticeStore.publish(NetworkBannerState(offline = true))
        try {
            assertEquals(earlier, key("3pZzFS8rgn06WxMti5Or3M"))
            assertFalse(PlaybackCache.isOutdated(key("4pZzFS8rgn06WxMti5Or3M")))
        } finally {
            NetworkNoticeStore.publish(NetworkBannerState())
        }
    }

    @Test
    fun formatsSizesForSettings() {
        assertEquals("5.0 GB", CacheSettings.format(5L * CacheSettings.GB))
        assertEquals("20 GB", CacheSettings.format(20L * CacheSettings.GB))
        assertEquals("500 MB", CacheSettings.format(500L * CacheSettings.MB))
        assertEquals("256 kB", CacheSettings.format(256_000L))
    }

    @Test
    fun externalExtensionKeysAndDirectCopyFileExtensionsAreRecognized() {
        val asset = PlaybackCache.externalAssetKey(
            providerId = "com.music.spotui.plugin.noteburner",
            tier = "320",
            trackId = "0Wms5IftbzNzmrAyXx4A33",
        )
        val key = PlaybackCache.extensionKey(
            providerId = "com.music.spotui.plugin.noteburner",
            tier = "320",
            canonicalTrack = "spotify:track:0Wms5IftbzNzmrAyXx4A33",
            asset = asset,
        )
        assertEquals("0Wms5IftbzNzmrAyXx4A33", PlaybackCache.spotifyIdOf(key))
        assertEquals("42", PlaybackCache.copySongId("42.m4a"))
        assertEquals("42", PlaybackCache.copySongId("42.wav"))
    }

    @Test
    fun ak1raExtensionKeysUseTheSeekIndexedStreamFormat() {
        val asset = PlaybackCache.externalAssetKey(
            providerId = "com.music.spotui.plugin.ak1ra",
            tier = "lossless",
            trackId = "0k07mOoAIXT30aLfi4exjP",
        )
        val key = PlaybackCache.extensionKey(
            providerId = "com.music.spotui.plugin.ak1ra",
            tier = "lossless",
            canonicalTrack = "spotify:track:0k07mOoAIXT30aLfi4exjP",
            asset = asset,
        )
        assertEquals(
            "extension|com.music.spotui.plugin.ak1ra|lossless|spotify:track:0k07mOoAIXT30aLfi4exjP|" +
                "alac-v2:$asset",
            key,
        )
        assertEquals("0k07mOoAIXT30aLfi4exjP", PlaybackCache.spotifyIdOf(key))
    }
}
