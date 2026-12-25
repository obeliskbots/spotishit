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
package com.music.spotui.ui.viewmodel

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.CurrentSongState
import com.music.spotui.drive.online
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistRole
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.PlaylistSort
import com.music.spotui.ui.screens.PlaylistSortField
import com.music.spotui.ui.screens.PlaylistSortStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The page of a playlist that was not opened before fills with the rows that come with the
 * playlist's description, while the answer with the whole list is still on its way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaylistFirstRowsTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks
    private val opened = ViewModelStore()

    /** The whole list is answered when this completes; the description is answered at once. */
    private val wholeList = CompletableDeferred<Unit>()

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-first-rows", "")
        HomeCache.clear(context)
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                if (operationName == "profileAttributes") return PROFILE
                if (operationName != "fetchPlaylist") throw java.io.IOException("not part of the test")
                val limit = variables.getValue("limit").jsonPrimitive.int
                if (limit == 100) wholeList.await()
                return answer(minOf(limit, ROWS))
            }
        }
    }

    @After
    fun tearDown() {
        opened.clear()
        Spotify.hooks = defaultHooks
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
    }

    private fun answer(rows: Int): JsonObject {
        val items = (1..rows).joinToString(",") {
            """{"uid":"u$it","itemV2":{"data":{"__typename":"Track","uri":"spotify:track:${"%022d".format(it)}",
               "name":"Song $it","artists":{"items":[{"uri":"spotify:artist:a","profile":{"name":"Singer"}}]}}}}"""
        }
        return Json.parseToJsonElement(
            """{"data":{"playlistV2":{"name":"New to me","ownerV2":{"data":{"uri":"spotify:user:x","name":"Owner"}},
               "currentUserCapabilities":{"canEditItems":true,"canEditMetadata":false},
               "content":{"totalCount":$ROWS,"items":[$items]}}}}""",
        ).jsonObject
    }

    private fun page(): PlaylistViewModel =
        PlaylistViewModel(AppRepository(Api(context)), CurrentSongState()).also { opened.put("playlist", it) }

    private fun rows(vm: PlaylistViewModel): Int = (vm.songs.value as? Response.Success)?.data?.size ?: 0

    /** Runs main-thread work until [condition] holds, failing after five seconds. */
    private fun awaitMain(message: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            assertTrue(message, System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun theFirstRowsStandBeforeTheWholeListIsThere() {
        val vm = page()
        vm.preparePlaylist(ID)
        vm.loadPlaylist(ID)
        awaitMain("the first rows are shown") { rows(vm) == 25 }
        assertEquals("New to me", (vm.playlist.value as Response.Success).data.name)
        assertTrue("more rows are on their way", vm.rowsArriving.value)

        wholeList.complete(Unit)
        awaitMain("the whole list is shown") { rows(vm) == ROWS }
        awaitMain("nothing more is on its way") { !vm.rowsArriving.value }
    }

    @Test
    fun theDescriptionSaysWhatTheListenerMayChange() {
        val vm = page()
        vm.preparePlaylist(ID)
        vm.loadPlaylist(ID)
        awaitMain("the first rows are shown") { rows(vm) == 25 }
        assertNull("whose playlist it is cannot be said yet", PlaylistEdit.knownRole(ID))

        runBlocking { assertEquals("x", Spotify.userId().getOrThrow()) }
        HomeCache.invalidatePlaylist(context, ID)
        vm.loadPlaylist(ID)
        awaitMain("the listener's own playlist") { PlaylistEdit.knownRole(ID) == PlaylistRole.OWNER }
        awaitMain("the page is told") { (vm.playlist.value as? Response.Success)?.data?.role == "OWNER" }

        SpotifySession.changeSession(context, "cookie-of-another-account", "")
        assertNull("the next account has another id", Spotify.knownUserId)
        assertNull(PlaylistEdit.knownRole(ID))
    }

    @Test
    fun aSortedPlaylistWaitsForItsWholeList() {
        PlaylistSortStore.save(context, ID, PlaylistSort(PlaylistSortField.TITLE))
        val vm = page()
        vm.preparePlaylist(ID)
        vm.loadPlaylist(ID)
        awaitMain("the description is shown") { vm.playlist.value is Response.Success }
        Thread.sleep(100)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("rows that would change places are not shown", vm.songs.value is Response.Success)
        wholeList.complete(Unit)
        awaitMain("the whole list is shown") { rows(vm) == ROWS }
    }

    private companion object {
        const val ID = "37i9dQZF1DX0000000test"
        const val ROWS = 60
        val PROFILE = Json.parseToJsonElement("""{"data":{"me":{"profile":{"uri":"spotify:user:x","name":"Owner"}}}}""").jsonObject
    }
}
