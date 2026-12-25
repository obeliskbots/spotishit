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
package com.music.spotui.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks which extensions keep the host's full idle window and which are closed sooner. */
class ExtensionIdleWindowTest {
    private val now = 10_000_000L

    private fun window(
        sourceAtMs: Long?,
        shown: Boolean = true,
        hiddenPauseMs: Long = 0L,
        playing: Boolean = true,
        saving: Boolean = false,
        copySinceMs: Long? = null,
    ) = SpotishitPlugins.idleWindowMs(sourceAtMs, now, shown, hiddenPauseMs, playing, saving, copySinceMs)

    @Test
    fun theCurrentPlaybackSourceKeepsTheFullWindow() {
        assertNull(window(sourceAtMs = now - 60_000L))
        assertNull(window(sourceAtMs = now - 60_000L, shown = false))
    }

    @Test
    fun anExtensionThatIsNotServingPlaybackClosesAfterAMinute() {
        // Never a playback source: for example it only filled the playback cache or lost a tap's
        // parallel lookup.
        assertEquals(60_000L, window(sourceAtMs = null))
        assertEquals(60_000L, window(sourceAtMs = null, shown = false))
        // A source from more than 15 minutes ago is not serving any more.
        assertEquals(60_000L, window(sourceAtMs = now - 16 * 60_000L))
    }

    /** The extension of the song before stayed for minutes while songs played from Google Drive. */
    @Test
    fun aSongThatPlaysFromACopyEndsTheFullWindow() {
        val began = now - 30_000L
        assertEquals(60_000L, window(sourceAtMs = began - 1L, copySinceMs = began))
        assertEquals(60_000L, window(sourceAtMs = began - 1L, shown = false, copySinceMs = began))
        // It has prepared the next song meanwhile.
        assertNull(window(sourceAtMs = began + 5_000L, copySinceMs = began))
    }

    @Test
    fun savingModesUseShorterWindows() {
        assertEquals(45_000L, window(sourceAtMs = null, saving = true))
        assertEquals(30_000L, window(sourceAtMs = null, shown = false, saving = true))
    }

    @Test
    fun aLongPauseWhileHiddenEndsTheFullWindow() {
        val source = now - 60_000L
        assertEquals(60_000L, window(sourceAtMs = source, shown = false, hiddenPauseMs = SpotishitPlugins.PAUSED_IDLE_AFTER_MS))
        assertNull(window(sourceAtMs = source, shown = false, hiddenPauseMs = SpotishitPlugins.PAUSED_IDLE_AFTER_MS - 1L))
        // Nothing playing while hidden, with no pause start, counts as a long pause too.
        assertEquals(60_000L, window(sourceAtMs = source, shown = false, playing = false))
        assertNull(window(sourceAtMs = source, shown = true, playing = false))
    }
}
