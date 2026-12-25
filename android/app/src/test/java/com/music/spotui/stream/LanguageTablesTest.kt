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

import com.music.spotui.update.ReleaseNotes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Keeps the app translated: every text it shows has an entry in the language tables
 * (`assets/lang`), and the tables of all languages hold the same texts with the same values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LanguageTablesTest {

    private val tables = SourceLanguageTables.tags.associateWith(SourceLanguageTables::read)
    private val texts = tables.values.flatMapTo(sortedSetOf()) { it.keys }

    @Test
    fun everyLanguageHasEveryText() {
        assertEquals(21, tables.size)
        for ((tag, table) in tables) assertEquals("missing in $tag", emptyList<String>(), texts.filter { table[it].isNullOrBlank() })
    }

    @Test
    fun translationsKeepTheValues() {
        val broken = tables.flatMap { (tag, table) ->
            table.filterNot { (english, translation) -> places(translation) == english.split("{}").size - 1 }.map { "$tag: ${it.key}" }
        }
        assertEquals(emptyList<String>(), broken)
    }

    @Test
    fun everyTextInTheSourcesIsInTheTables() {
        val shown = listOf("src/main/java", "src/tv/java").map(::File).flatMap { root ->
            root.walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
                .flatMap { file -> shownTexts(file.readText()).map { file.name to it } }
        }
        assertTrue("the texts were not found", shown.size > 1_000)
        val missing = shown.distinctBy { it.second }.filterNot { (_, text) -> text in SAME_IN_EVERY_LANGUAGE || translated(text) }
        assertEquals("Texts without an entry in assets/lang", emptyList<Pair<String, String>>(), missing)
    }

    @Test
    fun theLyricsSourcesAreDescribedInEveryLanguage() {
        assertEquals(emptyList<String>(), LyricsMoreSources.DETAILS.filterNot { it in texts })
    }

    @Test
    fun theReleaseNotesAreInEveryLanguage() {
        val notes = (ReleaseNotes.new + ReleaseNotes.more).flatMap { listOf(it.title) + it.points }
        assertEquals(emptyList<String>(), notes.filterNot { it in texts || it == Lang.name("Google Drive") })
    }

    @Test
    fun theChristmasPageIsInEveryLanguage() {
        val source = PIECES.replace(File("src/main/java/com/music/spotui/stream/WhatsNew.java").readText(), "")
        val page = Regex("""\b(?:text|pill)\("([^"]*)"""").findAll(source).map { it.groupValues[1] }.filter { text -> text.any(Char::isLetter) }.toList()
        assertEquals(5, page.size)
        assertEquals(emptyList<String>(), page.filterNot { it in texts })
    }

    @Test
    fun textsAreReadFromTheCallsThatShowThem() {
        val source = """Text("One", x); Lang.format("{} of\n{}", a); Text("Two ${'$'}value"); Text("Three " + x); other("Four")"""
        assertEquals(listOf("One", "{} of\n{}"), shownTexts(source))
        assertEquals(listOf("Seven, eight."), shownTexts("SettingsRows.hint(c, content, \"Seven, \"\n    + \"eight.\");"))
        assertEquals(listOf("Five", "Six"), shownTexts("""Lang.t(if (list.isEmpty()) "Five" else "Six"); Lang.t(if (a) "Seven " + b else c)"""))
    }

    /** True when the tables hold [text], or each of the parts that a dot separates. */
    private fun translated(text: String): Boolean =
        text.trim() in texts || text.split(" · ", " • ").let { parts -> parts.size > 1 && parts.all { it.none(Char::isLetter) || it.trim() in texts } }

    /** The number of values in [translation]; numbered places count only when each number occurs once. */
    private fun places(translation: String): Int {
        val numbers = NUMBERED.findAll(translation).map { it.groupValues[1].toInt() }.toList()
        val plain = translation.split("{}").size - 1
        return when {
            numbers.isEmpty() -> plain
            plain == 0 && numbers.sorted() == numbers.indices.toList() -> numbers.size
            else -> -1
        }
    }

    /** The texts in [written], where a long one can be written in several pieces. */
    private fun shownTexts(written: String): List<String> = PIECES.replace(written, "").let { source -> (
        SHOWN.findAll(source).map { it.groupValues[1] } +
            ONE_OF_TWO.findAll(source).flatMap { listOf(it.groupValues[1], it.groupValues[2]) }
        ).map(::unescaped)
        .filter { text -> text.count(Char::isLetter) > 1 }.toList() }

    private fun unescaped(literal: String): String =
        ESCAPE.replace(literal) { match -> if (match.groupValues[1] == "n") "\n" else match.groupValues[1] }

    private companion object {
        /** A complete text handed to a call that shows or translates it; texts with inserted values are not read. */
        val SHOWN = Regex("""\b(?:Lang\.(?:t|view|format)|(?<!\.)Text|CatalogUnavailable|onError|SettingsRows\.hint)\(\s*(?:text = |\w+, \w+, )?"((?:[^"\\${'$'}]|\\.)*)"(?!\s*\+)""")

        /** One of two complete texts, chosen where it is handed over: `Lang.t(if (on) "On" else "Off")`. */
        val ONE_OF_TWO = Regex("""\bLang\.(?:t|view)\(\s*if \((?:[^()"]|\([^()"]*\))*\)\s*"((?:[^"\\${'$'}]|\\.)*)"\s*else\s*"((?:[^"\\${'$'}]|\\.)*)"\s*\)""")
        val PIECES = Regex("""(?<!\\)"\s*\+\s*"""")
        val ESCAPE = Regex("""\\(.)""")
        val NUMBERED = Regex("""\{(\d)\}""")

        /** Names that no language translates. */
        val SAME_IN_EVERY_LANGUAGE = setOf(
            "Aa", "Flash", "Spotify", "Spotify Catchup", "Spotishit", "Spotishit DJ", "Spotishit TV",
            "gitlab.com/user/repo or https://…/extension.zip",
        )
    }
}
