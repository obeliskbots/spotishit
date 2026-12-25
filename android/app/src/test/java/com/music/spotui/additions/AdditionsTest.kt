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

import android.content.Context
import android.net.Uri
import android.os.Looper
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.ServerLibrary
import com.music.spotui.local.LocalSong
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.plugin.host.registry.ProviderDefaults
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** The songs kept on the phone for playlists: storage, ids and backup. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AdditionsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val file get() = File(context.filesDir, "playlist-additions.json")

    private fun song(track: String = "", address: String = "", title: String = "Song", cover: String = "") =
        songRow(track, address, title, "Artist", "Album", cover, explicit = true, durationMs = 183_000, addedAt = 1_700_000_000_000L)

    @Before
    @After
    fun clean() = runBlocking {
        Additions.resetForTest()
        file.delete()
        Unit
    }

    @Test
    fun `songs come back as they were stored`() = runBlocking {
        val kept = listOf(Addition(song(track = "4uLU6hMCjMI75M1A2tKUQC")), Addition(song(address = "server:plugin/42"), replaces = "gone"))
        Additions.add(context, "list", kept)
        Additions.resetForTest()
        assertTrue(Additions.of("list").isEmpty())
        Additions.load(context)
        assertEquals(kept, Additions.of("list"))
    }

    /** Android 10 and earlier rename the file while a new one is written; the app can end in between. */
    @Test
    fun `songs come back when writing the next ones was cut off`() = runBlocking {
        val kept = listOf(Addition(song(track = "4uLU6hMCjMI75M1A2tKUQC")))
        Additions.add(context, "list", kept)
        Additions.resetForTest()
        assertTrue(file.renameTo(File("${file.path}.bak")))
        Additions.load(context)
        assertEquals(kept, Additions.of("list"))
    }

    @Test
    fun `a song has the id and address its engine gives it`() {
        val catalog = song(track = "4uLU6hMCjMI75M1A2tKUQC")
        assertEquals("track:4uLU6hMCjMI75M1A2tKUQC".hashCode() and 0x7fffffff, catalog.id)
        assertEquals("spotify:track:4uLU6hMCjMI75M1A2tKUQC", catalog.url)
        val other = song(address = "server:plugin/42")
        assertEquals("server:plugin/42".hashCode() and 0x7fffffff, other.id)
        assertEquals("server:plugin/42", other.url)
        assertEquals("", other.spotifyTrackId)
    }

    @Test
    fun `without additions there is no file`() = runBlocking {
        Additions.load(context)
        Additions.add(context, "list", listOf(Addition(song(track = "a"))))
        Additions.remove(context, "list", setOf("a"))
        Additions.resetForTest()
        assertFalse(file.exists())
    }

    @Test
    fun `a queue counts as changed only with a song the playlist does not hold`() {
        Additions.add(context, "list", listOf(Addition(song(track = "b"))))
        assertFalse(Additions.touches("list", listOf(song(track = "a"))))
        assertTrue(Additions.touches("list", listOf(song(track = "a"), song(track = "b"))))
        assertFalse(Additions.touches("other", listOf(song(track = "b"))))
    }

    @Test
    fun `a list that ends incomplete still gets its additions`() = runBlocking {
        Additions.add(context, "list", listOf(Addition(song(track = "b"))))
        val rows = listOf(song(track = "a"))
        val seen = Additions.joined(context, "list", flowOf(Response.Loading(), Response.Success(rows))).toList()
        val lists = seen.filterIsInstance<Response.Success<List<SongsModel>>>().map { list -> list.data.map { it.spotifyTrackId } }
        assertEquals(listOf(listOf("a"), listOf("a", "b")), lists)
    }

    private fun change(what: () -> Unit, done: () -> Boolean) {
        what()
        repeat(200) {
            if (done()) return
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        fail("nothing happened")
    }

    @Test
    fun `a song does not wait for its picture`() {
        val pictures = mapOf("1" to CompletableDeferred<File>(), "2" to CompletableDeferred())
        val read = EngineCovers.artwork
        EngineCovers.artwork = { _, _, artwork -> pictures.getValue(artwork).await() }
        try {
            val own = PlaylistEdit.Target("own", "Winter", "", "", listOf("a"))
            val (first, second) = pictures.keys.map { id ->
                val address = ServerLibrary.songOf(context, "plugin", LibraryItem(id = id, title = "Song $id", artworkId = id)).url
                AddCandidate(address, "Song $id", "Artist", "", 183_000, false, address = address)
            }
            fun kept(id: String) = File(context.filesDir, "addition-covers/$id.img")
            fun covers() = Additions.of("own").map { it.song.coverUri }
            fun arrive(id: String) = pictures.getValue(id).complete(File(context.cacheDir, "$id.img").apply { writeText("picture $id") })

            change({ PlaylistEdit.setAdded(context, own, first, wanted = true) {} }) { covers().size == 1 }
            change({ PlaylistEdit.setAdded(context, own, second, wanted = true) {} }) { covers().size == 2 }
            change({ arrive("2") }) { covers() == listOf("", kept("2").path) }
            assertEquals("in the order of the taps", listOf(first.address, second.address), Additions.of("own").map { it.key })

            val work = ReflectionHelpers.getField<CoroutineScope>(PlaylistEdit, "background").coroutineContext.job
            change({ PlaylistEdit.setAdded(context, own, first, wanted = false) {} }) { covers().size == 1 }
            change({ arrive("1") }) { work.children.none() }
            assertFalse("the picture of a song that was taken out is not kept", kept("1").exists())
            assertTrue(kept("2").exists())
        } finally {
            EngineCovers.artwork = read
        }
    }

    @Test
    fun `an own playlist keeps a song of YouTube until it is removed`() = runBlocking {
        val address = EngineSongs.youTubeAddress("dQw4w9WgXcQ")
        val video = AddCandidate(address, "Song", "Artist", "https://example.org/cover.jpg", 183_000, false, address = address)
        val own = PlaylistEdit.Target("own", "Winter", "", "", listOf("a"))
        val rows = listOf(song(track = "a"))
        var added = false
        change({ PlaylistEdit.setAdded(context, own, video, wanted = true) { added = it } }) { added }

        Additions.resetForTest()
        Additions.load(context)
        val shown = Additions.joined(context, "own", flowOf(Response.Success(rows))).toList().last() as Response.Success<List<SongsModel>>
        assertEquals("after the app was closed it stands at the end", listOf("a", address), shown.data.map { it.additionKey })
        assertEquals("with its mark", setOf(address), AdditionRows.keysOutside(rows, Additions.of("own")))
        assertEquals("youtube", ProviderDefaults.YOUTUBE_ID, EngineSongs.engineOf(shown.data.last().url))

        change({ PlaylistEdit.removeRows(context, "own", shown.data.takeLast(1), rows) }) { Additions.of("own").isEmpty() }
        assertEquals(rows, (Additions.joined(context, "own", flowOf(Response.Success(rows))).toList().last() as Response.Success<List<SongsModel>>).data)
    }

    /** The add page offered a file of this phone as new although the playlist listed it. */
    @Test
    fun `a file of the phone that the playlist holds is known there`() {
        val file = LocalSong(
            id = 7L, contentUri = Uri.parse("content://media/external/audio/media/7"), filePath = "", title = "No Hook (live)",
            artist = "O'Hara", album = LocalSong.UNKNOWN_ALBUM, albumId = 0L, albumArtUri = null, durationMs = 140_400L,
            dateAddedSec = 0L, folderPath = "", folderName = "",
        )
        // Spotify leaves some characters in an address as they are.
        val row = PlaylistFiles.songOf("spotify:local:O'Hara::No+Hook+(live):140")!!
        val held = PlaylistEdit.heldIds(listOf(song(track = "a"), row))
        assertEquals(listOf("a", PhoneMusic.candidate(file).id), held)
        val (seeds, fromLiked) = PlaylistEdit.seedPool(PlaylistEdit.Target("own", "Winter", "", "", held), emptyList())
        assertEquals("only songs of the catalog lead to suggestions", listOf("a"), seeds)
        assertFalse(fromLiked)
    }

    @Test
    fun `a backup adds its songs and leaves out pictures of this phone`() = runBlocking {
        val local = "spotify:local:Artist:Album:Song:183"
        val here = listOf(song(address = "server:plugin/42", cover = "/data/cover.img"), song(address = local, cover = "content://media/external/audio/albumart/7"))
        Additions.add(context, "list", here.map { Addition(it) })
        val saved = JSONObject(Additions.collect(context).toString())
        Additions.resetForTest()
        file.delete()
        Additions.add(context, "list", listOf(Addition(song(track = "a"))))
        Additions.apply(context, saved)
        assertEquals(listOf("a", "server:plugin/42", local), Additions.of("list").map { it.key })
        assertEquals(listOf("", ""), Additions.of("list").drop(1).map { it.song.coverUri })
    }
}
