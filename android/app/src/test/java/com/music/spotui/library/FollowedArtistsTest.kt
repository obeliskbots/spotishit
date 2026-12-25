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

package com.music.spotui.library

import android.app.Application
import android.content.Context
import android.os.Looper
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.preferences.followedArtistIds
import java.io.IOException
import java.time.Duration
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The one state every Follow button shows: what fills it, and how the listener's taps change it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FollowedArtistsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultAsker = FollowedArtists.asker
    private val defaultSender = FollowedArtists.sender

    private val questions: MutableList<List<String>> = Collections.synchronizedList(ArrayList())
    private val sent: MutableList<String> = Collections.synchronizedList(ArrayList())

    @Before
    fun setUp() {
        context.getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE).edit().clear().commit()
        SpotifyTokenProvider.tokenSource = { cookie, _ ->
            Result.success(SpotifyInternalToken("token-for-$cookie", System.currentTimeMillis() + 3_600_000L))
        }
        FollowedArtists.asker = { uris -> questions += uris; Result.success(uris.map { it == "spotify:artist:ariana" }) }
        FollowedArtists.sender = { uri, follow -> sent += "$uri=$follow"; Result.success(Unit) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie", "key")
        HomeCache.clear(context)
        FollowedArtists.forget()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    @After
    fun tearDown() {
        SpotifyTokenProvider.tokenSource = defaultToken
        FollowedArtists.asker = defaultAsker
        FollowedArtists.sender = defaultSender
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
        FollowedArtists.forget()
    }

    /** Runs the main thread until [done], for at most five seconds. */
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            assertTrue("no $what within five seconds", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }

    private fun later() = ShadowSystemClock.advanceBy(Duration.ofMillis(FollowedArtists.FRESH_MS))

    @Test
    fun theAnswerOfTheAccountIsShownAndAskedForOnce() {
        FollowedArtists.look(context, listOf("ariana", "other", ""))
        until("answer") { "other" in FollowedArtists.states.value }
        assertTrue(FollowedArtists.follows("ariana"))
        assertFalse(FollowedArtists.follows("other"))
        FollowedArtists.look(context, listOf("ariana"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(listOf("spotify:artist:ariana", "spotify:artist:other")), questions.toList())
        later()
        FollowedArtists.look(context, listOf("ariana"))
        until("second question") { questions.size == 2 }
    }

    @Test
    fun aFailedQuestionIsAskedAgainAndChangesNothing() {
        FollowedArtists.listed(context, listOf("listed"))
        until("list") { FollowedArtists.follows("listed") }
        FollowedArtists.asker = { uris -> questions += uris; Result.failure(IOException("no answer")) }
        FollowedArtists.look(context, listOf("listed"))
        until("question") { questions.size == 1 }
        until("second question") {
            if (questions.size < 2) FollowedArtists.look(context, listOf("listed"))
            questions.size >= 2
        }
        assertTrue(FollowedArtists.follows("listed"))
    }

    @Test
    fun aFollowShowsAtOnceAndIsSent() {
        FollowedArtists.set(context, "new", "New Artist", true)
        until("the button") { FollowedArtists.follows("new") }
        until("the request") { sent.isNotEmpty() }
        assertEquals(listOf("spotify:artist:new=true"), sent.toList())
        assertEquals(setOf("new"), followedArtistIds(context))
        // The list of the Library may still be the one from before the change.
        FollowedArtists.set(context, "new", "New Artist", false)
        until("the second request") { sent.size == 2 }
        FollowedArtists.listed(context, listOf("new"))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(FollowedArtists.follows("new"))
        assertEquals(emptySet<String>(), followedArtistIds(context))
    }

    @Test
    fun aRefusedFollowIsTakenBack() {
        FollowedArtists.sender = { uri, _ -> sent += uri; Result.failure(IOException("no answer")) }
        FollowedArtists.set(context, "new", "New Artist", true)
        until("the request") { sent.isNotEmpty() }
        until("the button to go back") { !FollowedArtists.follows("new") }
        assertEquals(emptySet<String>(), followedArtistIds(context))
    }

    @Test
    fun anAnswerThatWasAskedForBeforeATapDoesNotUndoIt() {
        val answer = CompletableDeferred<Result<List<Boolean>>>()
        FollowedArtists.asker = { uris -> questions += uris; answer.await() }
        FollowedArtists.look(context, listOf("new", "ariana"))
        until("the question") { questions.isNotEmpty() }
        ShadowSystemClock.advanceBy(Duration.ofMillis(50))
        FollowedArtists.set(context, "new", "New Artist", true)
        until("the button") { FollowedArtists.follows("new") }
        answer.complete(Result.success(listOf(false, true)))
        until("the answer") { FollowedArtists.follows("ariana") }
        assertTrue(FollowedArtists.follows("new"))
    }

    @Test
    fun anotherAccountStartsWithoutTheFollowsOfTheLast() {
        FollowedArtists.look(context, listOf("ariana"))
        until("answer") { FollowedArtists.follows("ariana") }
        SpotifySession.changeSession(context, "second", "key")
        HomeCache.clear(context)
        until("the change") { !FollowedArtists.follows("ariana") }
    }

    @Test
    fun withoutAnAccountTheChoiceStaysOnThePhone() {
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        shadowOf(Looper.getMainLooper()).idle()
        FollowedArtists.set(context, "new", "New Artist", true)
        until("the button") { FollowedArtists.follows("new") }
        FollowedArtists.forget()
        FollowedArtists.look(context, listOf("new"))
        until("the stored choice") { FollowedArtists.follows("new") }
        assertEquals(emptyList<String>(), sent.toList())
        assertEquals(emptyList<List<String>>(), questions.toList())
    }
}
