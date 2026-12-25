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

import com.metrolist.spotify.models.SpotifyHomeFeedItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Reads a row of the Home feed in the shape the service sends it. */
class SpotifyHomeRowTest {
    private fun row(vararg entries: String) = HomeCatalog.parseHomeSection(
        Json.parseToJsonElement(
            """{"uri":"spotify:section:1","data":{"__typename":"HomeShortsSectionData"},
                "sectionItems":{"totalCount":${entries.size},"items":[${entries.joinToString(",")}]}}""",
        ).jsonObject,
    )!!.items

    private val album = """{"uri":"spotify:album:a","content":{"__typename":"AlbumResponseWrapper",
        "data":{"__typename":"Album","uri":"spotify:album:a","name":"Faith"}}}"""

    @Test
    fun likedSongsIsReadFromItsAddress() {
        val own = """{"uri":"spotify:user:some:one:collection","content":{"__typename":"UnknownType"}}"""
        val short = """{"uri":"spotify:collection:tracks","content":{"__typename":"UnknownType"}}"""
        assertEquals(
            listOf("spotify:album:a", "spotify:user:some:one:collection", "spotify:collection:tracks"),
            row(album, own, short).map { it.uri },
        )
        assertEquals(1, row(own).filterIsInstance<SpotifyHomeFeedItem.LikedSongs>().size)
    }

    @Test
    fun aPlaylistSaysWhatItIsAboutAndElseWhoMadeIt() {
        fun playlist(description: String, owner: String) = """{"uri":"spotify:playlist:p","content":{"__typename":"PlaylistResponseWrapper",
            "data":{"__typename":"Playlist","uri":"spotify:playlist:p","name":"Mix","description":"$description",
            "ownerV2":{"data":{"name":"$owner"}},"attributes":[{"key":"madeFor.username","value":"listener"}]}}}"""
        fun about(description: String, owner: String) = (row(playlist(description, owner)).single() as SpotifyHomeFeedItem.Playlist).about
        assertEquals("With Muse, Queen and more", about("With <a href=spotify:artist:1>Muse</a>, Queen and more", "Spotify"))
        assertEquals("Playlist • Spotify", about("", "Spotify"))
        assertEquals("Playlist", about("", ""))
    }

    @Test
    fun otherUnknownEntriesAreLeftOut() {
        val other = """{"uri":"spotify:user:someone:playlist:1","content":{"__typename":"UnknownType"}}"""
        val nameless = """{"content":{"__typename":"UnknownType"}}"""
        assertEquals(1, row(album, other, nameless).size)
    }
}
