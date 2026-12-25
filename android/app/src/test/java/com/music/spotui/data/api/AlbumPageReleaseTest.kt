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

package com.music.spotui.data.api

import android.app.Application
import android.content.Context
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.drive.online
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Which release the page of an album shows: the one it was opened with, the one a song is from, or,
 * when a release has left the catalog, the one that took its place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumPageReleaseTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks
    private val asked = ArrayList<String>()

    /** The releases of the catalog by id: name, artist and songs. Those left out are answered like an unknown id. */
    private val releases = linkedMapOf(
        "single" to Triple("Blue", "Ada", listOf("s1")),
        "album" to Triple("Blue", "Ada", listOf("a1", "a2", "a3")),
        "other" to Triple("Blue", "Somebody Else", listOf("o1")),
    )
    private var connection = true

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySession.changeSession(context, "cookie-album-release", "")
        AlbumPageCache.clear()
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                asked += operationName
                if (!connection) throw java.io.IOException("connection lost")
                return Json.parseToJsonElement(
                    when (operationName) {
                        "getAlbum" -> album(variables.getValue("uri").jsonPrimitive.content.substringAfterLast(":"))
                        "searchDesktop" -> search()
                        "decorateContextTracks" -> song(variables.getValue("uris").toString())
                        else -> error(operationName)
                    },
                ).jsonObject
            }
        }
    }

    @After
    fun tearDown() {
        Spotify.hooks = defaultHooks
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifySession.changeSession(context, "", "")
        AlbumPageCache.clear()
        Spotify.accessToken = null
    }

    private fun album(id: String): String {
        val (name, _, songs) = releases[id] ?: return """{"data":{"albumUnion":{"__typename":"NotFound"}}}"""
        val rows = songs.joinToString(",") { """{"track":{"uri":"spotify:track:$it","name":"$it"}}""" }
        return """{"data":{"albumUnion":{"name":"$name","tracksV2":{"totalCount":${songs.size},"items":[$rows]}}}}"""
    }

    private fun search(): String {
        val rows = releases.entries.joinToString(",") { (id, release) ->
            """{"__typename":"AlbumResponseWrapper","data":{"__typename":"Album","uri":"spotify:album:$id","name":"${release.first}",
               "artists":{"items":[{"uri":"spotify:artist:x","profile":{"name":"${release.second}"}}]}}}"""
        }
        return """{"data":{"searchV2":{"albumsV2":{"items":[$rows]}}}}"""
    }

    private fun song(uris: String): String {
        val (id, release) = releases.entries.first { (_, release) -> release.third.any { it in uris } }
        val song = release.third.first { it in uris }
        return """{"data":{"tracks":[{"__typename":"Track","uri":"spotify:track:$song","name":"$song",
            "albumOfTrack":{"uri":"spotify:album:$id","name":"${release.first}"}}]}}"""
    }

    private fun open(id: String): Response<AlbumPage> = runBlocking { Api(context).getAlbumPage("Blue", "Ada", id).last() }

    private fun shown(id: String): String = (open(id) as Response.Success).data.details.id

    @Test
    fun `a release that left the catalog is followed by its namesake`() {
        assertEquals("single", shown("left the catalog"))
        releases.keys.removeAll(setOf("single", "album"))
        AlbumPageCache.clear()
        assertTrue("another artist's album is no successor", (open("left the catalog") as Response.Success).data.songs.isEmpty())
    }

    @Test
    fun `a release that is there takes one request`() {
        assertEquals("album", shown("album"))
        assertEquals(listOf("getAlbum"), asked)
    }

    @Test
    fun `without a connection the page says so`() {
        connection = false
        assertTrue(open("album") is Response.Error)
        assertEquals(listOf("getAlbum"), asked)
    }

    @Test
    fun `a song leads to its own release and not to a single of that name`() {
        assertEquals("album", shown(AlbumPageCache.ofSong("a2")))
        assertEquals(listOf("decorateContextTracks", "getAlbum"), asked)
        assertEquals("single", shown(AlbumPageCache.ofSong("s1")))
        asked.clear()
        assertEquals("album", shown(AlbumPageCache.ofSong("a2")))
        assertEquals("an album opened before is there at once", emptyList<String>(), asked)
    }
}
