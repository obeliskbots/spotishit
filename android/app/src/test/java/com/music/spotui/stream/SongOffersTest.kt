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
package com.music.spotui.stream

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.BatteryManager
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addDownload
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.drive.DriveCopies
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DriveSongs
import com.music.spotui.drive.DriveStore
import com.music.spotui.drive.online
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugins.SpotishitPlugins
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** Checks which songs [PluginProviderBridge] offers to the sources ahead of a tap, and when it offers them again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SongOffersTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val offers = CopyOnWriteArrayList<String>()
    private lateinit var host: PluginHost
    private lateinit var bridge: PluginProviderBridge

    /** A source that notes what it is offered. */
    private inner class Source(override val providerId: String) : BuiltInProvider {
        override val displayName = providerId
        override val capabilities = setOf(ProviderCapability.STREAM)
        override suspend fun prefetchHints(tracks: List<TrackDescriptor>, urgent: Boolean) {
            offers += providerId + tracks.joinToString("") { " " + it.title }
        }
    }

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        online(context)
        shadowOf(context.getSystemService(BatteryManager::class.java)).setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 90)
        BackgroundBudget.invalidate()
        host = PluginHost(context, builtInProviders = listOf(Source("one"), Source("two")), allowMeteredPrefetch = true)
        host.orderingStore.setProviderOrder(ProviderCapability.STREAM, listOf("one", "two"))
        ReflectionHelpers.setField(SpotishitPlugins, "started", host)
        bridge = PluginProviderBridge(host)
    }

    @After
    fun tearDown() {
        songs.forEach { PluginRoutes.clearPin(context, it) }
        DriveSongs.forget(context)
        DriveStore.update(context) { it.copy(connected = false) }
        ReflectionHelpers.setField(SpotishitPlugins, "started", null)
        host.close()
        BackgroundBudget.invalidate()
    }

    private val songs = List(3) { index ->
        val id = "${index + 1}".padStart(22, '0')
        SongsModel(index + 1, "${'A' + index}", "Album", "Artist", "", "spotify:track:$id", id, durationMs = 200_000)
    }

    /** Waits until the sources were offered songs [count] times, and shortly for an offer too many. */
    private fun offered(count: Int): List<String> {
        val until = System.nanoTime() + 10_000_000_000L
        while (offers.size < count && System.nanoTime() < until) Thread.sleep(5)
        Thread.sleep(100)
        return offers.toList().also { offers.clear() }
    }

    /** An extension gives up an offer when the next one arrives. */
    @Test
    fun theFirstSongIsOfferedLastWhenItHasASourceOfItsOwn() {
        Tune.setPin(context, Tune.key(songs[0]), "one")
        bridge.prefetch(songs, context, false)
        val made = offered(3)
        assertEquals(listOf("one B C", "two B C"), made.take(2).sorted())
        assertEquals(listOf("one A"), made.drop(2))
    }

    @Test
    fun theSongsOnScreenAreOfferedAgainAfterAShortTimeOutside() {
        bridge.prefetch(songs, context, false)
        assertEquals(listOf("one A B C", "two A B C"), offered(2).sorted())
        bridge.stopPreparing()
        bridge.prepareAgain(context)
        assertEquals(listOf("one A B C", "two A B C"), offered(2).sorted())
        bridge.prepareAgain(context)
        assertEquals("only once", emptyList<String>(), offered(0))
    }

    @Test
    fun songsThatWereReadyBeforeTheAppWasLeftAreNotOfferedAgain() {
        bridge.prefetch(songs, context, false)
        offered(2)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        bridge.stopPreparing()
        bridge.prepareAgain(context)
        assertEquals(emptyList<String>(), offered(0))
    }

    @Test
    fun theNextSongIsMissingFromTheTimeTheAppIsLeftToItsNextOffer() {
        bridge.next(context, songs, 1)
        assertEquals(listOf("one B C", "two B C"), offered(2).sorted())
        assertFalse(bridge.nextOfferEnded())
        bridge.stopPreparing()
        assertTrue(bridge.nextOfferEnded())
        bridge.next(context, songs, 1)
        assertEquals(listOf("one B C", "two B C"), offered(2).sorted())
        assertFalse(bridge.nextOfferEnded())
    }

    private fun copyInDrive(song: SongsModel) {
        DriveStore.update(context) { it.copy(connected = true) }
        DriveCopies.add(
            context,
            DriveCopy(
                file = "file-${song.id}",
                name = PlaybackCache.CopyName("one", "HIGH", song.spotifyTrackId, "", "asset"),
                song = song, bytes = 8_000_000L, container = "m4a", quality = "320 kbps", waitedMs = 0L, sentAt = 1L, chosen = true,
            ),
        )
    }

    /** The extension was started for songs that play from Google Drive. */
    @Test
    fun aSongInDriveIsNotOffered() {
        copyInDrive(songs[0])
        copyInDrive(songs[2])
        bridge.prefetch(songs, context, false)
        assertEquals(listOf("one B", "two B"), offered(2).sorted())
        copyInDrive(songs[1])
        bridge.prefetch(songs, context, false)
        bridge.next(context, songs, 1)
        assertEquals(emptyList<String>(), offered(0))
    }

    /** A list that is saved but for its end started the extension with each of its songs. */
    @Test
    fun onlySongsThatPlaySoonAreOfferedAsNext() {
        val list = List(12) { index ->
            val id = "${index + 1}".padStart(22, '0')
            SongsModel(index + 1, "${'A' + index}", "Album", "Artist", "", "spotify:track:$id", id, durationMs = 200_000)
        }
        list.take(11).forEach(::copyInDrive)
        bridge.next(context, list, 1)
        assertEquals("the last song plays in half an hour", emptyList<String>(), offered(0))
        bridge.next(context, list, 9)
        assertEquals(listOf("one L", "two L"), offered(2).sorted())
    }

    /** A tap on a result plays the copy on the phone or the source chosen for the song. */
    @Test
    fun aSearchResultIsOfferedOnlyToASourceThatMayPlayIt() {
        val saved = File(context.filesDir, "downloads/saved.flac").apply { parentFile!!.mkdirs() }
        saved.writeBytes(ByteArray(200_000) { 1 })
        addDownload(context, songs[0], saved.path)
        Tune.setPin(context, Tune.key(songs[1]), "two")
        try {
            for (song in songs) {
                bridge.searchRow(context, song.url, song.spotifyTrackId, song.title, song.singer, song.album, song.durationMs)
            }
            assertEquals(listOf("one C", "two B", "two C"), offered(3).sorted())
        } finally {
            removeDownload(context, songs[0].id.toString())
        }
    }
}
