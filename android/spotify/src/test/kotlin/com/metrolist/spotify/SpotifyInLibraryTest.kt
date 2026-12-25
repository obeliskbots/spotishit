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

package com.metrolist.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Reads the answer to which albums and artists are in the library, in the shape the web player reads. */
class SpotifyInLibraryTest {
    private fun read(answer: String, count: Int) = LibraryCatalog.parseInLibrary(Json.parseToJsonElement(answer).jsonObject, count)

    @Test
    fun everyEntityKeepsItsPlace() {
        val answer = """{"data":{"lookup":[{"data":{"__typename":"Artist","saved":true}},
            {"__typename":"UnknownType"},{"data":{"saved":false}},{"data":null}]}}"""
        assertEquals(listOf(true, false, false, false), read(answer, 4))
    }

    @Test
    fun anAnswerThatDoesNotFitTheQuestionIsAnError() {
        assertThrows(Spotify.SpotifyException::class.java) { read("""{"data":{"lookup":[]}}""", 1) }
        assertThrows(Spotify.SpotifyException::class.java) { read("""{"data":{}}""", 1) }
    }
}
