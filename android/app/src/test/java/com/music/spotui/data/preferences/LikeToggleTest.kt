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

package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests the target and the notice of the like controls. The target is the opposite
 * of the state the control shows and is requested from Spotify as one value.
 */
class LikeToggleTest {

    @Test
    fun tappingALikedSongTargetsUnliked() {
        assertEquals(false, LikeToggle.target(currentlyLiked = true))
    }

    @Test
    fun tappingAnUnlikedSongTargetsLiked() {
        assertEquals(true, LikeToggle.target(currentlyLiked = false))
    }

    @Test
    fun messageNamesTheStateThatWasApplied() {
        assertEquals("Added to Liked Songs", LikeToggle.message(target = true))
        assertEquals("Removed from Liked Songs", LikeToggle.message(target = false))
    }
}
