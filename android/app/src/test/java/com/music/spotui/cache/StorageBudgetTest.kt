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
package com.music.spotui.cache

import com.music.spotui.cache.StorageBudget.Group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks how the storage limit is divided between cached songs and the rest of the app's storage. */
class StorageBudgetTest {
    private val mb = CacheSettings.MB
    private val gb = CacheSettings.GB

    @Test
    fun songsGetWhatTheRestLeaves() {
        // A 2 GB limit keeps a 40 MB margin free.
        assertEquals(1160 * mb, StorageBudget.songBudget(2 * gb, 800 * mb))
        assertEquals(0L, StorageBudget.songBudget(1 * gb, 3 * gb))
    }

    @Test
    fun marginStaysSmall() {
        assertEquals(10 * mb, StorageBudget.marginBytes(250 * mb))
        assertEquals(20 * mb, StorageBudget.marginBytes(1 * gb))
        assertEquals(64 * mb, StorageBudget.marginBytes(100 * gb))
    }

    @Test
    fun imageAndWebSharesScaleWithinBounds() {
        assertEquals(32 * mb, StorageBudget.imageShareBytes(250 * mb))
        assertEquals(100 * mb, StorageBudget.imageShareBytes(2 * gb))
        assertEquals(250 * mb, StorageBudget.imageShareBytes(100 * gb))
        assertEquals(48 * mb, StorageBudget.webShareBytes(250 * mb))
        assertEquals(384 * mb, StorageBudget.webShareBytes(100 * gb))
        assertEquals(StorageBudget.webShareBytes(2 * gb) / 2 / 1024, StorageBudget.browserCacheKb(2 * gb))
    }

    @Test
    fun extensionCachesCountAtTheirShare() {
        assertEquals(24 * mb, StorageBudget.extensionCacheShareBytes(400 * mb))
        assertEquals(100 * mb, StorageBudget.extensionCacheShareBytes(2 * gb))
        assertEquals(200 * mb, StorageBudget.extensionCacheShareBytes(200 * gb))
        val breakdown = StorageBudget.Breakdown(
            mapOf(Group.EXTENSION_CACHE to 180 * mb, Group.ADD_ONS to 20 * mb, Group.APP_DATA to 100 * mb),
        )
        assertEquals(120 * mb + 100 * mb, StorageBudget.outsideAt(breakdown, 0L, 2 * gb))
    }

    @Test
    fun outsideCountsImagesAndWebAtTheirShares() {
        val breakdown = StorageBudget.Breakdown(
            mapOf(
                Group.SONGS to 900 * mb,
                Group.IMAGES to 400 * mb,
                Group.WEB to 600 * mb,
                Group.APP_DATA to 300 * mb,
            ),
        )
        // At 2 GB the image share is 100 MB and the web share about 166 MB.
        val expected = 300 * mb + 100 * mb + StorageBudget.webShareBytes(2 * gb)
        assertEquals(expected, StorageBudget.outsideAt(breakdown, 900 * mb, 2 * gb))
        // Caches already under their shares count as they are.
        val small = StorageBudget.Breakdown(mapOf(Group.IMAGES to 10 * mb, Group.APP_DATA to 50 * mb))
        assertEquals(60 * mb, StorageBudget.outsideAt(small, 0L, 2 * gb))
    }

    @Test
    fun recognisesWebCachesAndTemporaryFiles() {
        assertEquals(Group.WEB, StorageBudget.cacheGroupByName("WebView", directory = true))
        assertEquals(Group.WEB, StorageBudget.cacheGroupByName("webview_123", directory = true))
        assertEquals(Group.WEB, StorageBudget.cacheGroupByName("abcd.default", directory = true))
        assertEquals(Group.TEMPORARY, StorageBudget.cacheGroupByName("pack.zip", directory = false))
        assertEquals(Group.TEMPORARY, StorageBudget.cacheGroupByName("song.part", directory = false))
        assertNull(StorageBudget.cacheGroupByName("pack.zip", directory = true))
        // Songs that were being written for Google Drive or tagged when Android ended the app.
        for (name in listOf("drive-1b9d6bcd.flac", "spotishit-tags-42.m4a", "spotishit-lyrics-42.m4a", "folder-lyrics-42.flac", "folder-move-42.flac")) {
            assertEquals(Group.TEMPORARY, StorageBudget.cacheGroupByName(name, directory = false))
        }
        for (name in listOf("direct-download-1b9d6bcd", "drmare-1b9d6bcd", "direct-save", "update")) {
            assertEquals(Group.TEMPORARY, StorageBudget.cacheGroupByName(name, directory = true))
        }
        assertNull(StorageBudget.cacheGroupByName("settings.json", directory = false))
    }
}
