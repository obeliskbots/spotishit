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

package com.music.spotui.play;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for the search overlay reopen debounce guard. */
public class SearchOverlayFocusGuardTest {

    @Test
    public void passiveFocusDefersWithinPostCloseWindow() {
        assertTrue(SearchOverlay.FocusGuard.shouldDeferOpen(true, 1_500L, 1_000L));
        assertFalse(SearchOverlay.FocusGuard.shouldDeferOpen(true, 1_700L, 1_000L));
        assertFalse(SearchOverlay.FocusGuard.shouldDeferOpen(true, 500L, 0L));
    }

    @Test
    public void explicitTapNeverDefersAfterClose() {
        assertFalse(SearchOverlay.FocusGuard.shouldDeferOpen(false, 1_050L, 1_000L));
        assertFalse(SearchOverlay.FocusGuard.shouldDeferOpen(false, 1_000L, 1_000L));
    }
}
