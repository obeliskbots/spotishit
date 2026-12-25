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

package com.music.spotui.plugin.host.bundle

import java.nio.ByteBuffer
import java.util.zip.Adler32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The version number in the dex files of extensions, which Android 8 reads differently. */
@RunWith(RobolectricTestRunner::class)
class DexVersionTest {

    /** A dex file as far as its version is concerned: the number, the checksum of what follows, and contents. */
    private fun dex(version: String): ByteBuffer {
        val content = ByteArray(64) { it.toByte() }
        val sum = Adler32().apply { update(content) }.value.toInt()
        return ByteBuffer.allocateDirect(12 + content.size).apply {
            put("dex\n$version\u0000".toByteArray()).putInt(sum).put(content)
            flip()
        }
    }

    private fun ByteBuffer.bytes() = ByteArray(limit()) { get(it) }

    @Test
    @Config(sdk = [26])
    fun anExtensionForAndroid9IsMarkedForAndroid8() {
        val file = dex("039").also(DexVersion::fitToSystem)
        assertFalse(DexVersion.fitsSystem)
        assertArrayEquals("only the number changes", dex("038").bytes(), file.bytes())
        assertEquals("the buffer is read from its start", 0, file.position())
    }

    @Test
    @Config(sdk = [26])
    fun otherFilesStayAsTheyAre() {
        for (version in listOf("035", "038", "040")) {
            assertArrayEquals(dex(version).bytes(), dex(version).also(DexVersion::fitToSystem).bytes())
        }
        val short = ByteBuffer.wrap(byteArrayOf(1, 2, 3)).also(DexVersion::fitToSystem)
        assertArrayEquals(byteArrayOf(1, 2, 3), short.bytes())
    }

    @Test
    @Config(sdk = [28, 34])
    fun newerSystemsReadTheFileAsItIs() {
        assertTrue(DexVersion.fitsSystem)
        assertArrayEquals(dex("039").bytes(), dex("039").also(DexVersion::fitToSystem).bytes())
    }
}
