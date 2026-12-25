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

package com.music.spotui.additions

import com.metrolist.innertube.models.Album
import com.metrolist.innertube.models.Artist
import com.metrolist.innertube.models.SongItem
import com.music.spotui.library.ServerDownload
import com.music.spotui.library.ServerLibrary
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.registry.ProviderDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The addresses that tie a song to its engine, and the rows made of what an engine finds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class EngineSongsTest {
    @Test
    fun `an address names its engine`() {
        val upload = EngineSongs.youTubeAddress("dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", EngineSongs.youTubeId(upload))
        assertEquals(ProviderDefaults.YOUTUBE_ID, EngineSongs.sourceOf(upload))
        assertEquals(ProviderDefaults.YOUTUBE_ID, EngineSongs.engineOf(upload))
        val onServer = ServerLibrary.queryOf("plugin.server", "folder/song.flac")
        assertNull("the library call streams it, not the source order", EngineSongs.sourceOf(onServer))
        assertEquals("plugin.server", EngineSongs.engineOf(onServer))
        for (other in listOf(null, "", "spotify:track:4uLU6hMCjMI75M1A2tKUQC", "https://music.youtube.com/watch?v=")) {
            assertNull(EngineSongs.engineOf(other))
        }
    }

    @Test
    fun `a video of YouTube plays from the same source as an upload of YouTube Music`() {
        val video = EngineSongs.videoAddress("dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", EngineSongs.youTubeId(video))
        assertEquals(ProviderDefaults.YOUTUBE_ID, EngineSongs.engineOf(video))
        assertEquals("the form every version of the source knows", EngineSongs.youTubeAddress("dQw4w9WgXcQ"), EngineSongs.sourceAddress(video))
        assertEquals(listOf(true, false), listOf(video, EngineSongs.youTubeAddress("a")).map(EngineSongs::isVideo))
    }

    @Test
    fun `a song of a catalog plays from its extension, one that is only described from any source`() {
        val own = EngineSongs.catalogAddress("plugin.qobuz", "42/a")
        assertEquals("plugin.qobuz", EngineSongs.sourceOf(own))
        assertEquals("plugin.qobuz", EngineSongs.engineOf(own))
        assertEquals("catalog:plugin.qobuz/42/a", EngineSongs.sourceAddress(own))
        val described = EngineSongs.catalogAddress(EngineSongs.APPLE_MUSIC, "42")
        assertNull(EngineSongs.sourceOf(described))
        assertNull(EngineSongs.sourceAddress(described))
        assertEquals(EngineSongs.APPLE_MUSIC, EngineSongs.engineOf(described))
        assertEquals(listOf(false, true), listOf(own, described).map(EngineSongs::isDescribed))
        for (broken in listOf("catalog:", "catalog:x", "catalog:x/", "catalog:/1")) assertNull(broken, EngineSongs.engineOf(broken))
    }

    @Test
    fun `the mark stands for the first word of a music service`() {
        assertEquals(
            listOf("Music", "Music", "YouTube", "Qobuz", "Musicbox"),
            listOf("YouTube Music", "Apple Music", "YouTube", "Qobuz", "Musicbox").map(EngineNames::besideMark),
        )
    }

    @Test
    fun `the Apple Music catalog lists a recording once`() {
        fun row(id: Int, title: String, ms: Int, album: String) = """{"kind":"song","trackId":$id,"trackName":"$title","artistName":"Ada","collectionName":"$album",
            "artworkUrl100":"https://is1-ssl.mzstatic.com/a/100x100bb.jpg","trackTimeMillis":$ms,"trackExplicitness":"explicit"}"""
        val found = AppleMusicCatalog.parse(
            """{"results":[${row(1, "Snow", 200_100, "One")},${row(2, "Snow", 200_500, "Two")},${row(3, "Snow (Live)", 260_000, "Two")},{"kind":"music-video","trackId":4,"trackName":"Snow"}]}""",
        )
        assertEquals(listOf("catalog:apple-music/1", "catalog:apple-music/3"), found.map { it.address })
        val first = found.first()
        assertEquals(listOf("Snow", "Ada", "One", 200_100, true), listOf(first.title, first.artists, first.album, first.durationMs, first.explicit))
        assertEquals("https://is1-ssl.mzstatic.com/a/600x600bb.jpg", first.cover)
    }

    @Test
    fun `the website search of YouTube gives videos with a length`() {
        fun video(id: String, length: String?) = """{"videoRenderer":{"videoId":"$id","title":{"runs":[{"text":"Snow "},{"text":"live"}]},
            "ownerText":{"runs":[{"text":"Ada - Topic"}]},"thumbnail":{"thumbnails":[{"url":"small"},{"url":"large"}]}${length?.let { ""","lengthText":{"simpleText":"$it"}""" }.orEmpty()}}}"""
        val found = com.metrolist.innertube.pages.VideoSearch.parse(
            """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[
            ${video("a", "3:07")},${video("live", null)},{"adSlotRenderer":{}},${video("b", "1:02:15")}]}},{"continuationItemRenderer":{}}]}}}}}""",
        )
        assertEquals(listOf("a" to 187, "b" to 3_735), found.map { it.id to it.duration })
        assertEquals(listOf("Snow live", "Ada", "large"), found.first().let { listOf(it.title, it.artists.single().name, it.thumbnail) })
        assertEquals(emptyList<SongItem>(), com.metrolist.innertube.pages.VideoSearch.parse("{}"))
    }

    @Test
    fun `an upload becomes a row with an id of its own`() {
        val item = SongItem(
            id = "dQw4w9WgXcQ", title = "Song", artists = listOf(Artist("One", null), Artist("Two", null)), album = Album("Record", "x"),
            duration = 213, thumbnail = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj",
        )
        val candidate = SongEngines.upload(item)
        assertEquals("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj", candidate.cover)
        val row = with(PlaylistEdit) { candidate.toSong() }
        assertEquals(listOf("Song", "One, Two", "Record", "", 213_000), listOf(row.title, row.singer, row.album, row.spotifyTrackId, row.durationMs))
        assertEquals(candidate.address, row.url)
        assertEquals("the same upload is the same song everywhere", row.id, with(PlaylistEdit) { candidate.toSong() }.id)
        assertNotEquals(row.id, songRow("dQw4w9WgXcQ", "", "Song", "One", "", "", false, 0, null).id)
    }

    @Test
    fun `the media cache keeps the files of one song apart`() {
        val song = ServerLibrary.queryOf("plugin.catalogue", "42")
        val flac = StreamResult().apply { extras.putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, "flac") }
        assertEquals("server|plugin.catalogue/42|flac", ServerLibrary.cacheKey(song, flac))
        assertEquals("a library with one file names none", "server|plugin.catalogue/42", ServerLibrary.cacheKey(song, StreamResult()))
    }

    @Test
    fun `a downloaded file is named after its type`() {
        assertEquals("flac", ServerDownload.extensionOf("audio/flac"))
        assertEquals("mp3", ServerDownload.extensionOf("audio/mpeg"))
        assertEquals("m4a", ServerDownload.extensionOf("audio/mp4"))
    }

    private val gone = songRow("gone", "", "Dhundhala", "Yashraj, Talwiinder", "", "", false, 180_000, null).copy(spotifyPlayable = false)

    private fun found(id: String, title: String, artists: String, ms: Int = 180_000) = AddCandidate(id, title, artists, "", ms, false)

    @Test
    fun `the same recording comes before songs that only share words`() {
        assertEquals("Dhundhala Yashraj", Replacements.searchText(gone))
        val catalog = listOf(found("gone", "Dhundhala", "Yashraj"), found("a", "Dhundhala Reprise", "Somebody"), found("b", "Another", "Yashraj"))
        val uploads = listOf(
            found("c", "Dhundhala (Slowed)", "Yashraj", 230_000),
            found("d", "Dhundhala", "Yashraj, Talwiinder, Dropped Out", 181_000),
            found("e", "Dhundhala", "Yashraj, Talwiinder"),
        )
        assertEquals(listOf("e", "d", "c", "a", "b"), Replacements.ranked(gone, listOf(catalog, uploads)).map { it.id })
        assertEquals(emptyList<AddCandidate>(), Replacements.ranked(gone, emptyList()))
    }
}
