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

package com.music.spotui.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Keeps the messages of the notice pill short: a few words that are read at a glance. The test
 * reads the texts written in the app's calls to [AppNotice], its toast helpers and the `onMessage`
 * callbacks that lead there.
 */
class NoticeTextTest {

    @Test
    fun everyNoticeIsAFewWords() {
        val found = File("src/main/java").walkTopDown()
            .filter { it.extension == "kt" || it.extension == "java" }
            .flatMap { file -> texts(file.readText()).map { file.name to it } }
            .toList()
        assertTrue("the calls were not found", found.size > 100)
        assertEquals(
            "Notices longer than $LONGEST characters",
            emptyList<Pair<String, String>>(),
            found.filter { (_, text) -> text.replace(VALUE, "0").length > LONGEST },
        )
    }

    /** Songs, playlists and folders can have names of any length, which would take a second line. */
    @Test
    fun noticesNameNoSongsPlaylistsOrFolders() {
        val found = File("src/main/java").walkTopDown()
            .filter { it.extension == "kt" || it.extension == "java" }
            .flatMap { file -> calls(file.readText()).filter { NAME.containsMatchIn(it) }.map { file.name to it } }
            .toList()
        assertEquals(emptyList<Pair<String, String>>(), found)
    }

    @Test
    fun textsAreReadFromTheCallOnly() {
        val source = """AppNotice.show(if (one) "Added (1)" else Lang.t("Added {}"), kind); other("Not a notice")"""
        assertEquals(listOf("Added (1)", "Added {}"), texts(source))
    }

    /** The string literals inside the calls of [source] that show a notice. */
    private fun texts(source: String): List<String> =
        calls(source).flatMap { LITERAL.findAll(it) }.map { it.groupValues[1] }.toList()

    /** What the calls of [source] that show a notice are given. */
    private fun calls(source: String): Sequence<String> = CALL.findAll(source).map { call ->
        source.substring(call.range.last + 1, endOfCall(source, call.range.last + 1))
    }

    /** Where the call whose arguments begin at [start] closes. */
    private fun endOfCall(source: String, start: Int): Int {
        var depth = 1
        var at = start
        var quoted = false
        while (at < source.length && depth > 0) {
            when (source[at]) {
                '\\' -> at++
                '"' -> quoted = !quoted
                '(' -> if (!quoted) depth++
                ')' -> if (!quoted) depth--
            }
            at++
        }
        return at - 1
    }

    private companion object {
        /** About what the pill holds in one line on a small phone. */
        const val LONGEST = 33

        val CALL = Regex("""\b(AppNotice\.(show|success|error|warning)|toast|FrameworkTasks\.message|NoticeTranslator\.show|onMessage)\(""")
        val NAME = Regex("""\b(song|item|playlist|folder|choice|into|first\(\))\??\.(title|name)\b""")
        val LITERAL = Regex(""""((?:[^"\\]|\\.)*)"""")

        /** A value put into a text, such as a number or a name. */
        val VALUE = Regex("""\$\{[^}]*\}|\$\w+|\{\}""")
    }
}
