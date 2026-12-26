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
import com.music.spotui.drive.online
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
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

/** Playlists in pages, when Spotify lists a row without a song in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistPagesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks
    private val limits = ArrayList<Int>()
    private var revisionId: String? = null
    private var secondRow: String = "null"

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySession.changeSession(context, "cookie-playlist-pages", "")
        HomeCache.forgetCatalogForTest()
        HomeCache.clear(context)
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                if (operationName != "fetchPlaylist") throw java.io.IOException("not part of the test")
                val limit = variables.getValue("limit").jsonPrimitive.int
                limits += limit
                // The address of a row without a song is looked up in a request of its own, which needs a token.
                Spotify.accessToken = null
                Spotify.publicAccessToken = null
                val rows = listOf(SONG, secondRow).take(limit).joinToString(",")
                val revisionField = revisionId?.let { """"revisionId":"$it",""" }.orEmpty()
                return Json.parseToJsonElement("""{"data":{"playlistV2":{$revisionField"content":{"totalCount":2,"items":[$rows]}}}}""").jsonObject
            }
        }
    }

    @After
    fun tearDown() {
        Spotify.hooks = defaultHooks
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
    }

    private fun titles(): List<String> = runBlocking {
        when (val answer = Api(context).getPlaylistSongs(ID).last()) {
            is Response.Success -> answer.data.map { it.title }
            else -> error(answer.toString())
        }
    }

    @Test
    fun aListWithARowWithoutASongIsNotReadAgainWhileItIsUnchanged() {
        assertEquals(listOf("Song"), titles())
        limits.clear()
        val catalog = HomeCache.persistent(context)
        val key = HomeCache.accountCacheKey(context)
        catalog.savePlaylistMeta(key, ID, 1L, catalog.playlistSignature(key, ID), false)
        assertEquals(listOf("Song"), titles())
        assertEquals("only the first row is asked for", listOf(1), limits)
    }

    @Test
    fun aChangedRevisionIdRefreshesEvenWhenCountAndFirstRowMatch() {
        revisionId = "rev-1"
        secondRow = song("0000000000000000000002", "u2", "Old")
        assertEquals(listOf("Song", "Old"), titles())

        val catalog = HomeCache.persistent(context)
        val key = HomeCache.accountCacheKey(context)

        limits.clear()
        catalog.savePlaylistMeta(key, ID, 1L, catalog.playlistSignature(key, ID), false)
        assertEquals(listOf("Song", "Old"), titles())
        assertEquals("unchanged revisionId only asks for the first row", listOf(1), limits)

        limits.clear()
        revisionId = "rev-2"
        secondRow = song("0000000000000000000003", "u3", "New")
        catalog.savePlaylistMeta(key, ID, 1L, catalog.playlistSignature(key, ID), false)
        assertEquals(listOf("Song", "New"), titles())
        assertTrue("changed revisionId triggers a full read after the probe, got $limits", limits.size == 2 && limits[0] == 1 && limits[1] > 1)
    }

    private companion object {
        const val ID = "37i9dQZF1DX0000pagetest"
        const val SONG = """{"uid":"u1","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:0000000000000000000001","name":"Song","trackDuration":{"totalMilliseconds":200000}}}}"""

        fun song(id: String, uid: String, name: String): String =
            """{"uid":"$uid","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:$id","name":"$name","trackDuration":{"totalMilliseconds":200000}}}}"""
    }
}
