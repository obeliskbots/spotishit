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
import com.music.spotui.text.TextCoder
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Packs the language tables as the build does and reads them as the app does. */
class BundledTextsTest {

    @get:Rule
    val cache = TemporaryFolder()

    /** The packaged files, and the names of those that were opened. */
    private val packed = HashMap<String, ByteArray>()
    private val opened = ArrayList<String>()
    private val folder = LanguageFile.Folder { name ->
        opened += name
        packed[name]?.inputStream() ?: throw IOException("No file $name")
    }

    private val english = listOf("Home", "Liked Songs", "{} songs", "Queue")
    private val spanish = listOf("Inicio", "Canciones que te gustan", "{} canciones", "")
    private val portuguese = listOf("Início", "Músicas curtidas", "{} músicas", "Fila")

    @Before
    fun packTheTables() {
        packed[LanguageFile.ENGLISH] = TextCoder.pack(list(english), null, null)
        packed["es"] = LanguageFile.pack(list(english), list(spanish), null, null)
        packed["pt-BR"] = LanguageFile.pack(list(english), list(portuguese), "es", list(spanish))
    }

    @Test
    fun everyLanguageIsReadAsItIsWritten() {
        val tables = SourceLanguageTables.tags.associateWith(SourceLanguageTables::read)
        val keys = tables.values.flatMapTo(LinkedHashSet()) { it.keys }
        packed[LanguageFile.ENGLISH] = TextCoder.pack(list(keys), null, null)
        for ((tag, texts) in tables) {
            packed[tag] = LanguageFile.pack(list(keys), list(keys.map(texts::getValue)), null, null)
            val table = read(tag)
            for ((text, translation) in texts) assertEquals("$tag: $text", translation, table.get(text))
        }
    }

    @Test
    fun aRelatedLanguageIsReadFirst() {
        val table = read("pt-BR")
        assertEquals("Músicas curtidas", table.get("Liked Songs"))
        assertEquals(setOf("keys", "es", "pt-BR"), opened.toSet())
    }

    @Test
    fun aLanguageIsUnpackedOnce() {
        read("es")
        opened.clear()
        assertEquals("Inicio", read("es").get("Home"))
        assertEquals("only the checksum is read again", listOf("es"), opened)
        assertEquals("nothing else stays in the cache", listOf("strings-es"), cache.root.list().orEmpty().toList())
    }

    @Test
    fun aDamagedCopyIsReplaced() {
        read("es")
        val copy = File(cache.root, "strings-es")
        val whole = copy.readBytes()
        for (damaged in listOf(whole.copyOf(whole.size / 2), whole.clone().also { it[9]++ }, ByteArray(0))) {
            copy.writeBytes(damaged)
            assertEquals("Inicio", read("es").get("Home"))
            assertArrayEquals(whole, copy.readBytes())
        }
    }

    @Test
    fun theCopyOfAnotherVersionIsReplaced() {
        read("es")
        packed["es"] = LanguageFile.pack(list(english), list(listOf("Portada") + spanish.drop(1)), null, null)
        assertEquals("Portada", read("es").get("Home"))
    }

    @Test
    fun aDamagedPackageIsRefused() {
        packed["es"] = packed.getValue("es").also { it[it.size / 2]++ }
        assertThrows(Exception::class.java) { read("es") }
        assertEquals(emptyList<String>(), cache.root.list().orEmpty().toList())
    }

    @Test
    fun theLanguageWorksWithoutACopy() {
        val missing = File(cache.root, "missing")
        assertEquals("Inicio", BundledTexts.read(folder, missing, "es").get("Home"))
    }

    @Test
    fun unusualListsKeepTheirCharacters() {
        for (text in listOf("", "\u0001", "a", "\u0001\u0001", "zz\uffff\u0000", "🎵 ü\u0001🎵")) {
            assertEquals(text, TextCoder.unpack(TextCoder.pack(text, null, null), null, null))
            assertEquals(text, TextCoder.unpack(TextCoder.pack(text, "Aa\u0001Bb", null), "Aa\u0001Bb", null))
        }
    }

    private fun read(tag: String): TextTable = BundledTexts.read(folder, cache.root, tag)

    private fun list(texts: Collection<String>): String = SourceLanguageTables.list(texts)
}
