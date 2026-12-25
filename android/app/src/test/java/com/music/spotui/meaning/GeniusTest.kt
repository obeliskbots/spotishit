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
package com.music.spotui.meaning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks Genius result matching, note ordering and response parsing. */
class GeniusTest {

    private fun hit(id: Long, title: String, artist: String, path: String = "/x-lyrics") =
        GeniusHit(id, title, artist, path, "https://genius.com$path", "")

    private fun note(fragment: String, accepted: Boolean = true, verified: Boolean = false, votes: Int = 0) =
        GeniusNote(fragment, "Body of $fragment", accepted, verified, votes)

    @Test
    fun normalizeAndBaseTitle() {
        assertEquals("beyonce and jay z", GeniusMatch.normalize("Beyoncé & JAY-Z"))
        assertEquals("Bohemian Rhapsody", GeniusMatch.baseTitle("Bohemian Rhapsody - Remastered 2011"))
        assertEquals("Stay", GeniusMatch.baseTitle("Stay (feat. Justin Bieber)"))
        assertEquals("(Untitled)", GeniusMatch.baseTitle("(Untitled)"))
        assertEquals("Queen", GeniusMatch.leadArtist("Queen, David Bowie"))
    }

    @Test
    fun queriesAreDistinctAndSpecificFirst() {
        val queries = GeniusMatch.queries("Under Pressure - Remastered 2011", "Queen, David Bowie")
        assertEquals("Queen Under Pressure", queries.first())
        assertEquals(queries.size, queries.toSet().size)
        assertTrue(queries.contains("Under Pressure"))
    }

    @Test
    fun picksTheOriginalOverTranslationsAndLiveVersions() {
        val hits = listOf(
            hit(2, "Queen - Bohemian Rhapsody (Türkçe Çeviri)", "Genius Türkçe Çeviriler", "/genius-turkce-ceviriler-queen-bohemian-rhapsody-turkce-ceviri-lyrics"),
            hit(3, "Bohemian Rhapsody (Live Aid)", "Queen"),
            hit(1, "Bohemian Rhapsody", "Queen"),
        )
        assertEquals(1L, GeniusMatch.best(hits, "Bohemian Rhapsody - Remastered 2011", "Queen")?.id)
    }

    @Test
    fun rejectsOtherArtistsAndOtherSongs() {
        assertNull(GeniusMatch.best(listOf(hit(1, "Bohemian Rhapsody", "Panic! at the Disco")), "Bohemian Rhapsody", "Queen"))
        assertNull(GeniusMatch.best(listOf(hit(1, "Radio Ga Ga", "Queen")), "Bohemian Rhapsody", "Queen"))
        assertEquals(0, GeniusMatch.score(hit(1, "Stay", "Genius English Translations"), "Stay", ""))
    }

    @Test
    fun featuredArtistCreditsStillMatch() {
        val found = GeniusMatch.best(listOf(hit(9, "Stay", "The Kid LAROI & Justin Bieber")), "STAY (with Justin Bieber)", "The Kid LAROI, Justin Bieber")
        assertEquals(9L, found?.id)
    }

    @Test
    fun notesFollowTheSongThenTheRest() {
        val lines = listOf("Is this the real life?", "Is this just fantasy?", "Caught in a landslide")
        val notes = listOf(
            note("[Verse 1]", accepted = false),
            note("Caught in a landslide\nNo escape from reality"),
            note("Is this the real life?\nIs this just fantasy?"),
            note("[Intro]", verified = true),
        )
        val ordered = GeniusMatch.order(notes, lines).map { it.fragment.lineSequence().first() }
        assertEquals(listOf("Is this the real life?", "Caught in a landslide", "[Intro]", "[Verse 1]"), ordered)
    }

    @Test
    fun notesForOneLine() {
        val notes = listOf(
            note("Mama, just killed a man\nPut a gun against his head", votes = 3),
            note("Mama, just killed a man", verified = true),
            note("Galileo"),
        )
        val found = GeniusMatch.forLine(notes, "Mama, just killed a man")
        assertEquals(2, found.size)
        assertTrue(found.first().verified)
        assertTrue(GeniusMatch.forLine(notes, "   ").isEmpty())
    }

    @Test
    fun aShortLineIsNotTheMiddleOfAnother() {
        assertTrue(GeniusMatch.forLine(listOf(note("Nobody knows the trouble I've seen")), "No").isEmpty())
        assertEquals(1, GeniusMatch.forLine(listOf(note("No!\nI won't go")), "No").size)
        assertEquals(1, GeniusMatch.forLine(listOf(note("我爱你一万年")), "我爱你").size)
    }

    @Test
    fun parsesSearchAboutAndReferents() {
        val search = """{"response":{"sections":[{"type":"top_hit","hits":[]},{"type":"song","hits":[
            {"result":{"id":1063,"title":"Bohemian Rhapsody","artist_names":"Queen","path":"/Queen-bohemian-rhapsody-lyrics",
             "url":"https://genius.com/Queen-bohemian-rhapsody-lyrics","song_art_image_thumbnail_url":"https://images.genius.com/a.png"}},
            {"result":{"id":0,"title":"Broken"}}]}]}}"""
        val hits = Genius.parseSearch(search)
        assertEquals(1, hits.size)
        assertEquals("Queen", hits[0].artist)

        assertEquals("About it", Genius.parseAbout("""{"response":{"song":{"description":{"plain":" About it "}}}}"""))
        assertEquals("", Genius.parseAbout("""{"response":{"song":{"description":{"plain":"?"}}}}"""))

        val referents = """{"response":{"next_page":null,"referents":[
            {"fragment":"Easy come, easy go","classification":"accepted","is_description":false,
             "annotations":[{"body":{"plain":"Carefree."},"state":"accepted","verified":false,"votes_total":9}]},
            {"fragment":"Bohemian Rhapsody","is_description":true,"annotations":[{"body":{"plain":"Song about"}}]},
            {"fragment":"Galileo","classification":"unreviewed","annotations":[{"body":{"plain":"?"},"state":"pending"}]},
            {"fragment":"Scaramouche","classification":"unreviewed","annotations":[{"body":{"plain":"A clown."},"state":"rejected"}]}]}}"""
        val (notes, more) = Genius.parseReferents(referents)
        assertEquals(1, notes.size)
        assertTrue(notes[0].accepted)
        assertEquals(9, notes[0].votes)
        assertFalse(more)
    }
}
