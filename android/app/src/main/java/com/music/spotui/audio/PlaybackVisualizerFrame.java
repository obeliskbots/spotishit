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

package com.music.spotui.audio;

/** A timestamped snapshot of beat intensity and five frequency bands. */
public final class PlaybackVisualizerFrame {
    private final float bass;
    private final float lowMid;
    private final float mid;
    private final float highMid;
    private final float treble;
    private final float beat;
    private final long capturedAtNanos;

    public PlaybackVisualizerFrame() {
        this(0, 0, 0, 0, 0, 0, 0);
    }

    public PlaybackVisualizerFrame(float bass, float lowMid, float mid, float highMid,
                                   float treble, float beat, long capturedAtNanos) {
        this.bass = bass;
        this.lowMid = lowMid;
        this.mid = mid;
        this.highMid = highMid;
        this.treble = treble;
        this.beat = beat;
        this.capturedAtNanos = capturedAtNanos;
    }

    public final float getBass() { return bass; }
    public final float getLowMid() { return lowMid; }
    public final float getMid() { return mid; }
    public final float getHighMid() { return highMid; }
    public final float getTreble() { return treble; }
    public final float getBeat() { return beat; }
    public final long getCapturedAtNanos() { return capturedAtNanos; }

    public final float component1() { return bass; }
    public final float component2() { return lowMid; }
    public final float component3() { return mid; }
    public final float component4() { return highMid; }
    public final float component5() { return treble; }
    public final float component6() { return beat; }
    public final long component7() { return capturedAtNanos; }

    public final PlaybackVisualizerFrame copy(float bass, float lowMid, float mid, float highMid,
                                        float treble, float beat, long capturedAtNanos) {
        return new PlaybackVisualizerFrame(bass, lowMid, mid, highMid, treble, beat, capturedAtNanos);
    }

    public final float level(int band) {
        return switch (band) {
            case 0 -> bass;
            case 1 -> lowMid;
            case 2 -> mid;
            case 3 -> highMid;
            default -> treble;
        };
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof PlaybackVisualizerFrame frame)) return false;
        return Float.compare(bass, frame.bass) == 0 && Float.compare(lowMid, frame.lowMid) == 0
                && Float.compare(mid, frame.mid) == 0 && Float.compare(highMid, frame.highMid) == 0
                && Float.compare(treble, frame.treble) == 0 && Float.compare(beat, frame.beat) == 0
                && capturedAtNanos == frame.capturedAtNanos;
    }

    @Override
    public int hashCode() {
        int result = Float.hashCode(bass);
        result = 31 * result + Float.hashCode(lowMid);
        result = 31 * result + Float.hashCode(mid);
        result = 31 * result + Float.hashCode(highMid);
        result = 31 * result + Float.hashCode(treble);
        result = 31 * result + Float.hashCode(beat);
        return 31 * result + Long.hashCode(capturedAtNanos);
    }

    @Override
    public String toString() {
        return "PlaybackVisualizerFrame(bass=" + bass + ", lowMid=" + lowMid + ", mid=" + mid
                + ", highMid=" + highMid + ", treble=" + treble + ", beat=" + beat
                + ", capturedAtNanos=" + capturedAtNanos + ")";
    }
}
