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
package com.music.spotui.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibriVoxParseTest {
    /** A shortened catalog answer in the shape `librivox.org/api/feed/audiobooks` returns. */
    private val answer = """
        {"books":[{"id":"253","title":"Pride and Prejudice",
          "description":"<em>Pride and Prejudice<\/em> is the most famous of Jane Austen&#39;s novels.<br \/>(Summary from Wikipedia)",
          "url_text_source":"https:\/\/www.gutenberg.org\/etext\/1342","language":"English","totaltimesecs":47204,
          "url_librivox":"https:\/\/librivox.org\/pride-and-prejudice-by-jane-austen\/",
          "authors":[{"id":"155","first_name":"Jane","last_name":"Austen"}],
          "url_iarchive":"https:\/\/www.archive.org\/details\/pride_and_prejudice_librivox",
          "sections":[
            {"id":"2","section_number":"2","title":"Chapters 4-6","listen_url":"http:\/\/www.archive.org\/download\/pride_and_prejudice_librivox\/prideandprejudice_04-06_austen_64kb.mp3","playtime":"1241","readers":[{"reader_id":"168","display_name":"Chris Goringe"}]},
            {"id":"1","section_number":"1","title":"Chapters 1-3","listen_url":"https:\/\/www.archive.org\/download\/pride_and_prejudice_librivox\/prideandprejudice_01-03_austen_64kb.mp3","playtime":"1132","readers":[{"reader_id":"168","display_name":"Chris Goringe"}]},
            {"id":"3","section_number":"3","title":"Missing file","listen_url":"","playtime":"0","readers":[]}
          ]},
          {"id":"","title":"No id"}]}
    """.trimIndent()

    @Test
    fun parsesBooksChaptersAndLinks() {
        val books = LibriVox.parseBooks(answer)
        assertEquals(1, books.size)
        val book = books.first()
        assertEquals("253", book.id)
        assertEquals("Jane Austen", book.authorLine)
        assertEquals("Pride and Prejudice is the most famous of Jane Austen's novels.\n(Summary from Wikipedia)", book.description)
        assertEquals(47204L, book.totalSeconds)
        assertEquals("pride_and_prejudice_librivox", book.archiveItem)
        assertEquals("https://archive.org/services/img/pride_and_prejudice_librivox", book.cover)
        // Chapters come in order, over HTTPS, without the redirecting www. host; a chapter without
        // a file is left out.
        assertEquals(listOf(1, 2), book.chapters.map { it.number })
        assertEquals(
            "https://archive.org/download/pride_and_prejudice_librivox/prideandprejudice_04-06_austen_64kb.mp3",
            book.chapters[1].url,
        )
        assertEquals(1_132_000L, book.chapters[0].durationMs)
        assertEquals(listOf("Chris Goringe"), book.readers)
    }

    @Test
    fun archiveItemComesFromTheZipAddressOrTheChapters() {
        // The catalog now leaves url_iarchive out and names the item in the ZIP address.
        val summary = """
            {"books":[{"id":"119","title":"Art of War","language":"English","totaltimesecs":4334,
              "authors":[{"id":"1","first_name":"","last_name":"Sun Tzu"}],
              "url_zip_file":"https:\/\/archive.org\/compress\/art_of_war_librivox\/formats=64KBPS MP3&file=\/art_of_war_librivox.zip"}]}
        """.trimIndent()
        val book = LibriVox.parseBooks(summary).single()
        assertEquals("art_of_war_librivox", book.archiveItem)
        assertEquals("https://archive.org/services/img/art_of_war_librivox", book.cover)
        // A stored recording without either address takes the item from a chapter address.
        val stored = book.copy(
            archiveUrl = "",
            chapters = listOf(LibriVoxChapter(1, "Chapter 1", "https://archive.org/download/tao_teh_king_librivox/taoteching_01_laotzu_64kb.mp3", 60_000L, emptyList())),
        )
        assertEquals("tao_teh_king_librivox", stored.archiveItem)
        assertEquals("old_item", LibriVox.archiveItem("http://www.archive.org/download/old_item/file.zip"))
        assertEquals("", LibriVox.archiveItem("https://librivox.org/some-book/"))
    }

    @Test
    fun malformedAnswersGiveNoBooks() {
        assertTrue(LibriVox.parseBooks("not json").isEmpty())
        assertTrue(LibriVox.parseBooks("{\"error\":\"none\"}").isEmpty())
    }

    @Test
    fun chapterAddressesRoundTrip() {
        val query = FreeAudiobooks.chapterQuery("253", 12)
        assertEquals("audiobook:253/12", query)
        assertEquals("253" to 12, FreeAudiobooks.parse(query))
        assertEquals("audiobook:253", FreeAudiobooks.bookKey(query))
        assertNull(FreeAudiobooks.parse("episode:abc"))
        assertNull(FreeAudiobooks.parse("audiobook:253"))
        assertTrue(FreeAudiobooks.isChapter(query))
    }

    @Test
    fun cleanTitleDropsRecordingNotes() {
        assertEquals("Peter Pan", FreeAudiobooks.cleanTitle("Peter Pan (version 2)"))
        assertEquals("Hound of the Baskervilles", FreeAudiobooks.cleanTitle("Hound of the Baskervilles (version 5 dramatic reading)"))
        assertEquals("Frankenstein; or The Modern Prometheus (1818)", FreeAudiobooks.cleanTitle("Frankenstein; or The Modern Prometheus (1818)"))
    }

    @Test
    fun repeatedOrMissingChapterNumbersAreRenumbered() {
        val json = """
            {"books":[{"id":"9","title":"Collection","sections":[
              {"section_number":"","title":"Preface","listen_url":"https://archive.org/a.mp3","playtime":"10"},
              {"section_number":"x","title":"Notes","listen_url":"https://archive.org/b.mp3","playtime":"10"},
              {"section_number":"1","title":"One","listen_url":"https://archive.org/c.mp3","playtime":"10"}
            ]}]}
        """.trimIndent()
        val chapters = LibriVox.parseBooks(json).single().chapters
        assertEquals(listOf(1, 2, 3), chapters.map { it.number })
        assertEquals(listOf("Preface", "Notes", "One"), chapters.map { it.title })
    }

    @Test
    fun distinctChapterNumbersAreKept() {
        val chapters = LibriVox.parseBooks(answer).single().chapters
        assertEquals(listOf(1, 2), chapters.map { it.number })
    }
}
