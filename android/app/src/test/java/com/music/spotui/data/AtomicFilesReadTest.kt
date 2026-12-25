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

package com.music.spotui.data

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.NoSuchFileException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Reading a whole file through [AtomicFiles]. */
class AtomicFilesReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val content = ByteArray(20_001) { (it * 31).toByte() }

    /** A stream of [content] that says it holds [told] bytes and notes the largest read. */
    private inner class Told(private val told: Int) : InputStream() {
        private val inner = ByteArrayInputStream(content)
        var largest = 0

        override fun available() = told
        override fun read() = inner.read()
        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            largest = maxOf(largest, length)
            return inner.read(target, offset, length)
        }
    }

    @Test
    fun aFileIsReadAsItIs() {
        val file = File(folder.root, "a").apply { writeBytes(content) }
        assertArrayEquals(content, AtomicFiles.readBytes(file))
        assertArrayEquals(ByteArray(0), AtomicFiles.readBytes(File(folder.root, "b").apply { createNewFile() }))
        assertThrows(NoSuchFileException::class.java) { AtomicFiles.readBytes(File(folder.root, "none")) }
    }

    @Test
    fun aWrongSizeChangesNothing() {
        for (told in listOf(0, 1, 8_192, content.size - 1, content.size, content.size + 9_000)) {
            assertArrayEquals("told $told", content, AtomicFiles.readAll(Told(told)))
        }
    }

    @Test
    fun noReadIsLargerThanAPiece() {
        val stream = Told(content.size)
        AtomicFiles.readAll(stream)
        assertTrue("${stream.largest}", stream.largest <= 8 * 1024)
    }
}
