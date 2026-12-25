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

import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks that album pages are found again by name and artist, expire, and stay bounded. */
class AlbumPageCacheTest {
    private fun page(id: String) = AlbumPage(emptyList(), AlbumDetails(id = id))

    @After
    fun forget() = AlbumPageCache.clear()

    @Test
    fun aPageIsFoundAgainIgnoringCaseAndSpaces() {
        AlbumPageCache.put("MTG YOUNG BOY", "ANTMAG", page("a"), now = 0L)
        assertEquals("a", AlbumPageCache.get(" mtg young boy", "antmag ", now = 1_000L)?.details?.id)
        assertNull(AlbumPageCache.get("MTG YOUNG BOY", "someone else", now = 1_000L))
    }

    @Test
    fun anOldPageIsNotReturned() {
        AlbumPageCache.put("Album", "Artist", page("a"), now = 0L)
        assertNull(AlbumPageCache.get("Album", "Artist", now = 31 * 60 * 1000L))
    }

    @Test
    fun theOldestPagesAreDroppedPastTheLimit() {
        repeat(41) { AlbumPageCache.put("Album $it", "", page("$it"), now = 0L) }
        assertNull(AlbumPageCache.get("Album 0", "", now = 0L))
        assertEquals("40", AlbumPageCache.get("Album 40", "", now = 0L)?.details?.id)
    }

    @Test
    fun aReleaseIsNotShownForAnotherOfTheSameName() {
        AlbumPageCache.put("Album", "Artist", page("clean"), now = 0L)
        assertNull(AlbumPageCache.get("Album", "Artist", "explicit", now = 0L))
        assertEquals("clean", AlbumPageCache.get("Album", "Artist", "clean", now = 0L)?.details?.id)
        assertEquals("clean", AlbumPageCache.get("Album", "Artist", now = 0L)?.details?.id)
    }
}
