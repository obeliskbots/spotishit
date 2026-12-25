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

final class PlaybackVideoState {
    boolean frame;
    boolean ready;
    boolean failed;
    boolean attached = true;
    /**
     * Set when a video that had rendered a frame has been buffering for longer than a loop seam
     * takes. The frozen frame then no longer counts as visible, so the screen starts its recovery
     * and falls back to the cover if the video does not play again. Cleared when it plays again.
     */
    boolean stalled;
    /** How often a failed video may be tried again before it has played well. */
    static final int MAX_RETRIES = 2;
    /** A picture that was there this long played well, and its failures are counted anew. */
    static final long PLAYED_WELL_MS = 300_000L;
    private int retries;
    private long frameAt;
    /** The picture is there since {@code now}, on the clock of the time since the phone started. */
    void firstFrame(long now) { if (!frame) { frameAt = now; } frame = true; ready = true; }
    /** Whether the failed video may be prepared once more, which is counted. */
    boolean retry() {
        if (!failed || retries >= MAX_RETRIES) { return false; }
        retries++;
        failed = false;
        frame = false;
        ready = false;
        return true;
    }
    /** Marks a rendered video that is still buffering as stalled; see {@link #stalled}. */
    void stall() { if (frame) { stalled = true; } }
    void state(int state) {
        if (state == 3) {
            ready = true;
            stalled = false;
        } else if (state == 2) {
            // Keep an already-rendered video visible through brief buffering or loop seams so
            // the TextureView holds its current frame instead of flashing the cover behind it.
            if (!frame) {
                ready = false;
            }
        } else {
            ready = false;
            if (state == 1) {
                frame = false;
            }
        }
    }
    void error(long now) {
        if (frame && now - frameAt >= PLAYED_WELL_MS) { retries = 0; }
        failed = true;
        frame = false;
        ready = false;
    }
    void detach() { attached = false; frame = false; ready = false; }
    /** The video output was removed; readiness of the player itself is unchanged. */
    void outputLost() { frame = false; }
    boolean visible(boolean offline) { return attached && frame && ready && !failed && !stalled; }
}
