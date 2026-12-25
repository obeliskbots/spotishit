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

/**
 * Astra review M15: a video that rendered a frame stays visible through a short buffering seam,
 * stops counting as visible once it has buffered for too long (so the screen's recovery and cover
 * fallback start), and counts as visible again when it plays.
 */
public class PlaybackVideoStallTest {
    private static PlaybackVideoState playing() {
        PlaybackVideoState state = new PlaybackVideoState();
        state.state(3);
        state.firstFrame(0L);
        return state;
    }

    @Test
    public void aShortSeamKeepsTheVideoVisible() {
        PlaybackVideoState state = playing();
        state.state(2);
        assertTrue(state.visible(false));
        state.state(3);
        assertTrue(state.visible(false));
    }

    @Test
    public void prolongedBufferingIsNoLongerVisible() {
        PlaybackVideoState state = playing();
        state.state(2);
        state.stall();
        assertFalse(state.visible(false));
    }

    @Test
    public void playingAgainAfterAStallIsVisibleAgain() {
        PlaybackVideoState state = playing();
        state.state(2);
        state.stall();
        state.state(3);
        assertTrue(state.visible(false));
    }

    @Test
    public void aVideoWithoutAFrameIsNotMarkedStalled() {
        PlaybackVideoState state = new PlaybackVideoState();
        state.state(2);
        state.stall();
        assertFalse(state.stalled);
    }

    /** Shows the picture at {@code from}, lets it fail at {@code to}, and tells whether it is tried again. */
    private static boolean triedAfter(PlaybackVideoState state, long from, long to) {
        state.firstFrame(from);
        state.error(to);
        return state.retry();
    }

    @Test
    public void aVideoThatPlayedWellIsTriedAgainAsOften() {
        PlaybackVideoState state = new PlaybackVideoState();
        long well = PlaybackVideoState.PLAYED_WELL_MS;
        assertTrue(triedAfter(state, 0L, 10L));
        assertTrue(triedAfter(state, 20L, 30L));
        assertTrue(triedAfter(state, 40L, 40L + well));
        assertTrue(triedAfter(state, 0L, 10L));
        assertFalse(triedAfter(state, 20L, 30L));
    }

    @Test
    public void aVideoThatFailsAgainAndAgainGivesWayToTheCover() {
        PlaybackVideoState state = new PlaybackVideoState();
        assertTrue(triedAfter(state, 0L, 10L));
        assertTrue(triedAfter(state, 20L, 30L));
        assertFalse(triedAfter(state, 40L, 50L));
        assertFalse("it is not failed any less", state.retry());
    }

    @Test
    public void theStallWaitIsLongerThanALoopSeam() {
        assertTrue(PlaybackVideo.STALL_MS >= 2000L);
    }
}
