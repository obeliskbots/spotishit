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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The large cover of a page finds the copy of the same picture that a card showed. */
class SeenCoversTest {
    private val one = "0123456789abcdef01234567"
    private val two = "89abcdef0123456789abcdef"

    @Test
    fun aPictureIsFoundUnderItsOtherAddress() {
        val card = "https://image-cdn-ak.spotifycdn.com/image/ab67706c0000d72c$one"
        val page = "https://image-cdn-fa.spotifycdn.com/image/ab67706c0000da84$one"
        assertNull(SeenCovers.other(page))
        SeenCovers.note(card)
        assertEquals(card, SeenCovers.other(page))
        SeenCovers.note(page)
        assertNull("the page's own copy was shown last", SeenCovers.other(page))
    }

    @Test
    fun fourPicturesAreOneCoverOnlyInTheSameOrder() {
        val small = "ab67616d00001e02"
        val large = "ab67616d0000b273"
        val parts = listOf(one, two, one, two)
        val service = "https://mosaic.scdn.co/300/" + parts.joinToString("") { small + it }
        val drawn = "spotishit-mosaic:" + parts.joinToString("|") { "https://i.scdn.co/image/$large$it" }
        val other = "https://mosaic.scdn.co/640/" + parts.reversed().joinToString("") { large + it }
        assertEquals(SeenCovers.picture(service), SeenCovers.picture(drawn))
        assertEquals(parts.joinToString(""), SeenCovers.picture(service))
        assertEquals(parts.reversed().joinToString(""), SeenCovers.picture(other))
    }

    @Test
    fun anAddressThatNamesNoPictureIsLeftAlone() {
        for (url in listOf("", "https://example.org/", "https://seeded-session-images.scdn.co/v2/img/122/secondary/artist/x", "/data/cover.jpg")) {
            SeenCovers.note(url)
            assertNull(SeenCovers.other(url))
        }
    }
}
