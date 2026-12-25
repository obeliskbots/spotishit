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

/** The ranges, steps and tolerances of the values in the sound settings. */
final class SoundValues {
    /** Speeds, pitches and gains closer together than this are the same. */
    static final float SAME = 0.001f;

    /** A level in dB below this has no effect. */
    static final float AUDIBLE_DB = 0.05f;

    private SoundValues() {}

    /**
     * Whether two value lists match; a missing value at the end of the shorter list counts as 0.
     */
    static boolean same(float[] a, float[] b) {
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            float x = i < a.length ? a[i] : 0f;
            float y = i < b.length ? b[i] : 0f;
            if (Math.abs(x - y) > 0.01f) return false;
        }
        return true;
    }

    /** [v] in the range of a band, on a step of 0.5 dB. */
    static float clampBand(float v) {
        return Math.max(-12f, Math.min(12f, Math.round(v * 2) / 2f));
    }

    static float clampSpeed(float v) {
        return Math.max(0.5f, Math.min(2f, Math.round(v * 100) / 100f));
    }

    static float clampPitch(float v) {
        return Math.max(0.5f, Math.min(2f, v));
    }

    static float semitones(float pitch) {
        return (float) (12 * Math.log(pitch) / Math.log(2));
    }

    static float pitchOf(float semitones) {
        return (float) Math.pow(2, semitones / 12.0);
    }
}
