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

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checks that catalog HTML descriptions keep their line breaks as plain text. */
class SpotifyPlainTextTest {
    @Test
    fun blockTagsAndABoldLeadInStartNewLines() {
        assertEquals(
            "Read by Dan Stevens\nThe most widely read mystery.",
            plainText("<b>Read by Dan Stevens</b>The most widely read mystery.").trim(),
        )
        assertEquals(
            "Read by Dan Stevens\nThe most widely read mystery.",
            plainText("Read by Dan Stevens<p>The most widely read mystery.</p>").trim(),
        )
        assertEquals("One\nTwo", plainText("<p>One</p><p>Two</p>").trim())
        // Bold words later in the text stay in their sentence.
        assertEquals("A test with bold words.", plainText("A test with <b>bold</b> words.").trim())
    }

    @Test
    fun anArtistsBiographyIsReadWithoutItsMarks() = runBlocking {
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject =
                Json.parseToJsonElement(
                    """{"data":{"artistUnion":{"profile":{"name":"Singer","biography":{"text":
                    "R&amp;B singer, known from <a href=\"spotify:artist:a2\">Others</a>.<br>It&#39;s true."}}}}}""",
                ).jsonObject
        }
        try {
            assertEquals("R&B singer, known from Others.\nIt's true.", Spotify.artistOverview("a1").getOrThrow().biography)
        } finally {
            Spotify.hooks = SpotifyHooks.None
        }
    }
}
