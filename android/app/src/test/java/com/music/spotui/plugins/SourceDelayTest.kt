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
package com.music.spotui.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Checks how long a source has a song to itself before a tap asks the next one as well. */
class SourceDelayTest {
    private fun delayMs(offline: Boolean = false, weak: Boolean = false, saving: Boolean = false) =
        SpotishitPlugins.hedgeDelayMs(offline, weakConnection = weak, saving = saving)

    @Test
    fun aSourceThatSaysNothingIsJoinedLaterWhileSavingAndOnAWeakConnection() {
        assertNull(delayMs())
        assertEquals(6_000L, delayMs(saving = true))
        assertEquals(8_000L, delayMs(weak = true))
        assertEquals(8_000L, delayMs(weak = true, saving = true))
    }

    @Test
    fun withoutAConnectionTheSourcesAreAskedOneAfterAnother() {
        assertEquals(0L, delayMs(offline = true, weak = true, saving = true))
    }
}
