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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import org.junit.Test;

/**
 * Checks the order of the Home invitation cards: the GitHub card first, and the Discord card only
 * once the GitHub card is done and enough later launches have been counted.
 */
public class GithubNudgeTest {

    @Test
    public void githubCardComesFirst() {
        assertEquals(GithubNudge.NONE, GithubNudge.stage(10, 15, false, 0, 0, false));
        assertEquals(GithubNudge.GITHUB, GithubNudge.stage(15, 15, false, 0, 0, false));
        // Discord counts are ignored while the GitHub card has not been closed.
        assertEquals(GithubNudge.GITHUB, GithubNudge.stage(40, 15, false, 70, 50, false));
    }

    @Test
    public void discordCardFollowsAfterLaterLaunches() {
        assertEquals(GithubNudge.NONE, GithubNudge.stage(20, 15, true, 0, 0, false));
        assertEquals(GithubNudge.NONE, GithubNudge.stage(20, 15, true, 49, 50, false));
        assertEquals(GithubNudge.DISCORD, GithubNudge.stage(20, 15, true, 50, 50, false));
        assertEquals(GithubNudge.NONE, GithubNudge.stage(20, 15, true, 90, 50, true));
    }

    @Test
    public void discordThresholdStaysInRange() {
        Random random = new Random(7);
        for (int i = 0; i < 500; i++) {
            int threshold = GithubNudge.discordThreshold(random);
            assertTrue(threshold >= GithubNudge.DISCORD_MIN_OPENS && threshold <= GithubNudge.DISCORD_MAX_OPENS);
        }
    }
}
