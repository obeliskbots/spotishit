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

import com.music.spotui.text.LanguageFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TextTableTest {
    @Test
    fun findsEveryTextOfEveryLanguage() {
        for (tag in SourceLanguageTables.tags) {
            val texts = SourceLanguageTables.read(tag)
            val table = SourceLanguageTables.of(texts)
            for ((english, translation) in texts) assertEquals("$tag: $english", translation, table.get(english))
        }
    }

    @Test
    fun answersNullForOtherTexts() {
        val table = SourceLanguageTables.of(mapOf("Home" to "Inicio", "Queue" to ""))
        assertNull(table.get("home"))
        assertNull(table.get(""))
        assertNull("a text without translation stays in English", table.get("Queue"))
        assertNull(TextTable.EMPTY.get("Home"))
    }

    @Test
    fun listsTheTextsWithValuesLongestFirst() {
        val table = SourceLanguageTables.of(mapOf("{} songs" to "{} canciones", "Home" to "Inicio", "Everything by {}" to "Todo de {}", Lang.LIST to "{}, {}"))
        assertEquals(listOf(12, 5), table.templates().map(TextTemplate::letters))
    }

    @Test
    fun refusesListsOfDifferentLength() {
        assertThrows(IllegalArgumentException::class.java) { TextTable("Home\u0001Queue".toByteArray(), LanguageFile.inOwnAlphabet("Inicio")) }
    }
}
