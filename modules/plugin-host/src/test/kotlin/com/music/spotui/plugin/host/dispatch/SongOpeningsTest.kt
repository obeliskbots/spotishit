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

import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.host.bundle.ExtensionNetBroker
import com.music.spotui.plugin.host.bundle.ExtensionStorageBroker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Checks that the rest of a song is requested only when the song is wanted whole. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongOpeningsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val row = "1".repeat(22)
    private val played = "2".repeat(22)
    private var nowMs = 1_000L
    private val files = mutableListOf<String>()
    private val songs = SongOpenings({ nowMs }, { it == KEEPS }, { _, _ -> files.toList() })

    private fun mayFetch() = songs.mayFetchRest(KEEPS, OPENING)

    @Test
    fun aRowOnScreenKeepsItsOpeningAndAPlayedSongIsFetchedWhole() {
        files += "nb_${row}_high.m4a"
        songs.opening(KEEPS, row)
        assertFalse(mayFetch())

        songs.whole(KEEPS, row)
        assertTrue("the listener tapped the row", mayFetch())
        songs.opening(KEEPS, row)
        assertTrue("an offer of the row does not end its download", mayFetch())
    }

    @Test
    fun aRequestThatMayBelongToAPlayedSongIsMade() {
        files += listOf("nb_${row}_high.m4a", "nb_${played}_high.m4a")
        songs.opening(KEEPS, row)
        songs.whole(KEEPS, played)
        assertTrue(mayFetch())
        files.removeAt(1)
        assertFalse(mayFetch())
    }

    @Test
    fun requestsOfUnknownFilesOldOffersAndOtherExtensionsAreMade() {
        songs.opening(KEEPS, row)
        assertTrue("no file of the row", mayFetch())
        files += "nb_${row}_high.m4a"
        assertFalse(mayFetch())
        nowMs += SongOpenings.MARK_MS
        assertTrue("the offer is long past", mayFetch())

        songs.opening("plugin.other", row)
        assertTrue(songs.mayFetchRest("plugin.other", OPENING))
    }

    @Test
    fun aDownloadIsNeverHeldBack() = runBlocking {
        files += "nb_${row}_high.m4a"
        songs.opening(KEEPS, row)
        songs.downloading(KEEPS) { assertTrue(mayFetch()) }
        assertFalse(mayFetch())
    }

    @Test
    fun theRestWaitsWhileTheOpeningIsCopied() {
        files += "nb_${row}_high.m4a"
        val reading = songs.reading(KEEPS, row)
        val copied = CompletableFuture.supplyAsync(::mayFetch)
        Thread.sleep(100)
        assertFalse("the extension keeps its file so long", copied.isDone)
        reading.close()
        assertFalse(copied.get(2, TimeUnit.SECONDS))

        songs.reading(KEEPS, row)
        val tapped = CompletableFuture.supplyAsync(::mayFetch)
        songs.whole(KEEPS, row)
        assertTrue("the listener taps the song meanwhile", tapped.get(2, TimeUnit.SECONDS))
    }

    @Test
    fun onlyRequestsForTheRestOfAFileAreAskedAbout() {
        val asked = mutableListOf<Long>()
        var sent = 0
        val broker = ExtensionNetBroker(
            extensionId = KEEPS,
            allowedSites = listOf("allowed.example"),
            mayFetchRest = { from -> asked += from; false },
            transport = { _, _, _, _ -> sent++; ExtensionNetBroker.HopResponse(206, "", emptyList(), null) },
        )
        fun request(method: String, vararg headers: HeaderEntry) =
            broker.request(method, "https://allowed.example/song", headers.toMutableList(), null).statusCode

        assertEquals(206, request("GET"))
        assertEquals(206, request("GET", HeaderEntry("range", "bytes=0-524287")))
        assertEquals(206, request("GET", HeaderEntry("range", "bytes=0-")))
        assertEquals(206, request("POST", HeaderEntry("range", "bytes=524288-")))
        assertEquals(4, sent)
        assertEquals(0, request("GET", HeaderEntry("Range", "bytes=524288-")))
        assertEquals(4, sent)
        assertEquals(listOf(OPENING), asked)
    }

    @Test
    fun onlyFilesThatEndWithinTheOpeningAreNamed() {
        val storage = ExtensionStorageBroker(folder.newFolder("data"))
        fun write(name: String, bytes: Int) =
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(storage.openFile(name, "w")).use { it.write(ByteArray(bytes)) }

        write("cache/short.m4a", 10)
        write("cache/long.m4a", 11)
        write("cache/gone.m4a", 1)
        storage.deleteFile("cache/gone.m4a")
        assertEquals(listOf("short.m4a"), storage.filesUpTo(10L))
    }

    private companion object {
        const val KEEPS = "plugin.keeps"
        const val OPENING = 524_288L
    }
}
