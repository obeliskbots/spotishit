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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for the decision rules behind the saved-music repair and duplicate recovery. */
public class RepairRulesTest {

    private static final String WALK = "Walk Thru Fire - Vicetone [870643605].m4a";
    private static final String WALK_COPY = "Walk Thru Fire - Vicetone [870643605] (1).m4a";

    @Test
    public void missingFileIsNeverAttempted() {
        assertEquals(RepairRules.Action.MISSING, RepairRules.repairAction(false, true, true, false, false));
    }

    @Test
    public void attemptedFileIsNotRetriedEvenWhenStampIsAbsent() {
        assertEquals(RepairRules.Action.ATTEMPTED, RepairRules.repairAction(true, true, true, true, false));
    }

    @Test
    public void privateCopyIsNotMovedByRepair() {
        assertEquals(RepairRules.Action.PRIVATE_COPY, RepairRules.repairAction(true, false, true, false, false));
    }

    @Test
    public void unregisteredFileIsSkipped() {
        assertEquals(RepairRules.Action.UNREGISTERED, RepairRules.repairAction(true, true, false, false, false));
    }

    @Test
    public void stampedFileIsRecordedAsTagged() {
        assertEquals(RepairRules.Action.TAGGED, RepairRules.repairAction(true, true, true, false, true));
    }

    @Test
    public void untaggedRegisteredFileIsRetagged() {
        assertEquals(RepairRules.Action.RETAG, RepairRules.repairAction(true, true, true, false, false));
    }

    @Test
    public void replacementIsAcceptedWhenEverythingAgrees() {
        assertTrue(RepairRules.replacementVerified(6323159L, true, 6323159L, 6323159L, 200000L, 200100L));
    }

    @Test
    public void replacementIsRejectedWhenRowSizeLags() {
        assertFalse(RepairRules.replacementVerified(6323159L, true, -1L, 6323159L, 200000L, 200000L));
        assertFalse(RepairRules.replacementVerified(6323159L, true, 6309274L, 6323159L, 200000L, 200000L));
    }

    @Test
    public void replacementIsRejectedWhenFileSizeOrBytesDiffer() {
        assertFalse(RepairRules.replacementVerified(6323159L, true, 6323159L, 6309274L, 200000L, 200000L));
        assertFalse(RepairRules.replacementVerified(6323159L, false, 6323159L, 6323159L, 200000L, 200000L));
    }

    @Test
    public void replacementIsRejectedWhenDurationIsUnknownOrDrifts() {
        assertFalse(RepairRules.replacementVerified(10L, true, 10L, 10L, -1L, 200000L));
        assertFalse(RepairRules.replacementVerified(10L, true, 10L, 10L, 200000L, 0L));
        assertFalse(RepairRules.replacementVerified(10L, true, 10L, 10L, 200000L, 201501L));
        assertTrue(RepairRules.replacementVerified(10L, true, 10L, 10L, 200000L, 201500L));
    }

    @Test
    public void replacementIsRejectedForEmptyContent() {
        assertFalse(RepairRules.replacementVerified(0L, true, 0L, 0L, 200000L, 200000L));
    }

    @Test
    public void durationMatchesRequiresBothValuesKnown() {
        assertTrue(RepairRules.durationMatches(1000L, 1000L));
        assertFalse(RepairRules.durationMatches(0L, 1000L));
        assertFalse(RepairRules.durationMatches(1000L, -5L));
    }

    @Test
    public void sameContainerComparesExtensionsIgnoringCase() {
        assertTrue(RepairRules.sameContainer("a [1].m4a", "spotishit-tags-42.M4A"));
        assertFalse(RepairRules.sameContainer("a [1].m4a", "a [1].flac"));
        assertFalse(RepairRules.sameContainer("a [1].aac", "a [1].m4a"));
        assertFalse(RepairRules.sameContainer("no extension", "x.m4a"));
        assertFalse(RepairRules.sameContainer("trailing.", "trailing."));
    }

    @Test
    public void originalNameStripsOnlyTheNumberedSuffix() {
        assertEquals(WALK, RepairRules.originalName(WALK_COPY));
        assertEquals("Song [1].m4a", RepairRules.originalName("Song [1] (12).m4a"));
        assertNull(RepairRules.originalName(WALK));
        assertNull(RepairRules.originalName("Song [1] (1)"));
        assertNull(RepairRules.originalName("Song (live) [1].m4a"));
        assertNull(RepairRules.originalName(null));
    }

