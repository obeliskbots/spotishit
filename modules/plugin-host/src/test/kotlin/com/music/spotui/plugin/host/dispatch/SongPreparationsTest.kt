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
package com.music.spotui.plugin.host.dispatch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks that background work on a song waits for other work on the same song, and that a tap seldom does. */
@OptIn(ExperimentalCoroutinesApi::class)
class SongPreparationsTest {

    private fun TestScope.preparations() = SongPreparations { currentTime }

    @Test
    fun aBackgroundRequestComesAfterTheHintedSongIsPrepared() = runTest {
        val songs = preparations()
        assertTrue(songs.beginHint("a"))
        songs.endHint("a", delivered = true)
        songs.request("b", patient = true) { assertEquals("another song is not held back", 0L, currentTime) }
        songs.request("a", patient = false) { assertEquals("a tap does not wait", 0L, currentTime) }
        songs.request("a", patient = true) { assertEquals(SongPreparations.PREPARING_MS, currentTime) }
    }

    @Test
    fun aHintThatDidNotArriveHoldsNothingBack() = runTest {
        val songs = preparations()
        songs.beginHint("a")
        songs.endHint("a", delivered = false)
        songs.request("a", patient = true) { assertEquals(0L, currentTime) }
    }

    @Test
    fun aSongThatIsBeingRequestedIsNotHinted() = runTest {
        val songs = preparations()
        val answer = CompletableDeferred<Unit>()
        val request = launch { songs.request("a", patient = true) { answer.await() } }
        runCurrent()
        assertFalse(songs.beginHint("a"))
        assertTrue(songs.beginHint("b"))
        answer.complete(Unit)
        request.join()
        assertTrue(songs.beginHint("a"))
    }

    @Test
    fun aSecondBackgroundRequestWaitsForTheFirstButNotForEver() = runTest {
        val songs = preparations()
        val answer = CompletableDeferred<Unit>()
        launch { songs.request("a", patient = true) { answer.await() } }
        runCurrent()
        songs.request("a", patient = true) { assertEquals(SongPreparations.LONGEST_WAIT_MS, currentTime) }
        answer.complete(Unit)
        runCurrent()
        val before = currentTime
        songs.request("a", patient = true) { assertEquals("the first one has ended", before, currentTime) }
    }

    @Test
    fun aTapWaitsForALookupThatRunsAlreadyWhenItCanUseIt() = runTest {
        val songs = preparations()
        val answer = CompletableDeferred<Unit>()
        launch { songs.request("a", patient = true) { answer.await() } }
        runCurrent()
        launch {
            delay(700L)
            answer.complete(Unit)
        }
        songs.request("a", patient = false) { assertEquals("a tap that cannot use it does not wait", 0L, currentTime) }
        songs.request("a", patient = false, joins = { true }) { assertEquals(700L, currentTime) }
        songs.request("a", patient = false, joins = { true }) { assertEquals("nothing runs any more", 700L, currentTime) }
    }

    @Test
    fun aRefusalOfTheLookupATapWaitsForIsItsAnswerToo() = runTest {
        val songs = preparations()
        fun running(answer: String, quality: String) = launch {
            songs.request<String>("a", patient = true, quality = quality) { delay(400L); answer }
        }
        suspend fun tap() = songs.request(
            "a", patient = false, quality = "HIGH", joins = { true }, settles = { if (it == "refused") "refused" else null },
        ) { "asked" }
        running("refused", "HIGH")
        runCurrent()
        assertEquals("refused", tap())
        assertEquals(400L, currentTime)
        running("no network", "HIGH")
        runCurrent()
        assertEquals("asked", tap())
        assertEquals(800L, currentTime)
        running("refused", "LOSSLESS")
        runCurrent()
        assertEquals("another quality says nothing", "asked", tap())
        assertEquals(800L, currentTime)
    }

    @Test
    fun aTapDoesNotWaitForALookupThatTakesLong() = runTest {
        val songs = preparations()
        val answer = CompletableDeferred<Unit>()
        launch { songs.request("a", patient = true) { answer.await() } }
        delay(500L)
        songs.request("a", patient = false, joins = { true }) { assertEquals(SongPreparations.JOIN_MS, currentTime) }
        songs.request("a", patient = false, joins = { true }) { assertEquals(SongPreparations.JOIN_MS, currentTime) }
        answer.complete(Unit)
    }

    @Test
    fun aTapGoesOnWhenTheLookupItWaitsForFailsOrIsCancelled() = runTest {
        val songs = preparations()
        val lookup = launch { songs.request("a", patient = true) { CompletableDeferred<Unit>().await() } }
        runCurrent()
        launch {
            delay(300L)
            lookup.cancel()
        }
        songs.request("a", patient = false, joins = { true }) { assertEquals(300L, currentTime) }
    }

    @Test
    fun aRequestThatFailsOrIsCancelledEnds() = runTest {
        val songs = preparations()
        runCatching { songs.request("a", patient = true) { error("no answer") } }
        val request = launch { songs.request("a", patient = true) { CompletableDeferred<Unit>().await() } }
        runCurrent()
        request.cancel()
        runCurrent()
        assertTrue(songs.beginHint("a"))
    }
}
