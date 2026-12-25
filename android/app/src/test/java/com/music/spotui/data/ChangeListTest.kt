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

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that changes beside a large file are applied to that very file only, and only once. */
class ChangeListTest {
    private val folder = Files.createTempDirectory("changes").toFile()
    private val file = File(folder, "large.bin")
    private val list = File(folder, "large.bin.changes")

    @After
    fun tearDown() {
        folder.deleteRecursively()
    }

    private fun write(content: String, at: Long) {
        file.writeText(content)
        file.setLastModified(at)
    }

    @Test
    fun changesAreReadInTheirOrderAfterARestart() {
        write("large", 1_000L)
        assertTrue(ChangeList(file).add(listOf("one", "two")))
        val restarted = ChangeList(file)
        assertTrue(restarted.add(listOf("three")))
        assertEquals(listOf("one", "two", "three"), ChangeList(file).read())
        assertEquals("the large file is left alone", "large", file.readText())
    }

    @Test
    fun aFileThatWasWrittenSinceHoldsTheChangesAlready() {
        write("large", 1_000L)
        val changes = ChangeList(file)
        changes.add(listOf("one"))
        write("newer", 2_000L)
        assertTrue(changes.read().isEmpty())
        assertTrue(changes.add(listOf("two")))
        assertEquals(listOf("two"), ChangeList(file).read())

        changes.clear()
        assertFalse(list.exists())
        assertFalse(changes.isNotEmpty())
    }

    @Test
    fun aLineThatWasCutOffIsLeftOutAndTheNextOnesCount() {
        write("large", 1_000L)
        ChangeList(file).add(listOf("one", "two"))
        list.writeText(list.readText().dropLast(2))
        val restarted = ChangeList(file)
        assertEquals(listOf("one"), restarted.read())
        restarted.add(listOf("three"))
        assertEquals(listOf("one", "three"), ChangeList(file).read())
    }

    @Test
    fun theLargeFileIsAskedForWhenTheListIsFullOrCannotBeUsed() {
        assertFalse("there is no file yet", ChangeList(file).add(listOf("one")))
        write("large", 1_000L)
        val changes = ChangeList(file)
        assertTrue(changes.add(List(ChangeList.MOST_LINES) { "$it" }))
        assertFalse("full", changes.add(listOf("one more")))
        assertFalse("also after a restart", ChangeList(file).add(listOf("one more")))
        write("newer", 2_000L)
        assertFalse("not one line", changes.add(listOf("two\nlines")))
        list.delete()
        list.mkdirs()
        assertFalse("not writable", changes.add(listOf("one")))
    }

    @Test
    fun theChangesMoveWithTheirFileToAnotherPhone() {
        write("large", 1_700_000_123_456L)
        ChangeList(file).add(listOf("one", "two"))
        // Android's transfer of an app keeps the content of its files and not their exact times.
        file.setLastModified(1_700_000_123_000L)
        val moved = ChangeList(file)
        assertEquals(listOf("one", "two"), moved.read())
        assertTrue(moved.add(listOf("three")))
        assertEquals(listOf("one", "two", "three"), ChangeList(file).read())
        write("other", 1_700_000_999_000L)
        assertTrue("not for another file of the same length", ChangeList(file).read().isEmpty())
    }
}
