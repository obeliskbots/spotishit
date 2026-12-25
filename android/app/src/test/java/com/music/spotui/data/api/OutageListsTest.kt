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
import android.os.SystemClock
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.entity.AlbumPage
import com.music.spotui.drive.online
import java.time.Duration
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers

/** The lists of the app while Spotify's servers fail: what is stored stays, on screen and on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OutageListsTest {
    /** How the server answers. */
    private enum class Server { WORKS, FAILS, EMPTY, HALF }

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks
    private var server = Server.WORKS

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySession.changeSession(context, "cookie-outage-${System.nanoTime()}", "")
        HomeCache.clear(context)
        HomeCache.forgetCatalogForTest()
        AlbumPageCache.clear()
        ArtistPageCache.clear()
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                if (server == Server.FAILS) throw Spotify.SpotifyException(503, "GraphQL error 503")
                return Json.parseToJsonElement(answer(operationName, variables)).jsonObject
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

    private fun answer(operation: String, variables: JsonObject): String {
        val offset = variables["offset"]?.jsonPrimitive?.int ?: 0
        val rows = if (server == Server.WORKS && offset == 0) rows(operation, variables.toString()) else emptyList()
        val number = if (server == Server.HALF) "" else """"totalCount":${if (server == Server.WORKS) rows.size else 0},"""
        val page = """{$number"items":[${rows.joinToString(",")}]}"""
        return when (operation) {
            "fetchLibraryTracks" -> """{"data":{"me":{"library":{"tracks":$page}}}}"""
            "libraryV3" -> """{"data":{"me":{"libraryV3":$page}}}"""
            "fetchPlaylist" -> """{"data":{"playlistV2":{"content":$page}}}"""
            "home" -> """{"data":{"home":{"sectionContainer":{"sections":$page}}}}"""
            "getAlbum" -> if (server == Server.EMPTY) """{"data":{}}""" else """{"data":{"albumUnion":{"name":"Album","tracksV2":$page}}}"""
            else -> throw java.io.IOException("not part of the test: $operation")
        }
    }

    private fun rows(operation: String, variables: String): List<String> = when (operation) {
        "fetchLibraryTracks" -> (1..3).map { """{"addedAt":{"isoString":"2026-12-01T00:00:00Z"},"track":{"_uri":"${uri(it)}","data":${song(it)}}}""" }
        "fetchPlaylist" -> (1..3).map { """{"uid":"u$it","itemV2":{"data":${song(it)}}}""" }
        "getAlbum" -> (1..3).map { """{"track":${song(it)}}""" }
        "home" -> listOf(
            """{"data":{"__typename":"Section","title":{"transformedLabel":"For you"}},"sectionItems":{"items":[{"content":{"__typename":"AlbumResponseWrapper",
                "data":{"__typename":"Album","uri":"spotify:album:al1","name":"Album"}}}]}}""",
        )
        else -> when {
            "Playlists" in variables -> listOf(entry("Playlist", "playlist:pl1"))
            "Artists" in variables -> listOf(entry("Artist", "artist:ar1"))
            else -> listOf(entry("Album", "album:al1"))
        }
    }

    private fun entry(kind: String, address: String) =
        """{"item":{"__typename":"${kind}ResponseWrapper","_uri":"spotify:$address","data":{"__typename":"$kind","uri":"spotify:$address","name":"$kind","profile":{"name":"$kind"}}}}"""

    private fun song(number: Int) = """{"__typename":"Track","uri":"${uri(number)}","name":"Song $number","duration":{"totalMilliseconds":200000},"trackDuration":{"totalMilliseconds":200000}}"""

    private fun uri(number: Int) = "spotify:track:${"%022d".format(number)}"

    /** The lists by name, each as the names the app shows after it asked the server. */
    private val lists: Map<String, () -> List<String>> = mapOf(
        "Liked Songs" to {
            HomeCache.invalidateLikedSongs(context, HomeCache.accountCacheKey(context))
            names(runBlocking { Api(context).getLikedSongs().last() }) { it.title }
        },
        "a playlist" to {
            HomeCache.invalidatePlaylist(context, "p1")
            names(runBlocking { Api(context).getPlaylistSongs("p1").last() }) { it.title }
        },
        "Your Library" to {
            names(runBlocking { Api(context).getLibrary(force = true).last() }) { it.name }.filter { it == "Album" || it == "Playlist" }
        },
        "followed artists" to { runBlocking { Api(context).getFollowedArtists(force = true).last() }.map { it.name } },
        "Home" to {
            when (val home = runBlocking { Api(context).getHomeFeed(force = true).last() }) {
                is Response.Success -> home.data.sections.map { it.title }
                else -> listOf("$home")
            }
        },
    )

    private fun <T> names(answer: Response<List<T>>, name: (T) -> String): List<String> =
        (answer as? Response.Success)?.data?.map(name) ?: listOf("$answer")

    @Test
    fun whatIsStoredStaysWhateverAFailingServerAnswers() {
        val stored = lists.mapValues { (_, read) -> read() }
        for ((name, shown) in stored) assertTrue("$name: $shown", shown.isNotEmpty())
        val lost = ArrayList<String>()
        for (failing in listOf(Server.FAILS, Server.HALF, Server.EMPTY)) {
            server = failing
            for ((name, read) in lists) if (read() != stored[name]) lost += "$name, server $failing"
            // The app starts again: the lists come from the phone.
            ReflectionHelpers.callInstanceMethod<Unit>(HomeCache, "dropMemoryLocked")
            HomeCache.forgetCatalogForTest()
            for ((name, read) in lists) if (read() != stored[name]) lost += "$name after a start, server $failing"
        }
        assertEquals(emptyList<String>(), lost)
    }

    @Test
    fun aListThatIsReallyEmptyIsBelievedLater() {
        val liked = lists.getValue("Liked Songs")
        assertEquals(3, liked().size)
        server = Server.EMPTY
        assertEquals("a first empty answer", 3, liked().size)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
        assertEquals("a second one, minutes later", emptyList<String>(), liked())
    }

    /** Two single empty answers, with the list found unchanged between them, do not empty it. */
    @Test
    fun anEmptyAnswerIsForgottenOnceTheListIsFoundUnchanged() {
        for (name in listOf("Liked Songs", "a playlist")) {
            val read = lists.getValue(name)
            server = Server.WORKS
            assertEquals(name, 3, read().size)
            server = Server.EMPTY
            assertEquals(name, 3, read().size)
            server = Server.WORKS
            assertEquals(name, 3, read().size)
            ShadowSystemClock.advanceBy(Duration.ofMinutes(6))
            server = Server.EMPTY
            assertEquals("$name: the first empty answer of another outage", 3, read().size)
        }
    }

    @Test
    fun anAlbumPageThatFailedOffersAnotherTry() {
        fun page(): Response<AlbumPage> = runBlocking { Api(context).getAlbumPage("Album", "Artist", "al1").last() }
        for (failing in listOf(Server.FAILS, Server.HALF)) {
            server = failing
            assertTrue("server $failing: ${page()}", page() is Response.Error)
        }
        server = Server.WORKS
        assertEquals(3, (page() as Response.Success).data.songs.size)
    }

    @Test
    fun anArtistWhoseSearchFailedIsNotOneWithoutSongs() {
        server = Server.FAILS
        val songs = runBlocking { Api(context).getArtistSongs("Artist").last() }
        assertTrue("$songs", songs is Response.Error)
    }

    @Test
    fun anEmptyAnswerCountsOnlyAfterALaterOne() {
        val key = "list ${SystemClock.elapsedRealtimeNanos()}"
        assertTrue("nothing is stored", EmptyAnswers.believed(key, empty = true, stored = false))
        assertTrue("the list has entries", EmptyAnswers.believed(key, empty = false, stored = true))
        assertEquals(false, EmptyAnswers.believed(key, empty = true, stored = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(EmptyAnswers.APART_MS - 1_000L))
        assertEquals(false, EmptyAnswers.believed(key, empty = true, stored = true))
        // An answer with entries in between: the count begins anew.
        assertTrue(EmptyAnswers.believed(key, empty = false, stored = true))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        assertEquals(false, EmptyAnswers.believed(key, empty = true, stored = true))
        ShadowSystemClock.advanceBy(Duration.ofMillis(EmptyAnswers.APART_MS))
        assertTrue(EmptyAnswers.believed(key, empty = true, stored = true))
    }
}
