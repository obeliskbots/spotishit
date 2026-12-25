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

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMoreSourcesTest {

    private val meta = LyricsProviders.Meta("Blinding Lights", "The Weeknd", "After Hours", 200_040)
    private val previous = LyricsProviders.http

    @After
    fun restore() {
        LyricsProviders.http = previous
    }

    @Test
    fun netEaseWordTimingBecomesWordsAndCreditsAreDropped() {
        val yrc = """
            {"t":0,"c":[{"tx":"credits"}]}
            [0,1000](0,1000,0)制作人 : The Weeknd/Max Martin
            [1000,1000](1000,1000,0)作词 : Max Martin
            [23550,120](23550,120,0)Yeah
            [27360,1290](27360,240,0)I've (27600,90,0)been (27690,300,0)tryna (27990,660,0)call
        """.trimIndent()
        val response = JSONObject()
            .put("yrc", JSONObject().put("lyric", yrc))
            .put("lrc", JSONObject().put("lyric", "[00:23.55]Yeah\n[00:27.36]I've been tryna call"))
            .put("tlyric", JSONObject().put("lyric", "[00:27.360]我一直在打电话"))
        val data = LyricsMoreSources.parseNetease(response, meta)!!
        assertEquals("Syllable", data.getString("mode"))
        assertEquals("NetEase", data.getString("source"))
        assertFalse(data.getBoolean("exactMatch"))
        val lines = data.getJSONArray("lines")
        assertEquals(2, lines.length())
        assertEquals("Yeah", lines.getJSONObject(0).getString("text"))
        val call = lines.getJSONObject(1)
        assertEquals("I've been tryna call", call.getString("text"))
        assertEquals(27360L, call.getLong("start"))
        assertEquals("我一直在打电话", call.getString("translation"))
        val words = call.getJSONArray("words")
        assertEquals(4, words.length())
        assertEquals("been", slice(call, words.getJSONObject(1)))
        assertEquals("call", slice(call, words.getJSONObject(3)))
        assertEquals(27990L, words.getJSONObject(3).getLong("start"))
        assertEquals(28650L, words.getJSONObject(3).getLong("end"))
    }

    @Test
    fun netEaseFallsBackToLineTiming() {
        val response = JSONObject().put("lrc", JSONObject().put("lyric", "[00:00.00] 作曲 : Someone\n[00:13.56]Yeah\n[00:27.36]I've been tryna call"))
        val data = LyricsMoreSources.parseNetease(response, meta)!!
        assertEquals("Line", data.getString("mode"))
        assertEquals("Yeah", data.getJSONArray("lines").getJSONObject(0).getString("text"))
    }

    @Test
    fun anInstrumentalNoticeIsNotLyrics() {
        val response = JSONObject().put("lrc", JSONObject().put("lyric", "[00:00.00]纯音乐，请欣赏"))
        assertNull(LyricsMoreSources.parseNetease(response, meta))
        assertNull(LyricsMoreSources.parseNetease(JSONObject().put("nolyric", true), meta))
    }

    @Test
    fun kuGouTitleAndCreditLinesAreDropped() {
        val lrc = "[00:00.00]Blinding Lights - The Weeknd\n[00:01.75]Lyrics by：Max Martin\n[00:06.58]Composed by：Max Martin\n" +
            "[00:14.07]Yeah\n[00:27.67]I've been tryna call\n[03:10.00]Mixed by：Someone"
        val data = LyricsMoreSources.clean(com.music.spotui.lyrics.TtmlLyrics.parseLrc(lrc, "KuGou"), meta)!!
        val lines = data.getJSONArray("lines")
        assertEquals(2, lines.length())
        assertEquals("Yeah", lines.getJSONObject(0).getString("text"))
        assertEquals("I've been tryna call", lines.getJSONObject(1).getString("text"))
    }

    @Test
    fun kuGouPicksTheSongWithTheSameNameAndLength() {
        val info = JSONArray()
            .put(JSONObject().put("songname", "Blinding Lights (Remix)").put("singername", "The Weeknd").put("duration", 200).put("hash", "remix"))
            .put(JSONObject().put("songname", "Blinding Lights").put("singername", "Cover Band").put("duration", 200).put("hash", "cover"))
            .put(JSONObject().put("songname", "Blinding Lights").put("singername", "The Weeknd").put("duration", 230).put("hash", "long"))
            .put(JSONObject().put("songname", "Blinding Lights").put("singername", "The Weeknd、Someone").put("duration", 201).put("hash", "right"))
        val response = JSONObject().put("data", JSONObject().put("info", info))
        assertEquals("right", LyricsMoreSources.kugouHash(response, meta))
    }

    @Test
    fun netEasePicksTheSongWithTheSameNameAndLength() {
        val songs = JSONArray()
            .put(song(1, "Blinding Lights - Sped Up", "The Weeknd", 150_000))
            .put(song(2, "Blinding Lights", "The Weeknd", 200_045))
        val response = JSONObject().put("result", JSONObject().put("songs", songs))
        assertEquals(2L, LyricsMoreSources.neteaseSong(response, meta))
        val sped = LyricsProviders.Meta("Blinding Lights - Sped Up", "The Weeknd", "", 150_500)
        assertEquals(1L, LyricsMoreSources.neteaseSong(response, sped))
    }

    @Test
    fun lyricsPlusSyllablesJoinIntoWords() {
        val rows = JSONArray()
            .put(JSONObject().put("time", 27395).put("duration", 1565).put("text", "I been tryna call")
                .put("syllabus", JSONArray()
                    .put(syl(27395, 154, "I ")).put(syl(27549, 191, "been ")).put(syl(27740, 150, "try"))
                    .put(syl(27890, 187, "na ")).put(syl(28077, 883, "call")))
                .put("element", JSONObject().put("singer", "v1")))
            .put(JSONObject().put("time", 30000).put("duration", 2000).put("text", "Answer")
                .put("syllabus", JSONArray().put(syl(30000, 2000, "Answer")))
                .put("element", JSONObject().put("singer", "v2")))
        val metadata = JSONObject().put("title", "Blinding Lights").put("artist", "The Weeknd")
            .put("sourceUrl", "https://lrc.red/s/USUG11904206")
            .put("agents", JSONObject().put("v1", JSONObject().put("type", "person")).put("v2", JSONObject().put("type", "person")))
        val data = LyricsMoreSources.parseLyricsPlus(JSONObject().put("lyrics", rows).put("metadata", metadata), meta, "USUG11904206")!!
        assertEquals("Syllable", data.getString("mode"))
        assertTrue(data.getBoolean("exactMatch"))
        val first = data.getJSONArray("lines").getJSONObject(0)
        assertEquals("I been tryna call", first.getString("text"))
        assertEquals(5, first.getJSONArray("words").length())
        assertEquals("try", slice(first, first.getJSONArray("words").getJSONObject(2)))
        assertFalse(first.getBoolean("opposite"))
        assertTrue(data.getJSONArray("lines").getJSONObject(1).getBoolean("opposite"))
        // Another ISRC is still a match by name, but not an exact one.
        assertFalse(LyricsMoreSources.parseLyricsPlus(JSONObject().put("lyrics", rows).put("metadata", metadata), meta, "GBAAA0000001")!!.getBoolean("exactMatch"))
    }

    @Test
    fun lyricsPlusRefusesAnotherSong() {
        val rows = JSONArray().put(JSONObject().put("time", 1000).put("duration", 500).put("text", "Hello"))
        val metadata = JSONObject().put("title", "Save Your Tears").put("artist", "The Weeknd")
        assertNull(LyricsMoreSources.parseLyricsPlus(JSONObject().put("lyrics", rows).put("metadata", metadata), meta, null))
        val remix = JSONObject().put("title", "Blinding Lights (Remix)").put("artist", "The Weeknd")
        assertNull(LyricsMoreSources.parseLyricsPlus(JSONObject().put("lyrics", rows).put("metadata", remix), meta, null))
    }

    @Test
    fun betterLyricsNeedsTheSameLength() {
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body dur="3:21.570"><div><p begin="27.395" end="28.960"><span begin="27.395" end="27.549">I</span> <span begin="27.549" end="28.960">call</span></p></div></body></tt>"""
        val data = LyricsMoreSources.parseBetterLyrics(ttml, meta)
        assertNotNull(data)
        assertEquals("BetterLyrics", data!!.getString("source"))
        assertFalse(data.getBoolean("exactMatch"))
        val shorter = LyricsProviders.Meta("Blinding Lights", "The Weeknd", "", 150_000)
        assertNull(LyricsMoreSources.parseBetterLyrics(ttml, shorter))
    }

    @Test
    fun aFailingSourceDoesNotStopTheOthers() {
        LyricsProviders.http = LyricsProviders.Http { throw java.io.IOException("offline") }
        // LyricsPlus says that it was not reached, which the lookup of all sources notes and goes on.
        assertThrows(java.io.IOException::class.java) { LyricsMoreSources.lyricsPlus(meta, null) }
        assertNull(LyricsMoreSources.betterLyrics(meta))
    }

    @Test
    fun paxSenixFindsTheAppleSongAndKeepsWordTiming() {
        val asked = ArrayList<String>()
        var busy = true
        LyricsProviders.http = LyricsProviders.Http { url ->
            asked += url
            when {
                url.startsWith("https://itunes.apple.com/search") -> JSONObject().put("results", JSONArray()
                    .put(apple(1542842761, "Blinding Lights (Remix)", "The Weeknd & ROSALÍA", 216_123))
                    .put(apple(1499378607, "Blinding Lights", "The Weeknd", 200_046))).toString()
                url.startsWith("https://lyrics.paxsenix.org/apple-music/lyrics?id=1499378607") -> {
                    if (busy) { busy = false; throw java.io.IOException("HTTP 503") }
                    JSONObject().put("type", "Syllable").put("ttmlContent", APPLE_TTML)
                        .put("metadata", JSONObject().put("duration", 200_046)).toString()
                }
                else -> null
            }
        }
        val data = LyricsMoreSources.paxSenix(meta)
        assertNotNull(data)
        assertEquals("PaxSenix · Apple Music", data!!.getString("source"))
        assertEquals("Syllable", data.getString("mode"))
        val line = data.getJSONArray("lines").getJSONObject(0)
        assertEquals("I been", line.getString("text"))
        assertEquals(2, line.getJSONArray("words").length())
        assertEquals("(oh)", line.getJSONArray("background").getJSONObject(0).getString("text"))
        assertEquals(2, asked.count { it.contains("paxsenix") })
    }

    @Test
    fun paxSenixRefusesAnotherLength() {
        val response = JSONObject().put("ttmlContent", APPLE_TTML).put("metadata", JSONObject().put("duration", 261_239))
        assertNull(LyricsMoreSources.parsePaxSenix(response, meta))
        val search = JSONObject().put("results", JSONArray().put(apple(1505682603, "Blinding Lights", "The Weeknd", 261_239)))
        assertEquals(0L, LyricsMoreSources.appleSong(search, meta))
    }

    @Test
    fun megalobizPrefersAHandTimedSheetOfTheSameLength() {
        val results = JSONArray()
            .put(sheet(1, "Blinding Lights", "The Weeknd", 199.9, "auto"))
            .put(sheet(2, "Blinding Lights", "The Weeknd", 201.6, "manual"))
            .put(sheet(3, "Blinding Lights", "The Weeknd", 230.0, "manual"))
            .put(sheet(4, "Blinding Lights (Slowed)", "The Weeknd", 200.0, "manual"))
        assertEquals(2L, LyricsMoreSources.megalobizSheet(JSONObject().put("results", results), meta)!!.getLong("id"))
    }

    @Test
    fun megalobizSheetBecomesLineTimingWithItsPage() {
        val body = JSONObject().put("id", 2).put("duration", 201.6).put("url", "https://megalobiz.com/lrc/2/blinding-lights")
            .put("lrc", "[ar:The Weeknd]\n[ti:Blinding Lights]\n[00:00.50]Blinding Lights - The Weeknd\n[00:27.69]I've been tryna call\n[00:29.68]I've been on my own for long enough")
        val data = LyricsMoreSources.parseMegalobiz(body, meta)
        assertNotNull(data)
        assertEquals("Megalobiz", data!!.getString("source"))
        assertEquals("Line", data.getString("mode"))
        assertEquals("https://megalobiz.com/lrc/2/blinding-lights", data.getString("sourceUrl"))
        val lines = data.getJSONArray("lines")
        assertEquals("I've been tryna call", lines.getJSONObject(0).getString("text"))
        assertEquals(27_690L, lines.getJSONObject(0).getLong("start"))
        val lineRows = JSONObject().put("duration", 201.6).put("lines", JSONArray()
            .put(JSONObject().put("time_ms", 27_690).put("text", "I've been tryna call"))
            .put(JSONObject().put("time_ms", 29_680).put("text", "I've been on my own")))
        assertEquals(29_680L, LyricsMoreSources.parseMegalobiz(lineRows, meta)!!.getJSONArray("lines").getJSONObject(1).getLong("start"))
    }

    @Test
    fun biniLyricsFindsAnotherReleaseAndLeavesTheSameCodeToLrcRed() {
        val asked = ArrayList<String>()
        LyricsProviders.http = LyricsProviders.Http { url ->
            asked += url
            when {
                url.startsWith("https://lrc.red/api/v1?") -> JSONObject().put("results", JSONArray()
                    .put(bini("Blinding Lights (Mixed)", 200, "US23A1521198"))
                    .put(bini("Blinding Lights", 200, "USUG11904206"))).toString()
                url == "https://lrc.red/s/USUG11904206.ttml" -> APPLE_TTML
                else -> null
            }
        }
        val other = LyricsMoreSources.biniLyrics(meta, "USUG12000001")
        assertEquals("lrc.red · another release", other!!.getString("source"))
        assertFalse(other.getBoolean("exactMatch"))
        assertEquals("https://lrc.red/s/USUG11904206", other.getString("sourceUrl"))
        asked.clear()
        assertNull(LyricsMoreSources.biniLyrics(meta, "USUG11904206"))
        assertEquals(1, asked.size)
    }

    @Test
    fun theNewSourcesAreListedAndNamed() {
        assertEquals(7, LyricsMoreSources.count())
        assertEquals("PaxSenix", LyricsMoreSources.name(4))
        assertEquals("Megalobiz", LyricsMoreSources.name(5))
        assertEquals("BiniLyrics (lrc.red)", LyricsMoreSources.name(6))
        assertEquals(LyricsMoreSources.IDS.size, LyricsMoreSources.NAMES.size)
        assertEquals(LyricsMoreSources.IDS.size, LyricsMoreSources.DETAILS.size)
    }

    private fun apple(id: Long, name: String, artist: String, length: Long) = JSONObject().put("kind", "song").put("trackId", id)
        .put("trackName", name).put("artistName", artist).put("trackTimeMillis", length)

    private fun sheet(id: Long, title: String, artist: String, seconds: Double, sync: String) = JSONObject().put("id", id)
        .put("title", title).put("artist", artist).put("duration", seconds).put("sync", sync)

    private fun bini(name: String, seconds: Int, isrc: String) = JSONObject().put("track_name", name).put("artist_name", "The Weeknd")
        .put("duration", seconds).put("isrc", isrc).put("lyricsUrl", "https://lrc.red/s/$isrc.ttml")

    private companion object {
        const val APPLE_TTML = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Word"><head><metadata><ttm:agent type="person" xml:id="v1"/></metadata></head><body dur="3:20.046"><div><p begin="27.395" end="28.960" ttm:agent="v1"><span begin="27.395" end="27.549">I</span> <span begin="27.549" end="28.960">been</span><span ttm:role="x-bg"><span begin="28.100" end="28.900">(oh)</span></span></p></div></body></tt>"""
    }

    private fun slice(line: JSONObject, word: JSONObject): String =
        line.getString("text").substring(word.getInt("from"), word.getInt("to"))

    private fun syl(time: Int, duration: Int, text: String) = JSONObject().put("time", time).put("duration", duration).put("text", text)

    private fun song(id: Long, name: String, artist: String, duration: Long) = JSONObject().put("id", id).put("name", name)
        .put("duration", duration).put("artists", JSONArray().put(JSONObject().put("name", artist)))
}
