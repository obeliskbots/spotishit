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
package com.music.spotui.downloads

import android.app.Application
import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies that [DownloadActivity] keeps an entry only while a song has a mark to show: reading
 * a row adds nothing, and an entry is removed when its mark clears.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadActivityRowsTest {

    @Test
    fun readingRowsAddsNoEntries() {
        repeat(50) { index ->
            val url = "rows-read-$index"
            assertNull(DownloadActivity.row(url).value)
            assertFalse(DownloadActivity.isTracked(url))
        }
    }

    @Test
    fun savedSongIsRemovedAfterItsDoneMark() {
        val url = "rows-saved"
        DownloadActivity.running(url)
        assertEquals(DownloadActivity.Phase.RUNNING, DownloadActivity.row(url).value?.phase)
        val held = DownloadActivity.row(url)
        DownloadActivity.finished(url, saved = true)
        assertEquals(DownloadActivity.Phase.DONE, DownloadActivity.row(url).value?.phase)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))

        assertFalse(DownloadActivity.isTracked(url))
        assertNull(DownloadActivity.row(url).value)
        assertNull("a row still holding the old state sees the mark clear", held.value)
    }

    @Test
    fun unqueuedAndForgottenSongsAreRemoved() {
        DownloadActivity.queued(listOf("rows-q1", "rows-q2"))
        assertTrue(DownloadActivity.isTracked("rows-q1"))
        assertEquals(DownloadActivity.Phase.QUEUED, DownloadActivity.row("rows-q2").value?.phase)

        DownloadActivity.unqueued(listOf("rows-q1"))
        DownloadActivity.forget("rows-q2")

        assertFalse(DownloadActivity.isTracked("rows-q1"))
        assertFalse(DownloadActivity.isTracked("rows-q2"))
    }

    @Test
    fun songPickedUpAgainGetsAFreshState() {
        val url = "rows-again"
        DownloadActivity.queued(listOf(url))
        DownloadActivity.unqueued(listOf(url))
        DownloadActivity.queued(listOf(url))
        assertEquals(DownloadActivity.Phase.QUEUED, DownloadActivity.row(url).value?.phase)
        DownloadActivity.forget(url)
    }
}
