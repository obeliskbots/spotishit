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

package com.music.spotui.wear

import com.google.android.gms.wearable.DataMap
import com.music.spotui.wear.shared.WearProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the watch reads of the phone's report about the song. */
class NowStateTest {
    @Test
    fun aSongThatCannotBeLikedHasNoHeart() {
        val map = DataMap()
        assertTrue("a phone that does not report it", PhoneLink.parse(map).savable)
        map.putBoolean(WearProtocol.Now.SAVABLE, false)
        assertFalse(PhoneLink.parse(map).savable)
    }

    @Test
    fun anEpisodePlayedFasterMovesFaster() {
        val map = DataMap()
        assertEquals("a phone that does not report it", 1f, PhoneLink.parse(map).speed)
        map.putFloat(WearProtocol.Now.SPEED, 1.5f)
        val now = NowState(playing = true, positionMs = 10_000L, positionAtMs = 1_000L, durationMs = 3_600_000L, speed = PhoneLink.parse(map).speed)
        assertEquals(40_000L, now.positionNow(21_000L))
    }

    @Test
    fun theTileIsDrawnAgainForEveryChangeItShows() {
        assertTrue("a new process does not know what the tile shows", SpotishitTile.shows(NowState()))
        val song = NowState(title = "Song", artist = "One", playing = true)
        SpotishitTile.shows(song)
        assertFalse("another position", SpotishitTile.shows(song.copy(positionMs = 9_000L, liked = true)))
        assertTrue("paused right after the song began", SpotishitTile.shows(song.copy(playing = false)))
        assertTrue("a cover version", SpotishitTile.shows(song.copy(artist = "Two", playing = false)))
    }
}
