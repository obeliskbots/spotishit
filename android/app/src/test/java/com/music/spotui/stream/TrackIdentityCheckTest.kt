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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies the host's length rules for telling a different recording from the requested one. */
class TrackIdentityCheckTest {
    @Test
    fun catalogSourcesMustMatchClosely() {
        // A 2:46 cover against the 3:58 original.
        assertTrue(TrackIdentityCheck.lengthMismatch(166_000L, 238_000L, catalogSource = true))
        // Encoder padding and rounding stay within the margin.
        assertFalse(TrackIdentityCheck.lengthMismatch(166_000L, 167_500L, catalogSource = true))
        assertFalse(TrackIdentityCheck.lengthMismatch(300_000L, 307_000L, catalogSource = true))
        assertTrue(TrackIdentityCheck.lengthMismatch(300_000L, 309_000L, catalogSource = true))
    }

    @Test
    fun searchSourcesGetRoomForIntrosButNotForAnotherVersion() {
        // A video with a 15 s intro is accepted.
        assertFalse(TrackIdentityCheck.lengthMismatch(210_000L, 225_000L, catalogSource = false))
        // A sped-up version (1.25x) is not.
        assertTrue(TrackIdentityCheck.lengthMismatch(210_000L, 168_000L, catalogSource = false))
        // A different song of very different length is not.
        assertTrue(TrackIdentityCheck.lengthMismatch(166_000L, 238_000L, catalogSource = false))
    }

    @Test
    fun unknownLengthsNeverCount() {
        assertFalse(TrackIdentityCheck.lengthMismatch(0L, 200_000L, catalogSource = true))
        assertFalse(TrackIdentityCheck.lengthMismatch(200_000L, 0L, catalogSource = true))
        assertFalse(TrackIdentityCheck.lengthMismatch(200_000L, 3_000L, catalogSource = true))
    }

    @Test
    fun onlyAStatedRefusalMarksATrackUnplayable() {
        assertTrue(TrackIdentityCheck.catalogUnplayable(false))
        assertFalse(TrackIdentityCheck.catalogUnplayable(true))
        assertFalse(TrackIdentityCheck.catalogUnplayable(null))
    }
}
