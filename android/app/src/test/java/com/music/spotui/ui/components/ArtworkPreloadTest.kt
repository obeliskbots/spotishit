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

package com.music.spotui.ui.components

import com.music.spotui.ui.ImageLoaderModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPreloadTest {

    @Test
    fun movingForwardReadsTheRowsAfterTheViewportNearestFirst() {
        assertEquals(listOf(11, 12, 13), ArtworkPreload.window(first = 2, last = 10, total = 100, forward = true, ahead = 3))
    }

    @Test
    fun movingBackReadsTheRowsBeforeTheViewportNearestFirst() {
        assertEquals(listOf(19, 18, 17), ArtworkPreload.window(first = 20, last = 30, total = 100, forward = false, ahead = 3))
    }

    @Test
    fun theWindowStopsAtBothEndsOfTheList() {
        assertEquals(listOf(98, 99), ArtworkPreload.window(first = 90, last = 97, total = 100, forward = true, ahead = 12))
        assertEquals(listOf(1, 0), ArtworkPreload.window(first = 2, last = 9, total = 100, forward = false, ahead = 12))
        assertTrue(ArtworkPreload.window(first = 90, last = 99, total = 100, forward = true, ahead = 12).isEmpty())
        assertTrue(ArtworkPreload.window(first = 0, last = 9, total = 100, forward = false, ahead = 12).isEmpty())
    }

    @Test
    fun anEmptyOrInvalidViewportReadsNothing() {
        assertTrue(ArtworkPreload.window(first = -1, last = -1, total = 10, forward = true, ahead = 12).isEmpty())
        assertTrue(ArtworkPreload.window(first = 5, last = 4, total = 10, forward = true, ahead = 12).isEmpty())
        assertTrue(ArtworkPreload.window(first = 0, last = 3, total = 0, forward = true, ahead = 12).isEmpty())
        assertTrue(ArtworkPreload.window(first = 0, last = 3, total = 10, forward = true, ahead = 0).isEmpty())
    }

    @Test
    fun theDirectionFollowsTheFirstVisibleRow() {
        assertTrue(ArtworkPreload.forward(previousFirst = null, first = 0, wasForward = false))
        assertTrue(ArtworkPreload.forward(previousFirst = 4, first = 6, wasForward = false))
        assertFalse(ArtworkPreload.forward(previousFirst = 6, first = 4, wasForward = true))
        // A change of the last visible row alone keeps the direction.
        assertFalse(ArtworkPreload.forward(previousFirst = 6, first = 6, wasForward = false))
        assertTrue(ArtworkPreload.forward(previousFirst = 6, first = 6, wasForward = true))
    }

    @Test
    fun lowEndPhonesReadFewerRowsAndUseFewerDiskThreads() {
        assertTrue(ArtworkPreload.aheadFor(lowEnd = true) < ArtworkPreload.aheadFor(lowEnd = false))
        assertEquals(2, ImageLoaderModule.diskThreads(lowEnd = true))
        assertEquals(3, ImageLoaderModule.diskThreads(lowEnd = false))
        assertTrue(ImageLoaderModule.memoryCacheScreens(lowEnd = true) < ImageLoaderModule.memoryCacheScreens(lowEnd = false))
        assertTrue(ImageLoaderModule.bitmapPoolScreens(lowEnd = true) < ImageLoaderModule.bitmapPoolScreens(lowEnd = false))
        assertTrue(ImageLoaderModule.arrayPoolBytes(lowEnd = true) < ImageLoaderModule.arrayPoolBytes(lowEnd = false))
    }
}
