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

package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackDurationTest {
    @Test fun acceptsOnlyMatchingReadyMediaDuration() {
        assertEquals(291933, playbackDurationForRequest("q", "q", "1", "1", 291933))
        assertEquals(0, playbackDurationForRequest("other", "q", "1", "1", 291933))
        assertEquals(0, playbackDurationForRequest("q", "q", "1", "2", 291933))
        assertEquals(0, playbackDurationForRequest("q", "q", "1", "1", -1))
        assertEquals(0, playbackDurationForRequest("q", "q", "1", "1", Int.MAX_VALUE.toLong() + 1))
    }
}
