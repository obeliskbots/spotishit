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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An answer of a server in trouble that lacks a part is a failure, not an empty or a complete list. */
class HalfAnswersTest {
    private fun answers(vararg answers: Pair<String, String>) {
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject =
                Json.parseToJsonElement(answers.toMap().getValue(operationName)).jsonObject

            override fun networkAllowed(): Boolean = false
        }
    }

    @After
    fun putBack() {
        Spotify.hooks = SpotifyHooks.None
    }

    @Test
    fun aListWithoutItsNumberIsNotEmpty() = runBlocking {
        answers(
            "fetchLibraryTracks" to """{"data":{"me":{"library":{"tracks":{"items":[]}}}}}""",
            "fetchPlaylist" to """{"data":{"playlistV2":{"content":{"items":[]}}}}""",
            "libraryV3" to """{"data":{"me":{"libraryV3":{"items":[]}}}}""",
        )
        assertServerFailure(Spotify.likedSongs())
        assertServerFailure(Spotify.playlistTracks("p1"))
        assertServerFailure(Spotify.myAlbums())
        assertServerFailure(Spotify.myPlaylists())
    }

    @Test
    fun aPageWithoutRowsDoesNotEndAListThatGoesOn() = runBlocking {
        answers(
            "fetchLibraryTracks" to """{"data":{"me":{"library":{"tracks":{"totalCount":120,"items":[]}}}}}""",
            "fetchPlaylist" to """{"data":{"playlistV2":{"content":{"totalCount":120,"items":[]}}}}""",
        )
        assertServerFailure(Spotify.likedSongs(offset = 50))
        assertServerFailure(Spotify.playlistTracks("p1", offset = 100))
        assertEquals("the page after the last song", 120, Spotify.likedSongs(offset = 120).getOrThrow().total)
    }

    @Test
    fun anEmptyListIsStillEmpty() = runBlocking {
        answers("fetchPlaylist" to """{"data":{"playlistV2":{"content":{"totalCount":0,"items":[]}}}}""")
        assertEquals(0, Spotify.playlistTracks("p1").getOrThrow().total)
    }

    @Test
    fun anAlbumWithoutItsSongsIsNotOneThatLeftTheCatalog() = runBlocking {
        answers("getAlbum" to """{"data":{"albumUnion":{"name":"Album","tracksV2":{"totalCount":12,"items":[]}}}}""")
        assertServerFailure(Spotify.album("al1"))
        answers("getAlbum" to """{"data":{"albumUnion":{"name":"Album"}}}""")
        assertServerFailure(Spotify.album("al1"))
    }

    /** Only an anonymous token says that the cookie is no longer valid; the account is kept otherwise. */
    @Test
    fun anAnswerWithoutATokenDoesNotEndTheSession() {
        fun status(body: String) = (runCatching { SpotifyAuth.readSessionToken(body) }.exceptionOrNull() as Spotify.SpotifyException).statusCode
        assertEquals(500, status("""{"accessToken":"","accessTokenExpirationTimestampMs":0,"isAnonymous":true}"""))
        assertEquals(401, status("""{"accessToken":"abc","accessTokenExpirationTimestampMs":1,"isAnonymous":true}"""))
        assertEquals("abc", SpotifyAuth.readSessionToken("""{"accessToken":"abc","accessTokenExpirationTimestampMs":1}""").accessToken)
    }

    private fun assertServerFailure(answer: Result<*>) {
        val error = answer.exceptionOrNull() as? Spotify.SpotifyException
        assertTrue("$answer", error != null && error.statusCode in 500..599)
    }
}
