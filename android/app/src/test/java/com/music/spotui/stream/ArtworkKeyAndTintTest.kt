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

package com.music.spotui.stream

import androidx.compose.ui.graphics.Color
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.di.findHistoryCover
import com.music.spotui.ui.screens.activeControlTint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkKeyAndTintTest {

    @Test
    fun savedArtworkCanUseHistoryWhenADownloadHasNoCoverUrl() {
        val history = listOf(
            HistoryEntry(3, 31, "Intro", "Other artist", image = "other"),
            HistoryEntry(2, 21, "Intro", "Band", image = "related"),
            HistoryEntry(1, 11, "Intro", "Band", image = "exact"),
        )

        assertEquals("exact", findHistoryCover(history, 11, "Intro", "Band"))
        assertEquals("related", findHistoryCover(history, 100, " Intro ", "band, Guest"))
        assertNull(findHistoryCover(history, 100, "Intro", "Unrelated artist"))
    }

    @Test
    fun sessionArtworkChecksOtherSizesAndTheCanonicalCdn() {
        val hash = "a1a00ee8fcd11501c446ad47"
        val alias = "https://image-cdn-fa.spotifycdn.com/image/ab67616d0000b273$hash"
        val small = "https://i.scdn.co/image/ab67616d00004851$hash"
        assertEquals(alias, NowArtwork.cacheUrls(alias).first())
        org.junit.Assert.assertTrue(small in NowArtwork.cacheUrls(alias))
        assertEquals(small, NowArtwork.cacheUrls("spotify:image:ab67616d00004851$hash").first())
    }

    @Test
    fun spotifyAlbumCoverSizesShareSingleCacheKeyAcrossCdnHosts() {
        val hash = "a1a00ee8fcd11501c446ad47"
        val small = "https://i.scdn.co/image/ab67616d00004851$hash"
        val medium = "https://i.scdn.co/image/ab67616d00001e02$hash"
        val large = "https://i.scdn.co/image/ab67616d0000b273$hash"
        val faCdn = "https://image-cdn-fa.spotifycdn.com/image/ab67616d0000b273$hash"

        val kSmall = PlaybackArtworkStore.key(small)
        val kMedium = PlaybackArtworkStore.key(medium)
        val kLarge = PlaybackArtworkStore.key(large)
        val kFa = PlaybackArtworkStore.key(faCdn)

        assertEquals(kLarge, kSmall)
        assertEquals(kLarge, kMedium)
        assertEquals(kLarge, kFa)

        val other = PlaybackArtworkStore.key("https://i.scdn.co/image/ab67616d0000b273495ce6da9aeb159e94eaa453")
        assertNotEquals(kLarge, other)
    }

    @Test
    fun aSavedCoverIsFoundAtOnceAndAfterAStart() {
        val folder = java.nio.file.Files.createTempDirectory("covers").toFile()
        try {
            val hash = "a1a00ee8fcd11501c446ad47"
            val large = "https://i.scdn.co/image/ab67616d0000b273$hash"
            val jpeg = byteArrayOf(-1, 0xD8.toByte(), 1, 2, -1, 0xD9.toByte())
            val store = PlaybackArtworkStore(folder)
            assertNull("nothing is saved yet", store.existing(large))
            org.junit.Assert.assertTrue(store.save(large, jpeg))
            val saved = store.existing(large)
            assertEquals(6L, saved?.length())
            assertEquals("every size of the cover has the same copy", saved, store.existing("https://i.scdn.co/image/ab67616d00004851$hash"))
            assertNull(store.existing("https://i.scdn.co/image/other"))

            assertEquals("a later start finds it", saved, PlaybackArtworkStore(folder).existing(large))
            org.junit.Assert.assertTrue(saved!!.delete())
            assertNull("a copy that was removed is not offered", store.existing(large))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun theLargeAddressReplacesMediumAndSmallCovers() {
        val hash = "a1a00ee8fcd11501c446ad47"
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273$hash",
            NowArtwork.large("https://i.scdn.co/image/ab67616d00001e02$hash"),
        )
        assertEquals(
            "https://i.scdn.co/image/ab67616d0000b273$hash",
            NowArtwork.large("https://i.scdn.co/image/ab67616d00004851$hash"),
        )
    }

    @Test
    fun activeControlTintUsesHighlightWhenThemeAccentIsWhiteOrGray() {
        val highlight = Color(0xFFFF4D6A)
        // Pure Black accent is pure white (#FFFFFF) — must switch to highlight for visibility.
        assertEquals(highlight, activeControlTint(accent = Color(0xFFFFFFFF), highlight = highlight))
        // Graphite accent is light gray (#D6D6D6) — also low saturation, switches to highlight.
        assertEquals(highlight, activeControlTint(accent = Color(0xFFD6D6D6), highlight = highlight))
        // Chromatic accents (Default light blue, Forest Glass mint, Neon Arcade teal) are preserved.
        val defaultAccent = Color(0xFFBEEBFF)
        assertEquals(defaultAccent, activeControlTint(accent = defaultAccent, highlight = highlight))
        val mintAccent = Color(0xFF87DBAD)
        assertEquals(mintAccent, activeControlTint(accent = mintAccent, highlight = highlight))
    }
}
