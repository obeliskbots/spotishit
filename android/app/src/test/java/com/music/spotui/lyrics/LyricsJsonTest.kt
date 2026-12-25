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
package com.music.spotui.lyrics

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [LyricsJson] gives the same documents as writing lyrics out as text and reading them again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LyricsJsonTest {

    private fun words(line: Int) = JSONArray().apply {
        repeat(6) { put(JSONObject().put("text", "word \"$it\" é ♪").put("start", line * 4_000L + it * 500).put("end", line * 4_000L + it * 500 + 480)) }
    }

    private fun lyrics(lines: Int = 40) = JSONObject()
        .put("mode", "Syllable").put("source", "Test").put("bpm", 121.5).put("whole", 3.0).put("none", JSONObject.NULL).put("remote", true)
        .put("timingCheck", JSONObject().put("applied", false).put("slope", 1.0))
        .put(
            "lines",
            JSONArray().apply {
                repeat(lines) {
                    put(
                        JSONObject().put("text", "Line $it").put("start", it * 4_000L).put("end", it * 4_000L + 3_800).put("words", words(it))
                            .put("translation", "Zeile $it")
                            .put("background", JSONArray().put(JSONObject().put("text", "(ah)").put("start", it * 4_000L + 200).put("words", words(it)))),
                    )
                }
            },
        )

    @Test
    fun copiesHoldWhatTheTextHolds() {
        val from = lyrics()
        val throughText = JSONObject(from.toString())
        assertEquals(throughText.toString(), LyricsJson.copy(from).toString())
        assertEquals(throughText.toString(), LyricsJson.copyToLines(from).toString())
        assertTrue(LyricsJson.same(throughText, LyricsJson.copy(from)))
        assertEquals("{}", LyricsJson.copyToLines(JSONObject()).toString())
    }

    @Test
    fun aChangedCopyLeavesTheOriginalAsItWas() {
        val from = lyrics()
        val before = from.toString()

        val whole = LyricsJson.copy(from)
        whole.getJSONArray("lines").getJSONObject(3).getJSONArray("words").getJSONObject(2).put("start", 1)
        whole.getJSONObject("timingCheck").put("applied", true)
        val toLines = LyricsJson.copyToLines(from)
        toLines.put("translationInfo", JSONObject()).getJSONArray("lines").getJSONObject(5).put("text", "other").remove("translation")
        toLines.getJSONArray("lines").put(JSONObject())

        assertEquals(before, from.toString())
    }

    @Test
    fun aDifferenceAnywhereIsSeen() {
        val from = lyrics()
        assertTrue(LyricsJson.same(from, JSONObject(from.toString())))
        assertFalse(LyricsJson.same(from, null))
        assertFalse(LyricsJson.same(from, lyrics(39)))
        val changes = listOf<(JSONObject) -> Unit>(
            { it.put("source", "Other") },
            { it.remove("bpm") },
            { it.put("more", 1) },
            { it.put("none", "x") },
            { it.getJSONArray("lines").getJSONObject(39).getJSONArray("words").getJSONObject(5).put("end", 1) },
            { it.getJSONArray("lines").getJSONObject(0).getJSONArray("background").getJSONObject(0).put("text", "(oh)") },
        )
        changes.forEachIndexed { i, change ->
            val other = LyricsJson.copy(from).also(change)
            assertFalse("change $i", LyricsJson.same(from, other))
            assertFalse("change $i", LyricsJson.same(other, from))
        }
    }

    /** Moving the times and leaving out the translation still work on copies. */
    @Test
    fun movedAndDecoratedLyricsAreCopies() {
        val from = lyrics()
        val before = from.toString()
        val moved = LyricsTiming.transformed(from, 1.0, 250.0)
        assertEquals(4_250L, moved.getJSONArray("lines").getJSONObject(1).getLong("start"))
        assertEquals(4_750L, moved.getJSONArray("lines").getJSONObject(1).getJSONArray("words").getJSONObject(1).getLong("start"))
        val plain = LyricsTranslator.decorate(from, false, "", null, "")!!
        assertFalse(plain.getJSONArray("lines").getJSONObject(1).has("translation"))
        assertEquals(before, from.toString())
    }
}
