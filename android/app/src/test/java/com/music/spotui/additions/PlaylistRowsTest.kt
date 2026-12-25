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

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.podcast.Podcasts
import com.music.spotui.playlistedit.ArtistsLine
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.PageRendererGoneTest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/** What a playlist page lists: its own songs, those added on the phone, and the names of removed ones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistRowsTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    private fun row(id: String, title: String = id) = songRow(id, "", title, if (title.isEmpty()) "" else "Artist", "", "", false, 0, null)

    @Before
    @After
    fun clean() = runBlocking {
        Additions.resetForTest()
        listOf("playlist-additions.json", "removed-songs.json").forEach { File(context.filesDir, it).delete() }
    }

    @Test
    fun aSongAddedWhileThePageIsOpenShowsAtOnce() {
        var whole by mutableStateOf(false)
        val listed = listOf(row("a"), row("b").copy(spotifyPlayable = false))
        show({
            val rows = rememberPlaylistRows(listed, rememberAdditions("list"), whole)
            Column { rows.forEach { Text(it.title) } }
        }) { nodes ->
            assertEquals(listOf("a", "b"), nodes().texts())
            Additions.add(context, "list", listOf(Addition(row("c")), Addition(row("d"), replaces = "b")))
            assertEquals("the end waits for the whole list", listOf("a", "d"), nodes().texts())
            whole = true
            assertEquals(listOf("a", "d", "c"), nodes().texts())
        }
    }

    @Test
    fun theMarkNamesTheEngineOfASong() {
        fun candidate(address: String) = AddCandidate(address.ifEmpty { "track" }, "Song", "Artist", "", 0, false, address = address)
        show({
            Column {
                ArtistsLine(candidate(""), "Artist", marked = true)
                ArtistsLine(candidate(EngineSongs.youTubeAddress("abc")), "Artist", marked = true)
                ArtistsLine(candidate(""), "Artist")
            }
        }) { nodes ->
            assertEquals(listOf("Spotify", "YouTube Music"), nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
        }
    }

    @Test
    fun aSongWithoutANameTakesTheOneThePhoneKnows() = runBlocking {
        CachedSongIndex.record(context, row("b", "Known").copy(durationMs = 200_000))
        val rows = listOf(row("a"), row("b", title = "").copy(addedAt = 5L), row("c", title = ""))
        var names = emptyMap<String, SongsModel>()
        // The index is written on a thread of its own.
        for (attempt in 1..50) {
            names = RemovedSongs.names(context, setOf("b"))
            if (names.isNotEmpty()) break
            Thread.sleep(20)
        }
        val named = RemovedSongs.named(rows, names)
        assertEquals(listOf("a", "Known", ""), named.map { it.title })
        assertEquals(false, named[1].spotifyPlayable)
        assertEquals(5L, named[1].addedAt)
        assertTrue(AdditionRows.isGone(named[1]))
        assertSame(rows, RemovedSongs.named(rows, emptyMap()))
    }

    @Test
    fun anEpisodeThatWasTakenDownIsNamedByTheHistory() = runBlocking {
        val gone = Podcasts.songOf(SpotifyTrack(uri = "spotify:episode:2qOmUR5a3ifxIxu4u25IKW"))!!
        addListeningHistory(context, HistoryEntry(ts = 1L, songId = gone.id, title = "Upload", singer = "Show"))
        val names = RemovedSongs.names(context, RemovedSongs.nameless(listOf(row("a"), gone)))
        val named = RemovedSongs.named(listOf(gone), names).single()
        assertEquals("Upload", named.title)
        assertEquals("Upload", Replacements.searchText(named))
        assertEquals("episode:2qOmUR5a3ifxIxu4u25IKW", named.url)
        assertTrue(AdditionRows.isGone(named))
        assertEquals(gone.additionKey, Addition.fromJson(Addition(named).toJson())?.key)
    }

    @Test
    fun aRowThatLosesItsNameKeepsTheOneItHad() {
        val before = listOf(row("a"), row("b", "Known"))
        val after = listOf(row("b", title = "").copy(addedAt = 5L), row("a"), row("c", title = ""))
        val carried = RemovedSongs.carried(after, before)
        assertEquals(listOf("Known", "a", ""), carried.map { it.title })
        assertEquals(listOf(false, null, null), carried.map { it.spotifyPlayable })
        assertSame(after, RemovedSongs.carried(after, null))
        assertSame(before, RemovedSongs.carried(before, after))
    }

    private fun List<SemanticsNode>.texts() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun show(content: @Composable () -> Unit, check: (nodes: () -> List<SemanticsNode>) -> Unit) {
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        val view = ComposeView(controller.get())
        view.setContent(content)
        controller.get().setContentView(view)
        check {
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
            roots(view).flatMap { root -> tree(root.semanticsOwner.unmergedRootSemanticsNode) }
        }
        controller.pause().stop().destroy()
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) +
            ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { roots(group.getChildAt(it)) } }.orEmpty())

    private fun tree(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::tree)
}
