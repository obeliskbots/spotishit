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

package com.music.spotui.data.cache;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.music.spotui.stream.PlaybackStart;
import org.junit.Test;

/** Unit tests for Direct rate-limit backoff guards, cache-hit accounting, and cascade prevention. */
public class FeedSnapshotCacheMetaTest {

    @Test
    public void exponentialBackoffPreventsSkipCascadeAndClearsOnSuccess() {
        PlaybackStart.resetBackoff();
        assertFalse(PlaybackStart.isInBackoff());
        assertEquals(0L, PlaybackStart.backoffRemainingMs());

        String query = "spotify:track:4PTG3Z6ehGkBFwjybzWkR8";
        PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 429");
        assertTrue(PlaybackStart.isInBackoff());
        assertTrue(PlaybackStart.backoffRemainingMs() > 0L);
        assertTrue(PlaybackStart.isRateLimitOrLicenseFailure(null, query));

        PlaybackStart.resetBackoffOnSuccess(null, query);
        assertFalse(PlaybackStart.isInBackoff());
        assertEquals(0L, PlaybackStart.backoffRemainingMs());
        assertFalse(PlaybackStart.isRateLimitOrLicenseFailure(null, query));
    }

    @Test
    public void cacheHitTrackingAndDiagnosticsSummaryReportCounters() {
        PlaybackStart.resetBackoff();
        String query = "spotify:track:cached123";
        PlaybackStart.noteCacheHit(null, query, "playback-cache");
        assertTrue(PlaybackStart.wasCacheHit(query));
        assertTrue(PlaybackStart.cacheHitCount() >= 1L);
        assertTrue(PlaybackStart.diagnosticsSummary().contains("backoffRemainingMs=0"));
    }
}
