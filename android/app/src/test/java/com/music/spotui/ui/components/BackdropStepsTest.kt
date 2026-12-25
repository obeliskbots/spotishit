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
import org.junit.Test

/** When a decoration over the backdrop of Now Playing is drawn: with the backdrop, if that moves soon. */
class BackdropStepsTest {
    @Test
    fun `a decoration waits for a step of the backdrop that comes within one of the clock`() {
        BackdropSteps.next(1_000L)
        assertEquals(1L, BackdropSteps.untilStep(999L))
        assertEquals(FRAME_STEP_MS, BackdropSteps.untilStep(1_000L - FRAME_STEP_MS))
    }

    @Test
    fun `a decoration does not wait for a backdrop that was just drawn or rests`() {
        BackdropSteps.next(1_000L)
        assertEquals(0L, BackdropSteps.untilStep(1_000L - 2 * FRAME_STEP_MS))
        assertEquals(0L, BackdropSteps.untilStep(1_000L))
        assertEquals(0L, BackdropSteps.untilStep(60_000L))
    }
}
