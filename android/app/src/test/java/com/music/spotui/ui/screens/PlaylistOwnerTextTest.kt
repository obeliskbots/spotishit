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

package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner line of a playlist's page. */
class PlaylistOwnerTextTest {

    @Test
    fun anOwnerWhoIsNotKnownYetIsNotNamed() {
        assertEquals(" ", ownerText(null, madeForYou = false, others = 0))
        assertEquals(" ", ownerText(null, madeForYou = false, others = 2))
    }

    @Test
    fun aKnownOwnerIsNamedWithTheOthers() {
        assertEquals("Ann", ownerText("Ann", madeForYou = false, others = 0))
        assertEquals("Ann and 1 other", ownerText("Ann", madeForYou = false, others = 1))
        assertEquals("Ann and 3 others", ownerText("Ann", madeForYou = false, others = 3))
        assertEquals("Spotishit", ownerText("", madeForYou = false, others = 0))
        assertEquals("Made for you", ownerText("Spotify", madeForYou = true, others = 0))
        assertEquals("Spotify", ownerText("Spotify", madeForYou = false, others = 0))
    }

    @Test
    fun onlyThePlaylistsSpotifyMakesForAListenerAreMadeForYou() {
        val personal = listOf(
            "37i9dQZF1E35DXyZ86HUhE", // A daily mix.
            "37i9dQZF1E4vD3mTX6HDyJ", // The station of an artist.
            "37i9dQZEVXbn5u1VzLm0FI", // Release Radar.
            "37i9dQZEVXcT0Lj6wNfmd5", // Discover Weekly.
        )
        val everyones = listOf(
            "37i9dQZF1DXcBWIGoYBM5M", // Today's Top Hits.
            "37i9dQZF1DZ06evO18A72E", // A "This Is" playlist.
            "37i9dQZEVXbMDoHDwVN2tF", // A chart.
            "1G8IpkZKobrIlXcVPoSIuf", // A listener's own playlist.
        )
        personal.forEach { assertTrue(it, isPersonalPlaylist(it)) }
        everyones.forEach { assertFalse(it, isPersonalPlaylist(it)) }
    }
}
