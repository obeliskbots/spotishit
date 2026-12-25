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

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Astra review M14: a failed Canvas lookup is not kept, so the next lookup asks again; a URL and
 * a confirmed absence are kept; and the number of kept tracks is bounded.
 */
class CanvasUrlCacheTest {
    @Test
    fun aFailedLookupIsNotKeptAndTheNextLookupAsksAgain() = runBlocking {
        val cache = CanvasUrlCache(8)
        var calls = 0
        try {
            cache.lookup("a") { calls++; throw IOException("HTTP 503") }
            fail("the failure reaches the caller")
        } catch (expected: IOException) {
        }
        assertEquals(0, cache.size)
        assertEquals("https://example.invalid/a.mp4", cache.lookup("a") { calls++; "https://example.invalid/a.mp4" })
        assertEquals(2, calls)
    }

    @Test
    fun aUrlAndAConfirmedAbsenceAreKept() = runBlocking {
        val cache = CanvasUrlCache(8)
        var calls = 0
        cache.lookup("a") { calls++; "https://example.invalid/a.mp4" }
        cache.lookup("b") { calls++; null }
        assertEquals("https://example.invalid/a.mp4", cache.lookup("a") { calls++; "other" })
        assertNull(cache.lookup("b") { calls++; "other" })
        assertEquals(2, calls)
        assertEquals("https://example.invalid/a.mp4", cache.kept("a")?.url)
        assertTrue("a track without a Canvas is known as such", cache.kept("b") != null && cache.kept("b")?.url == null)
        assertNull("nobody asked", cache.kept("c"))
    }

    @Test
    fun theTrackUsedLongestAgoIsDroppedAtTheLimit() = runBlocking {
        val cache = CanvasUrlCache(2)
        cache.lookup("a") { "a" }
        cache.lookup("b") { "b" }
        cache.lookup("a") { "unused" }
        cache.lookup("c") { "c" }
        assertEquals(2, cache.size)
        assertEquals("a", cache.lookup("a") { "asked again" })
        assertEquals("b asked again", cache.lookup("b") { "b asked again" })
    }

    @Test
    fun stillPictureCanvasesAreNotVideos() {
        assertTrue(CanvasUrlCache.isVideo("https://canvaz.scdn.co/upload/artist/5wrPdOJmey0JaTBt320oD9/video/d8c7d250f48e4f2dbe74c974735c3d1c.cnvs.mp4"))
        assertTrue(CanvasUrlCache.isVideo("https://canvaz.scdn.co/upload/licensor/abc/video/def.cnvs.mp4?x=1"))
        assertFalse(CanvasUrlCache.isVideo("https://i.scdn.co/image/ab67ba69000024276cccccab00b6963d0f314b29"))
        assertFalse(CanvasUrlCache.isVideo("https://canvaz.scdn.co/upload/artist/abc/image/def.jpg"))
        assertFalse(CanvasUrlCache.isVideo("https://example.com/canvas/still.PNG"))
        assertFalse(CanvasUrlCache.isVideo(""))
        assertFalse(CanvasUrlCache.isVideo(null))
    }
}
