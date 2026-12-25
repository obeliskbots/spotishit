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

package com.music.spotui.podcast

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks how the state of the account's saved episodes is kept. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YourEpisodesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val reader = YourEpisodes.reader
    private val sender = YourEpisodes.sender
    private val session = YourEpisodes.session

    @After
    fun restore() {
        YourEpisodes.reader = reader
        YourEpisodes.sender = sender
        YourEpisodes.session = session
    }

    @Test
    fun theAccountIsAskedOnce() = runBlocking {
        var asked = 0
        YourEpisodes.session = { true }
        YourEpisodes.reader = { uri -> asked++; Result.success(uri == "spotify:episode:asked1") }
        assertNull(YourEpisodes.known("asked1"))
        YourEpisodes.lookUp(context, "asked1")
        YourEpisodes.lookUp(context, "asked1")
        assertEquals(true, YourEpisodes.known("asked1"))
        assertEquals(1, asked)
    }

    @Test
    fun aFailedQuestionLeavesTheStateUnknown() = runBlocking {
        YourEpisodes.session = { true }
        YourEpisodes.reader = { Result.failure(IllegalStateException()) }
        YourEpisodes.lookUp(context, "unknown1")
        assertNull(YourEpisodes.known("unknown1"))
    }

    @Test
    fun aRefusedChangeGoesBack() = runBlocking {
        YourEpisodes.session = { true }
        val seen = mutableListOf<Boolean?>()
        YourEpisodes.sender = { _, _ -> seen += YourEpisodes.known("refused1"); Result.failure(IllegalStateException()) }
        assertFalse(YourEpisodes.set(context, "refused1", true))
        // The button follows at once and returns when the account refuses.
        assertEquals(listOf<Boolean?>(true), seen)
        assertEquals(false, YourEpisodes.known("refused1"))
    }

    @Test
    fun aConfirmedChangeIsKept() = runBlocking {
        YourEpisodes.session = { true }
        val sent = mutableListOf<Pair<String, Boolean>>()
        YourEpisodes.sender = { uri, saved -> sent += uri to saved; Result.success(Unit) }
        assertTrue(YourEpisodes.set(context, "kept1", true))
        assertEquals(true, YourEpisodes.known("kept1"))
        assertEquals(listOf("spotify:episode:kept1" to true), sent)
    }
}
