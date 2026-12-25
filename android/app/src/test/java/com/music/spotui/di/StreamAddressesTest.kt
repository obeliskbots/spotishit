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

package com.music.spotui.di

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks the order in which an address is looked for when no extension is needed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamAddressesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val song = SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:1", durationMs = 200_000)
    private var savedCopy: String? = null
    private val addresses = StreamAddresses(
        songOf = { query -> song.takeIf { it.url == query } },
        savedCopyOf = { _, _ -> savedCopy },
        cachingSource = { error("Nothing is stored ahead in this test") },
    )

    private fun resolve(query: String) = runBlocking { addresses.resolve(query, app) }

    /** Stores an address as an earlier answer would. */
    @Suppress("UNCHECKED_CAST")
    private fun remember(query: String, url: String) {
        val known = StreamAddresses::class.java.getDeclaredField("known").apply { isAccessible = true }
        (known.get(addresses) as ConcurrentHashMap<String, String>)[query] = url
    }

    @Test
    fun aFilePlaysFromItsPath() {
        val file = File(app.cacheDir, "song.mp3").apply { writeBytes(byteArrayOf(1)) }
        assertEquals(file.absolutePath, resolve("file://${file.absolutePath}"))
    }

    @Test
    fun aKnownAddressIsUsedUntilItIsRefused() {
        savedCopy = "/saved/copy"
        remember(song.url, "https://example.test/a")
        assertEquals("https://example.test/a", resolve(song.url))

        addresses.forget(song.url, "https://example.test/older")
        assertEquals("https://example.test/a", resolve(song.url))

        addresses.forget(song.url, "https://example.test/a")
        assertEquals("/saved/copy", resolve(song.url))
    }

    @Test
    fun aSongWithoutAnAddressIsAnError() {
        assertThrows(IllegalStateException::class.java) { resolve(song.url) }
    }
}