    @Test
    public void duplicateActionKeepsOnlyCopyAndDifferentBytes() {
        assertEquals(RepairRules.Duplicate.NOT_NUMBERED, RepairRules.duplicateAction(WALK, true, true));
        assertEquals(RepairRules.Duplicate.ONLY_COPY, RepairRules.duplicateAction(WALK_COPY, false, false));
        assertEquals(RepairRules.Duplicate.ONLY_COPY, RepairRules.duplicateAction(WALK_COPY, false, true));
        assertEquals(RepairRules.Duplicate.DIFFERENT_BYTES, RepairRules.duplicateAction(WALK_COPY, true, false));
        assertEquals(RepairRules.Duplicate.IDENTICAL, RepairRules.duplicateAction(WALK_COPY, true, true));
    }

    @Test
    public void journalRoundTrips() {
        String value = RepairRules.journal("/data/files/retag-backup/retag-1.bak", "AAAA", 42L, "BBBB", 40L, true);
        String[] parts = RepairRules.parseJournal(value);
        assertArrayEquals(new String[]{"/data/files/retag-backup/retag-1.bak", "AAAA", "42", "BBBB", "40", "1"}, parts);
    }

    @Test
    public void untaggedJournalRecordsZeroFlag() {
        String value = RepairRules.journal("/data/files/retag-backup/retag-2.bak", "AAAA", 42L, "BBBB", 40L, false);
        assertEquals("0", RepairRules.parseJournal(value)[5]);
    }

    @Test
    public void legacyFiveFieldJournalIsReadAsUntagged() {
        String[] parts = RepairRules.parseJournal("/data/files/retag-backup/retag-3.bak\tAAAA\t42\tBBBB\t40");
        assertArrayEquals(new String[]{"/data/files/retag-backup/retag-3.bak", "AAAA", "42", "BBBB", "40", "0"}, parts);
    }

    @Test
    public void malformedJournalIsRejected() {
        assertNull(RepairRules.parseJournal(null));
        assertNull(RepairRules.parseJournal("only-one-field"));
        assertNull(RepairRules.parseJournal("/b\tAAAA\tnot-a-number\tBBBB\t40"));
        assertNull(RepairRules.parseJournal("\tAAAA\t42\tBBBB\t40"));
        assertNull(RepairRules.parseJournal("/b\tAAAA\t42\tBBBB\t40\tmaybe"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void journalRejectsFieldWithTab() {
        RepairRules.journal("/data/a\tb.bak", "AAAA", 1L, "BBBB", 1L, true);
    }

    @Test
    public void timedOutFileIsRetriedOnLaterStartsOnly() {
        assertTrue(RepairRules.retryAfterTimeout(RepairRules.TIMED_OUT, 1));
        assertTrue(RepairRules.retryAfterTimeout(RepairRules.TIMED_OUT, 2));
        assertFalse(RepairRules.retryAfterTimeout(RepairRules.TIMED_OUT, 3));
    }

    @Test
    public void onlyTimedOutOutcomeIsRetried() {
        assertFalse(RepairRules.retryAfterTimeout(RepairRules.UNCHANGED, 1));
        assertFalse(RepairRules.retryAfterTimeout(RepairRules.FAILED, 1));
        assertFalse(RepairRules.retryAfterTimeout(RepairRules.TAGGED, 1));
        assertFalse(RepairRules.retryAfterTimeout("started", 1));
        assertFalse(RepairRules.retryAfterTimeout(null, 0));
    }

    @Test
    public void timedOutWithoutRecordedAttemptIsNotRetried() {
        assertFalse(RepairRules.retryAfterTimeout(RepairRules.TIMED_OUT, 0));
    }

    @Test
    public void attemptedFileWithTimeoutOutcomeIsAttemptedAgainOnNextStart() {
        boolean attempted = !RepairRules.TIMED_OUT.isEmpty() && !RepairRules.retryAfterTimeout(RepairRules.TIMED_OUT, 1);
        assertFalse(attempted);
        assertEquals(RepairRules.Action.RETAG, RepairRules.repairAction(true, true, true, attempted, false));
    }
}
