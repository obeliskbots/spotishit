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

import org.junit.Test;

/**
 * Unit tests for how one FFmpeg run is classified. A session that did not finish within the time
 * limit is a timeout, and is kept separate from a session that finished with an error.
 */
public class FfmpegRunOutcomeTest {

    @Test
    public void finishedWithSuccessCodeIsSuccess() {
        assertEquals(FfmpegRun.Outcome.SUCCESS, FfmpegRun.Outcome.classify(true, true));
    }

    @Test
    public void finishedWithErrorCodeIsFailure() {
        assertEquals(FfmpegRun.Outcome.FAILED, FfmpegRun.Outcome.classify(true, false));
    }

    @Test
    public void unfinishedSessionIsTimeoutWhateverItsCode() {
        assertEquals(FfmpegRun.Outcome.TIMED_OUT, FfmpegRun.Outcome.classify(false, false));
        assertEquals(FfmpegRun.Outcome.TIMED_OUT, FfmpegRun.Outcome.classify(false, true));
    }
}
