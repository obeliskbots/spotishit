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

package com.music.spotui.extensions

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Unit tests for [ExtensionAttention]: extension-written messages appear only near their page. */
class ExtensionAttentionTest {
    private var now = 1_000_000L

    @Before
    fun setUp() {
        ExtensionAttention.resetForTest()
        ExtensionAttention.clock = { now }
    }

    @After
    fun tearDown() {
        ExtensionAttention.resetForTest()
    }

    @Test
    fun messagesShowOnlyWhileThePageIsOpenOrRecentlyLeft() {
        val id = "orpheon.cyan"
        assertFalse(ExtensionAttention.allowsNotice(id))

        ExtensionAttention.pageOpened(id)
        assertTrue(ExtensionAttention.allowsNotice(id))
        assertFalse(ExtensionAttention.allowsNotice("orpheon.other"))

        ExtensionAttention.pageClosed(id)
        now += ExtensionAttention.RECENT_MS
        assertTrue(ExtensionAttention.allowsNotice(id))
        now += 1
        assertFalse(ExtensionAttention.allowsNotice(id))
    }

    @Test
    fun pageAndConsoleOpenTogetherKeepMessagesUntilBothClose() {
        val id = "com.music.spotui.plugin.monochrome"
        ExtensionAttention.pageOpened(id)
        ExtensionAttention.pageOpened(id)
        ExtensionAttention.pageClosed(id)
        now += ExtensionAttention.RECENT_MS * 2
        assertTrue(ExtensionAttention.allowsNotice(id))
        ExtensionAttention.pageClosed(id)
        now += ExtensionAttention.RECENT_MS + 1
        assertFalse(ExtensionAttention.allowsNotice(id))
    }

    @Test
    fun unattributedMessagesShowOnlyNearAnyExtensionPage() {
        var shown = 0
        assertFalse(ExtensionAttention.offerUnattributed { shown++ })
        ExtensionAttention.pageOpened("any")
        assertTrue(ExtensionAttention.offerUnattributed { shown++ })
        ExtensionAttention.pageClosed("any")
        now += ExtensionAttention.RECENT_MS + 1
        assertFalse(ExtensionAttention.offerUnattributed { shown++ })
        assertEquals(1, shown)
    }

    @Test
    fun warningsShowOnlyForTheExtensionInUse() {
        val ak1ra = "com.music.spotui.plugin.ak1ra"
        val cyan = "com.music.spotui.plugin.cyan"
        // An extension that only works in the background shows no warning.
        assertFalse(ExtensionAttention.allowsWarning(ak1ra))

        // The extension that supplies the playing song may warn; the others may not.
        ExtensionAttention.playing(cyan)
        assertTrue(ExtensionAttention.allowsWarning(cyan))
        assertFalse(ExtensionAttention.allowsWarning(ak1ra))

        // A song pinned to an extension makes it in use for a while.
        ExtensionAttention.used(ak1ra)
        now += ExtensionAttention.IN_USE_MS
        assertTrue(ExtensionAttention.allowsWarning(ak1ra))
        now += 1
        assertFalse(ExtensionAttention.allowsWarning(ak1ra))

        var shown = 0
        assertFalse(ExtensionAttention.warn(ak1ra, "Ak1ra needs a quick browser check") { shown++ })
        ExtensionAttention.pageOpened(ak1ra)
        assertTrue(ExtensionAttention.warn(ak1ra, "Ak1ra needs a quick browser check") { shown++ })
        assertEquals(1, shown)
    }

    @Test
    fun anExtensionAskedForASongStopsWarningOnceAnotherOnePlaysIt() {
        val spotiflac = "orpheon.spotiflac"
        val flac = "orpheon.audio.lossless.flac"
        // The listener asks one extension for the song; it counts as in use while it is tried.
        ExtensionAttention.used(spotiflac)
        assertTrue(ExtensionAttention.allowsWarning(spotiflac))

        // Another extension plays the song, so the first one's later check is not offered.
        now += 5_000L
        ExtensionAttention.playing(flac)
        assertFalse(ExtensionAttention.allowsWarning(spotiflac))
        assertTrue(ExtensionAttention.allowsWarning(flac))

        // The extension that plays the song keeps its own use.
        ExtensionAttention.used(flac)
        ExtensionAttention.playing(flac)
        ExtensionAttention.playing(null)
        assertTrue(ExtensionAttention.allowsWarning(flac))
    }
}
