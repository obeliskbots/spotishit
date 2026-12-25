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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The files of Spotify Catchup after the app ended while one was written. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CatchupStoreTest {
    private val app = RuntimeEnvironment.getApplication()

    /** Android 10 and earlier rename the file while a new one is written; the app can end in between. */
    @Test
    fun waitingPlaysOutliveAWriteThatWasCutOff() {
        val play = CatchupStore.Entry(
            "id", "key", "owner", "4uLU6hMCjMI75M1A2tKUQC", "Song", "Artist", "", 1_000L, 200_000L,
            listOf(CatchupRules.Segment(0L, 60_000L)), "Listened offline",
        )
        CatchupStore(app).apply {
            update { it.copy(pending = listOf(play)) }
            saveDraft(CatchupStore.Draft(play, 60_000L, 0L, false, 2_000L))
            flush()
        }
        for (name in listOf("state.json", "listen.json")) {
            val file = File(app.filesDir, "spotify_catchup/$name")
            assertTrue(file.renameTo(File("${file.path}.bak")))
        }
        val next = CatchupStore(app)
        assertEquals(listOf(play), next.state.pending)
        assertEquals(play, next.draft?.entry)
    }
}
