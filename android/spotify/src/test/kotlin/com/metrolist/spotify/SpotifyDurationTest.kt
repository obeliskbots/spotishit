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

import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SpotifyDurationTest {
    @Test fun parsesGqlTrackDurations() {
        val parse = Spotify::class.java.getDeclaredMethod("parseGqlTrack", JsonObject::class.java,
            com.metrolist.spotify.models.SpotifySimpleAlbum::class.java, String::class.java)
        parse.isAccessible = true
        for ((field, expected) in listOf(
            "\"trackDuration\":{\"totalMilliseconds\":291933}" to 291933,
            "\"duration\":{\"totalMilliseconds\":123456}" to 123456,
            "\"durationMs\":234567" to 234567,
            "\"duration_ms\":345678" to 345678,
            "\"duration\":210" to 210000,
            "\"durationMs\":0" to 0,
        )) {
            val data = Json.parseToJsonElement("{$field}").jsonObject
            assertEquals(expected, (parse.invoke(Spotify, data, null, null) as SpotifyTrack).durationMs)
        }
    }

    @Test fun parsesRestDuration() {
        val track = Json { ignoreUnknownKeys = true }.decodeFromString<SpotifyTrack>(
            """{"id":"id","name":"title","artists":[],"duration_ms":123456}"""
        )
        assertEquals(123456, track.durationMs)
    }
}
