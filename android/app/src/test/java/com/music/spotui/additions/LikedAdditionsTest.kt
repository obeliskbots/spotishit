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
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.components.SaveSheet
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Songs of other engines in Liked Songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikedAdditionsTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val address = EngineSongs.youTubeAddress("dQw4w9WgXcQ")

    private fun row(track: String = "", address: String = "", at: Long?) = songRow(track, address, "Song", "Artist", "", "", false, 180_000, at)

    private val upload = row(address = address, at = 1L)

    @After
    fun forget() = runBlocking {
        LikedAdditions.set(context, upload.id.toString(), null, liked = false)
        Additions.resetForTest()
    }

    @Test
    fun songsStandWhereTheirDatePutsThem() {
        val rows = listOf(row("a", at = 900L), row("b", at = 500L), row("c", at = null), row("d", at = 100L))
        val added = listOf(row(address = "old", at = 50L), row(address = "middle", at = 700L), row(address = "new", at = 950L)).map { Addition(it) }
        fun keys(whole: Boolean) = LikedAdditions.join(rows, added, whole).map(SongsModel::additionKey)
        assertEquals(listOf("new", "a", "middle", "b", "c", "d", "old"), keys(whole = true))
        assertEquals("older ones wait until every row is there", listOf("new", "a", "middle", "b", "c", "d"), keys(whole = false))
    }

    @Test
    fun aSongOfAnotherEngineIsLikedAndUnlikedOnThisPhone() {
        assertTrue(SaveSheet.canSave(address))
        val answers = ArrayList<Boolean>()
        assertTrue(SpotifySync.setLiked(context, upload.id, "", true, upload) { answers += it })
        assertTrue(isSongLiked(context, upload.id.toString()))
        assertEquals(listOf(address), LikedAdditions.join(context, emptyList()).map { it.url })
        assertTrue("without the song's description", SpotifySync.setLiked(context, upload.id, "", false) { answers += it })
        assertFalse(isSongLiked(context, upload.id.toString()))
        assertEquals(listOf(true, true), answers)
    }

    @Test
    fun aFileOfThePhoneIsStillRefused() {
        val file = row(address = "content://media/1", at = 1L)
        assertFalse(LikedAdditions.set(context, file.id.toString(), file, liked = true))
    }

    @Test
    fun withoutAnAccountTheSongsOfOtherEnginesAreListed() = runBlocking {
        val refused = flowOf<Response<List<SongsModel>>>(Response.Loading(), Response.Error("no account"))
        assertTrue(LikedAdditions.joined(context, refused).toList().last() is Response.Error)
        LikedAdditions.set(context, upload.id.toString(), upload, liked = true)
        val shown = LikedAdditions.joined(context, refused).toList().last() as Response.Success
        assertEquals(listOf(address), shown.data.map { it.url })
    }

    @Test
    fun spotifyIsNotToldThatItsListHoldsASongItDoesNotKnow() {
        LikedAdditions.set(context, upload.id.toString(), upload, liked = true)
        assertTrue(LikedAdditions.touches(SpotifyPlaybackContext.likedSongs(), listOf(upload)))
        assertFalse(LikedAdditions.touches(SpotifyPlaybackContext.likedSongs(), listOf(row("a", at = 1L))))
        assertFalse(LikedAdditions.touches(SpotifyPlaybackContext.playlist("4uLU6hMCjMI75M1A2tKUQC")!!, listOf(upload)))
    }
}
