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
package com.music.spotui.playcount

import android.app.Application
import android.os.Looper
import com.music.spotui.data.api.HomeCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What Spotify Catchup does with its plays at night. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CatchupNightTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    /** The WebView of unit tests offers nothing that the hidden page needs, like an old one on a phone. */
    @Test
    fun aPhoneThatCannotSendPlaysDoesNotWaitForThem() {
        val play = CatchupStore.Entry(
            id = "a", key = "a", owner = HomeCache.accountOwner(app), trackId = "4uLU6hMCjMI75M1A2tKUQC", title = "Song",
            artist = "Artist", cover = "", startedAt = System.currentTimeMillis(), durationMs = 200_000L,
            segments = listOf(CatchupRules.Segment(0L, 200_000L)), reason = "Listened offline",
        )
        CatchupStore(app).apply { update { it.copy(pending = listOf(play)) } }.flush()
        val night = CoroutineScope(Dispatchers.IO)
        val sent = night.async { SpotifyCatchup.sendAll(app) }
        // Threads that other tests left waiting for the network may keep it from starting for a while.
        val until = System.nanoTime() + 60_000_000_000L
        while (!sent.isCompleted && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        val waited = !sent.isCompleted
        night.cancel()
        assertTrue("the phone is kept awake", !waited)
    }
}
