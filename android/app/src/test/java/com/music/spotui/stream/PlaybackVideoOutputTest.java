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

package com.music.spotui.stream;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Checks that a Canvas video stops counting as visible when its output surface is removed. */
public class PlaybackVideoOutputTest {
    @Test
    public void lostOutputHidesTheVideoUntilTheNextFirstFrame() {
        PlaybackVideoState state = new PlaybackVideoState();
        state.state(3);
        state.firstFrame(0L);
        assertTrue(state.visible(false));
        state.outputLost();
        assertFalse(state.visible(false));
        // The player stays ready; buffering on the new surface keeps it hidden until a frame.
        state.state(2);
        assertFalse(state.visible(false));
        state.state(3);
        assertFalse(state.visible(false));
        state.firstFrame(0L);
        assertTrue(state.visible(false));
    }
}
