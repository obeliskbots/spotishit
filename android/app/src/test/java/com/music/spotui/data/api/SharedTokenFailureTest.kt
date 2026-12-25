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
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A page asks for its token from many places at once; without a connection one request answers all of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SharedTokenFailureTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultPublicToken = SpotifyTokenProvider.publicTokenSource
    private val requests = AtomicInteger()
    private val publicRequests = AtomicInteger()

    @Before
    fun setUp() {
        SpotifyTokenProvider.tokenSource = { _, _ -> noConnection(requests) }
        SpotifyTokenProvider.publicTokenSource = { noConnection(publicRequests) }
        SpotifySession.changeSession(context, "invented-session", "")
        SpotifyTokenProvider.invalidateReadToken()
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        SpotifyTokenProvider.tokenSource = defaultToken
        SpotifyTokenProvider.publicTokenSource = defaultPublicToken
    }

    private suspend fun <T> noConnection(count: AtomicInteger): Result<T> {
        count.incrementAndGet()
        delay(300L)
        return Result.failure(IOException("no connection in this test"))
    }

    @Test
    fun callsThatWaitForAFailedRequestShareItsResult() {
        runBlocking(Dispatchers.Default) {
            val answers = List(20) { async { SpotifyTokenProvider.ensureReadToken(context) } }.awaitAll()
            assertEquals(List(20) { null }, answers)
        }
        assertEquals(1, requests.get())
        assertEquals(1, publicRequests.get())
    }

    @Test
    fun theNextCallAsksAgain() = runBlocking {
        SpotifyTokenProvider.ensureReadToken(context)
        SpotifyTokenProvider.ensureReadToken(context)
        assertEquals(2, requests.get())
        assertEquals(2, publicRequests.get())
    }
}
