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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Answers with an entry that is null, or a value of another kind than usual, are read as far as they go. */
class DamagedAnswersTest {
    private val messages = ArrayList<String>()

    private fun answers(vararg answers: Pair<String, String>) {
        Spotify.logger = { _, message -> messages += message }
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject): JsonObject =
                Json.parseToJsonElement(answers.toMap().getValue(operationName)).jsonObject

            override fun networkAllowed(): Boolean = false
        }
    }

    @After
    fun putBack() {
        Spotify.hooks = SpotifyHooks.None
        Spotify.logger = null
    }

    @Test
    fun aNullEntryDoesNotCostTheOtherEntries() = runBlocking {
        val song = """{"__typename":"Track","uri":"spotify:track:t1","name":"Song","artists":{"items":[null,{"uri":"spotify:artist:a1","profile":{"name":"Singer"}}]}}"""
        val album = """{"__typename":"Album","uri":"spotify:album:al1","name":"Album","coverArt":{"sources":[null,{"url":"cover.jpg"}]}}"""
        answers(
            "getAlbum" to """{"data":{"albumUnion":{"name":"Album","tracksV2":{"totalCount":2,"items":[null,{"track":$song}]}}}}""",
            "searchDesktop" to """{"data":{"searchV2":{"albumsV2":{"items":[null,{"__typename":"AlbumResponseWrapper","data":$album}]}}}}""",
            "home" to """{"data":{"home":{"sectionContainer":{"sections":{"items":[null,{"data":{"__typename":"Section"},
                "sectionItems":{"items":[null,{"content":{"__typename":"AlbumResponseWrapper","data":$album}}]}}]}}}}}""",
            "libraryV3" to """{"data":{"me":{"libraryV3":{"totalCount":2,"items":[null,
                {"item":{"__typename":"AlbumResponseWrapper","_uri":"spotify:album:al1","data":$album}}]}}}}""",
            "fetchLibraryTracks" to """{"data":{"me":{"library":{"tracks":{"totalCount":2,"items":[null,{"track":{"data":$song}}]}}}}}""",
            "queryArtistDiscographyAll" to """{"data":{"artistUnion":{"discography":{"all":{"totalCount":2,"items":[null,{"releases":{"items":[$album]}}]}}}}}""",
        )

        val tracks = Spotify.album("al1").getOrThrow().tracks!!.items
        assertEquals(listOf("Song"), tracks.map { it.name })
        assertEquals(listOf("Singer"), tracks.single().artists.map { it.name })
        assertEquals(listOf("cover.jpg"), Spotify.search("q").getOrThrow().albums!!.items.single().images.map { it.url })
        assertEquals(1, Spotify.home().getOrThrow().sections.single().items.size)
        assertEquals(listOf("Song"), Spotify.likedSongs().getOrThrow().items.map { it.track.name })
        assertEquals(listOf("al1"), Spotify.artistDiscography("a1").getOrThrow().map { it.id })
        val library = Spotify.myAlbums().getOrThrow()
        assertEquals(listOf("al1"), library.items.map { it.id })
        assertEquals("The next page starts after both entries", 2, library.consumedCount)
    }

    @Test
    fun aNullRowOfAPlaylistKeepsItsPlace() = runBlocking {
        val song = """{"uid":"u1","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:t1","name":"Song"}}}"""
        answers("fetchPlaylist" to """{"data":{"playlistV2":{"content":{"totalCount":2,"items":[null,$song]}}}}""")
        assertEquals(listOf(null, "Song"), Spotify.playlistTracks("p1").getOrThrow().items.map { it.track?.name })
    }

    @Test
    fun anArtistsPageShowsWithoutTheNumbersThatCannotBeRead() = runBlocking {
        answers(
            "queryArtistOverview" to """{"data":{"artistUnion":{"profile":{"name":"Singer","verified":{}},"stats":{"monthlyListeners":[1]},
                "discography":{"topTracks":{"items":[{"track":{"uri":"spotify:track:t1","name":"Song","playcount":{}}}]}}}}}""",
        )
        val artist = Spotify.artistOverview("a1").getOrThrow()
        assertEquals("Singer", artist.name)
        assertFalse(artist.verified)
        assertNull(artist.monthlyListeners)
        assertEquals("Song", artist.topTracks.single().track.name)
        assertNull(artist.topTracks.single().playcount)
    }

    @Test
    fun aShowAndItsEpisodesOpenWithoutTheNumbersThatCannotBeRead() = runBlocking {
        answers(
            "queryShowMetadataV2" to """{"data":{"podcastUnionV2":{"uri":"spotify:show:s1","name":"Show","rating":{"averageRating":{"average":{}}}}}}""",
            "getEpisodeOrChapter" to """{"data":{"episodeUnionV2":{"uri":"spotify:episode:e1","name":"Episode","duration":{"totalMilliseconds":{}}}}}""",
        )
        assertNull(Spotify.showDetails("s1").getOrThrow().rating)
        assertEquals(0L, Spotify.episodeDetails("e1").getOrThrow().durationMs)
    }

    @Test
    fun aPictureWithAnUnreadableWidthDoesNotHideWhoAddedASong() {
        val item = """{"uid":"u1","itemV2":{"_uri":"spotify:track:t1"},"addedBy":{"data":{"__typename":"User","name":"Friend",
            "avatar":{"sources":[{"url":"large.jpg","width":[640]},{"url":"small.jpg","width":64}]}}}}"""
        val items = Json.parseToJsonElement("""{"items":[$item]}""").jsonObject.arr("items")!!
        assertEquals("small.jpg", PlaylistCatalog.parsePlaylistAdders(items).single().image)
    }

    @Test
    fun rowsWithoutAnAddressAreNotLookedUpWithoutAToken() = runBlocking {
        answers("fetchPlaylist" to """{"data":{"playlistV2":{"content":{"totalCount":1,"items":[{"uid":"u1","itemV2":{"data":{"__typename":"NotFound"}}}]}}}}""")
        assertEquals(1, Spotify.playlistTracks("p1").getOrThrow().items.size)
        assertEquals("No request was tried", emptyList<String>(), messages.filter { it.startsWith("playlist-items") })
    }
}
