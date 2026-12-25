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
package com.music.spotui.library

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pictures of the listener's own server on their way to the cache. */
class ServerArtworkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val picture = ByteArray(50_000) { it.toByte() }

    /** The songs of an album name the same picture, and all but the first one stayed without it. */
    @Test
    fun severalSongsAskForTheSamePictureAtOnce() {
        val file = File(folder.root, "server-art/album.img")
        var other: File? = null
        val slow = object : InputStream() {
            private val rest = ByteArrayInputStream(picture)
            override fun read() = rest.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                // The request of another song begins and ends while this one is under way.
                if (other == null) other = ServerLibrary.keepArtwork(ByteArrayInputStream(picture), file)
                return rest.read(b, off, minOf(len, 1_000))
            }
        }
        assertEquals(file, ServerLibrary.keepArtwork(slow, file))
        assertEquals(file, other)
        assertArrayEquals(picture, file.readBytes())
        assertEquals(listOf("album.img"), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun anEmptyPictureIsNone() {
        val file = File(folder.root, "server-art/none.img")
        assertNull(ServerLibrary.keepArtwork(ByteArrayInputStream(ByteArray(0)), file))
        assertEquals(0, file.parentFile!!.list()!!.size)
    }
}
