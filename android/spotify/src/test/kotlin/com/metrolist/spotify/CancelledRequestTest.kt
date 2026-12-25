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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tells apart a request nobody waits for any more and one that failed. */
class CancelledRequestTest {
    private val defaultHooks = Spotify.hooks

    @After
    fun tearDown() {
        Spotify.hooks = defaultHooks
    }

    /** A page that closed while it was loading counted as one that could not be read. */
    @Test
    fun `a request that was cancelled is not answered as a failure`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        answerWith {
            asked.complete(Unit)
            awaitCancellation()
        }
        val answers = ArrayList<Result<*>>()
        val page = launch { answers += Spotify.album("closed") }
        asked.await()
        page.cancelAndJoin()
        assertEquals(emptyList<Result<*>>(), answers)
    }

    @Test
    fun `a request that took too long has failed`() = runBlocking {
        answerWith { withTimeout(1) { awaitCancellation() } }
        assertTrue(Spotify.album("slow").isFailure)
    }

    private fun answerWith(answer: suspend () -> JsonObject) {
        Spotify.hooks = object : SpotifyHooks {
            override suspend fun catalogQuery(operationName: String, variables: JsonObject, uncached: suspend () -> JsonObject) = answer()
        }
    }
}
