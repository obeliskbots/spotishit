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

package com.music.spotui.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyHooks
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.di.CurrentSongState
import com.music.spotui.drive.online
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.LocalSearchScreen
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Search while only the music on this phone is switched on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalSearchTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultHooks = Spotify.hooks
    private val asked = CopyOnWriteArrayList<JsonObject>()
    @Volatile private var fails = false

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySession.changeSession(context, "cookie-local-search-${System.nanoTime()}", "")
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(
                operationName: String,
                variables: JsonObject,
                uncached: suspend () -> JsonObject,
            ): JsonObject {
                asked += variables
                if (fails) throw IOException("no answer")
                return Json.parseToJsonElement("""{"data":{"searchV2":{}}}""").jsonObject
            }
        }
    }

    @After
    fun tearDown() {
        Spotify.hooks = defaultHooks
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifySession.changeSession(context, "", "")
        Spotify.accessToken = null
    }

    @Test
    fun whatIsTypedLeavesThePhoneOnlyForPodcasts() = search(radio = false) {
        type("night train")
        repeat(5) { settle() }
        assertEquals(emptyList<JsonObject>(), asked)
        press("Podcasts")
        waitFor { asked.isNotEmpty() }
        assertTrue(asked.first().toString(), "night train" in asked.first().toString())
        waitFor { texts().any { it == "No results found for “night train”" } }
    }

    @Test
    fun thePodcastsPageIsNotEmptyBeforeTheFirstSearch() = search(radio = false) {
        press("Podcasts")
        assertTrue(texts().toString(), "Play what you love" in texts())
    }

    @Test
    fun aFailedPodcastSearchSaysSoAndCanBeRepeated() = search(radio = false) {
        fails = true
        press("Podcasts")
        type("night train")
        waitFor { "Couldn't load results" in texts() }
        fails = false
        press("Try again")
        waitFor { texts().any { it == "No results found for “night train”" } }
    }

    @Test
    fun liveRadioIsOfferedWithItsExtensionUntilSomethingIsTyped() {
        search(radio = false) { assertTrue("Live radio" !in texts()) }
        search(radio = true) {
            assertTrue("Live radio" in texts())
            type("a")
            assertTrue("Live radio" !in texts())
        }
    }

    /** Nothing found after nothing was shown is no change of the results, and the page has to say it all the same. */
    @Test
    fun aPageNoticesAnAnswerThatEqualsTheResultsBefore() = runBlocking {
        val search = SearchViewModel(AppRepository(Api(context)), CurrentSongState())
        val answered = async(Dispatchers.Default) { snapshotFlow { search.hasAnswered("night train") }.first { it } }
        search.search("night train")
        withTimeout(10_000) {
            while (answered.isActive) {
                Snapshot.sendApplyNotifications()
                delay(10)
            }
        }
        assertEquals(Response.Success(SearchResults()), search.results.value)
    }

    private fun ShownPage.waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "not reached; on the page: ${texts()}" }
            Thread.sleep(10)
            settle()
        }
    }

    private fun search(radio: Boolean, use: ShownPage.() -> Unit) {
        val repository = AppRepository(Api(context))
        val state = CurrentSongState()
        val player = PlayerViewModel(state, repository)
        val search = SearchViewModel(repository, state)
        PhoneWindow(411, 800).open({ LocalSearchScreen(NavController(it), radio, player, search) }, use)
    }
}
