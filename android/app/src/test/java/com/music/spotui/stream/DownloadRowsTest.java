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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import org.junit.Test;

/** Unit tests for the download row state machine and the stall, retry and message rules. */
public class DownloadRowsTest {

    private static final String KEY = "spotify:track:song";
    private static final long MAX_AGE = 300_000L;

    @Test
    public void newRowIsDownloadingUntilItFinishes() {
        DownloadRows rows = new DownloadRows();
        long token = rows.begin(KEY, 1_000L);
        assertTrue(token != 0L);
        assertTrue(rows.isDownloading(KEY));
        assertEquals(DownloadRows.State.DOWNLOADING, rows.state(KEY));
        assertTrue(rows.finish(KEY, token, true, null));
        assertFalse(rows.isDownloading(KEY));
        assertEquals(DownloadRows.State.SAVED, rows.state(KEY));
        assertNull(rows.message(KEY));
    }

    @Test
    public void secondRequestWhileDownloadingIsRefused() {
        DownloadRows rows = new DownloadRows();
        assertTrue(rows.begin(KEY, 0L) != 0L);
        assertEquals(0L, rows.begin(KEY, 10L));
    }

    @Test
    public void failedRowKeepsItsShortReasonUntilTheNextRequest() {
        DownloadRows rows = new DownloadRows();
        long token = rows.begin(KEY, 0L);
        assertTrue(rows.finish(KEY, token, false, "Download stalled. Try again."));
        assertEquals(DownloadRows.State.FAILED, rows.state(KEY));
        assertEquals("Download stalled. Try again.", rows.message(KEY));
        assertTrue(rows.begin(KEY, 50L) != 0L);
        assertEquals(DownloadRows.State.DOWNLOADING, rows.state(KEY));
        assertNull(rows.message(KEY));
    }

    @Test
    public void finishWithAnOlderTokenChangesNothing() {
        DownloadRows rows = new DownloadRows();
        long first = rows.begin(KEY, 0L);
        assertTrue(rows.finish(KEY, first, false, "failed"));
        long second = rows.begin(KEY, 100L);
        assertFalse(rows.finish(KEY, first, true, null));
        assertEquals(DownloadRows.State.DOWNLOADING, rows.state(KEY));
        assertTrue(rows.finish(KEY, second, true, null));
        assertEquals(DownloadRows.State.SAVED, rows.state(KEY));
    }

    @Test
    public void finishOnAnIdleRowIsIgnored() {
        DownloadRows rows = new DownloadRows();
        assertFalse(rows.finish(KEY, 1L, true, null));
        assertEquals(DownloadRows.State.IDLE, rows.state(KEY));
    }

    @Test
    public void rowAtTheLimitIsExpiredToFailedWithTimeoutMessage() {
        DownloadRows rows = new DownloadRows();
        rows.begin(KEY, 1_000L);
        assertEquals(Collections.emptyList(), rows.expire(1_000L + MAX_AGE - 1L, MAX_AGE));
        assertTrue(rows.isDownloading(KEY));
        assertEquals(Collections.singletonList(KEY), rows.expire(1_000L + MAX_AGE, MAX_AGE));
        assertEquals(DownloadRows.State.FAILED, rows.state(KEY));
        assertEquals(DownloadRows.TIMED_OUT, rows.message(KEY));
        assertFalse(rows.isDownloading(KEY));
    }

    @Test
    public void lateCompletionAfterExpiryIsIgnored() {
        DownloadRows rows = new DownloadRows();
        long token = rows.begin(KEY, 0L);
        rows.expire(MAX_AGE, MAX_AGE);
        assertFalse(rows.finish(KEY, token, true, null));
        assertEquals(DownloadRows.State.FAILED, rows.state(KEY));
        assertEquals(DownloadRows.TIMED_OUT, rows.message(KEY));
    }

    @Test
    public void expireLeavesFinishedRowsAlone() {
        DownloadRows rows = new DownloadRows();
        long token = rows.begin(KEY, 0L);
        rows.finish(KEY, token, true, null);
        assertEquals(Collections.emptyList(), rows.expire(MAX_AGE * 10L, MAX_AGE));
        assertEquals(DownloadRows.State.SAVED, rows.state(KEY));
    }

    @Test
    public void clearForgetsEveryRowAfterARestart() {
        DownloadRows rows = new DownloadRows();
        rows.begin(KEY, 0L);
        rows.clear();
        assertFalse(rows.isDownloading(KEY));
        assertEquals(DownloadRows.State.IDLE, rows.state(KEY));
        assertTrue(rows.begin(KEY, 0L) != 0L);
    }

    @Test
    public void stallIsReportedOnlyAtOrAfterTheLimit() {
        assertFalse(DownloadRules.stalled(0L, DownloadRules.STALL_MS - 1L, DownloadRules.STALL_MS));
        assertTrue(DownloadRules.stalled(0L, DownloadRules.STALL_MS, DownloadRules.STALL_MS));
        assertFalse(DownloadRules.stalled(5_000L, 5_000L + 10L, DownloadRules.STALL_MS));
    }

    @Test
    public void nonPositiveStallLimitNeverStalls() {
        assertFalse(DownloadRules.stalled(0L, Long.MAX_VALUE, 0L));
        assertFalse(DownloadRules.stalled(0L, Long.MAX_VALUE, -5L));
    }

    @Test
    public void stalledTransferIsRetriedOnceThenFails() {
        assertTrue(DownloadRules.shouldRetry(DownloadRules.Failure.STALLED, 1));
        assertFalse(DownloadRules.shouldRetry(DownloadRules.Failure.STALLED, DownloadRules.MAX_ATTEMPTS));
    }

    @Test
    public void onlyStallsAreRetried() {
        for (DownloadRules.Failure failure : DownloadRules.Failure.values()) {
            if (failure == DownloadRules.Failure.STALLED) continue;
            assertFalse(failure.name(), DownloadRules.shouldRetry(failure, 1));
        }
    }

    @Test
    public void everyFailureHasAShortMessage() {
        for (DownloadRules.Failure failure : DownloadRules.Failure.values()) {
            String message = DownloadRules.message(failure);
            assertTrue(failure.name(), message != null && !message.isEmpty());
            assertTrue(failure.name() + ": " + message, message.length() <= 40);
        }
    }

    @Test
    public void rowLimitCoversTwoStallsAndTheSave() {
        assertTrue(DownloadRules.ROW_LIMIT_MS >= DownloadRules.MAX_ATTEMPTS * DownloadRules.STALL_MS + DownloadRules.SAVE_LIMIT_MS);
    }
}
