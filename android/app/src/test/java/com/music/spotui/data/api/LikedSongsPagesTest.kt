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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Liked Songs in pages, when Spotify lists a row without a song in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikedSongsPagesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks

    /** The songs of the library, the newest first; null is a row without a song. */
    private var library = emptyList<Int?>()
    private val offsets = ArrayList<Int>()

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        // An account of its own for each test, so none finds the list another one stored.
        SpotifySession.changeSession(context, "cookie-liked-pages-${System.nanoTime()}", "")
        HomeCache.forgetCatalogForTest()
        HomeCache.clear(context)
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                if (operationName != "fetchLibraryTracks") throw java.io.IOException("not part of the test")
                val offset = variables.getValue("offset").jsonPrimitive.int
                val limit = variables.getValue("limit").jsonPrimitive.int
                if (limit > 1) offsets += offset
                return answer(library.drop(offset).take(limit))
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

    private fun answer(rows: List<Int?>): JsonObject {
        val items = rows.joinToString(",") { song ->
            if (song == null) """{"addedAt":{"isoString":"2026-12-01T00:00:00Z"},"track":{"_uri":"spotify:track:gone"}}"""
            else """{"addedAt":{"isoString":"2026-12-01T00:00:00Z"},"track":{"_uri":"${uri(song)}","data":{"__typename":"Track","name":"Song $song","duration":{"totalMilliseconds":200000}}}}"""
        }
        return Json.parseToJsonElement(
            """{"data":{"me":{"library":{"tracks":{"totalCount":${library.size},"items":[$items]}}}}}""",
        ).jsonObject
    }

    private fun uri(song: Int) = "spotify:track:${"%022d".format(song)}"

    private fun titles(): List<String> = runBlocking {
        (Api(context).getLikedSongs().last() as Response.Success).data.map { it.title }
    }

    @Test
    fun everySongIsListedOnceAroundARowWithoutASong() {
        library = (1..120).map { if (it == 10) null else it }
        assertEquals((1..120).filter { it != 10 }.map { "Song $it" }, titles())
        assertEquals(listOf(0, 50, 100), offsets)
    }

    @Test
    fun aPageOfRowsWithoutSongsDoesNotEndTheList() {
        library = (1..120).map { if (it in 51..100) null else it }
        assertEquals(((1..50) + (101..120)).map { "Song $it" }, titles())
    }

    @Test
    fun theUnchangedEndOfTheListIsNotRequestedAgain() {
        library = (1..120).toList()
        titles()
        offsets.clear()
        library = listOf(121) + (1..120)
        HomeCache.invalidateLikedSongs(context, HomeCache.accountCacheKey(context))
        assertEquals(listOf(121) + (1..120), titles().map { it.substringAfter(' ').toInt() })
        assertEquals(listOf(0), offsets)
    }

    @Test
    fun aListWithARowWithoutASongIsNotReadAgainWhileItIsUnchanged() {
        library = (1..120).map { if (it == 10) null else it }
        titles()
        offsets.clear()
        val catalog = HomeCache.persistent(context)
        val key = HomeCache.accountCacheKey(context)
        catalog.saveLikedSongsMeta(key, 1L, catalog.likedSongsSignature(key))
        assertEquals(119, titles().size)
        assertEquals("only the first row is asked for", emptyList<Int>(), offsets)
    }
}
