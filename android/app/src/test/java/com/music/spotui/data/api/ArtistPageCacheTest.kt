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

import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks which artist pages are kept for the session, and for how long. */
class ArtistPageCacheTest {
    private val releases = listOf(AlbumsModel(1, "Artist", "", "Release", "2024"))

    private fun page(id: String) = ArtistOverviewModel(id = id, name = "Artist $id", discography = releases)

    @After
    fun forget() = ArtistPageCache.clear()

    @Test
    fun aPageOpenedBeforeIsKeptForHalfAnHour() {
        ArtistPageCache.put(page("a"), now = 0L)
        assertEquals("Artist a", ArtistPageCache.get("a", now = 30 * 60 * 1000L)?.name)
        assertNull(ArtistPageCache.get("a", now = 31 * 60 * 1000L))
    }

    @Test
    fun aPageWithoutItsWholeDiscographyIsReadAgain() {
        ArtistPageCache.put(page("a").copy(discographyPending = true), now = 0L)
        ArtistPageCache.put(page("b").copy(discography = emptyList()), now = 0L)
        assertNull(ArtistPageCache.get("a", now = 0L))
        assertNull(ArtistPageCache.get("b", now = 0L))
    }

    @Test
    fun anArtistKnownByNameOnlyHasNoKeptPage() {
        ArtistPageCache.put(page(""), now = 0L)
        assertNull(ArtistPageCache.get("", now = 0L))
    }

    @Test
    fun theOldestPagesAreDroppedPastTheLimit() {
        repeat(13) { ArtistPageCache.put(page("$it"), now = 0L) }
        assertNull(ArtistPageCache.get("0", now = 0L))
        assertEquals("Artist 12", ArtistPageCache.get("12", now = 0L)?.name)
    }
}
