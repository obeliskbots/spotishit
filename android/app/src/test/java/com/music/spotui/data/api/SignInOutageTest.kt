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
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.drive.online
import java.time.Duration
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Spotify's sign-in service refuses for minutes: the account stays, and the service is not asked by everybody at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignInOutageTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val tokenBefore = SpotifyTokenProvider.tokenSource
    private val publicBefore = SpotifyTokenProvider.publicTokenSource
    private var asked = 0
    private var askedPublic = 0
    private var works = false
    private var lastsMs = 3_600_000L

    @Before
    fun setUp() {
        online(context)
        SpotifyTokenProvider.tokenSource = { _, _ ->
            asked++
            if (works) Result.success(SpotifyInternalToken("token-$asked", System.currentTimeMillis() + lastsMs)) else refused()
        }
        SpotifyTokenProvider.publicTokenSource = { askedPublic++; refused() }
        // An anonymous token of an earlier test could still be valid.
        SpotifyTokenProvider::class.java.getDeclaredField("publicToken").apply { isAccessible = true }.set(null, null)
        SpotifySession.changeSession(context, "cookie-outage", "")
        SpotifyTokenProvider.retryNow()
    }

    @After
    fun tearDown() {
        SpotifyTokenProvider.tokenSource = tokenBefore
        SpotifyTokenProvider.publicTokenSource = publicBefore
        SpotifyTokenProvider.retryNow()
        SpotifySession.changeSession(context, "", "")
        Spotify.accessToken = null
    }

    private fun refused() = Result.failure<SpotifyInternalToken>(Spotify.SpotifyException(503, "Service unavailable"))

    private fun signedIn() = runBlocking { SpotifyTokenProvider.ensureToken(context) }

    private fun pass(seconds: Long) = ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))

    /** Ten minutes in which some part of the app wants a token every second. */
    @Test
    fun theServiceIsAskedAfterGrowingPauses() {
        repeat(600) {
            runBlocking { SpotifyTokenProvider.ensureReadToken(context) }
            pass(1)
        }
        println("token requests in 10 minutes of an outage: $asked of the session, $askedPublic anonymous")
        assertTrue("$asked requests", asked in 10..16)
        assertTrue("$askedPublic requests", askedPublic in 10..16)
        assertEquals("the account stays", "cookie-outage", SpotifySession.spDc(context))
        assertTrue(SpotifyTokenProvider.serviceFails())

        works = true
        pass(60)
        assertTrue("it comes back by itself", signedIn())
        assertFalse(SpotifyTokenProvider.serviceFails())
    }

    @Test
    fun everybodyWhoWaitedSharesOneAnswer() = runBlocking {
        val answers = List(20) { async { SpotifyTokenProvider.ensureToken(context) } }.awaitAll()
        assertTrue(answers.none { it })
        assertEquals(1, asked)
    }

    @Test
    fun aTokenThatStillLivesIsUsedWhileNoNewOneCanBeHad() {
        works = true
        lastsMs = 600_000L
        assertTrue(signedIn())
        works = false
        pass(570)
        assertTrue("30 seconds are left", signedIn())
        assertEquals("token-1", Spotify.accessToken)
        assertEquals("a new one was asked for", 2, asked)
        pass(28)
        assertFalse("it has expired", signedIn())
    }

    @Test
    fun pressingPlayAsksAtOnce() {
        repeat(5) { signedIn(); pass(20) }
        works = true
        SpotifyTokenProvider.retryNow()
        assertTrue(signedIn())
    }

    @Test
    fun aRefusedCookieIsNoOutage() {
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(Spotify.SpotifyException(401, "cookie expired")) }
        assertFalse(signedIn())
        assertFalse(SpotifyTokenProvider.serviceFails())
        assertNull(Spotify.accessToken)
    }

    @Test
    fun aCookieRefusedAfterAnOutageEndsIt() {
        assertFalse(signedIn())
        assertTrue(SpotifyTokenProvider.serviceFails())
        pass(3)
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(Spotify.SpotifyException(401, "cookie expired")) }
        assertFalse(signedIn())
        assertFalse("the service answers again", SpotifyTokenProvider.serviceFails())
    }
}
