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

import java.util.Arrays;
import java.util.Locale;

/** An effect: its values, in the order of {@link #REVERB} and the constants after it. */
final class SoundEffect {
    /** Where each value of an effect stands in {@link #values}. */
    static final int REVERB = 0;

    static final int ROOM = 1;
    static final int COMPRESS = 2;
    static final int WIDTH = 3;
    static final int CROSSFEED = 4;
    static final int PAN = 5;
    static final int LOWPASS = 6;
    static final int HIGHPASS = 7;
    static final int VOCAL = 8;
    static final int BASS = 9;
    static final int DRIVE = 10;
    static final int SPEED = 11;
    static final int SEMITONES = 12;

    /** 1 when the pitch follows {@link #SPEED}. */
    static final int LINKED = 13;

    /** Reverb pre-delay in milliseconds, damping and width (0 = automatic); see {@link Reverb}. */
    static final int PREDELAY = 14;

    static final int DAMPING = 15;
    static final int REVERB_WIDTH = 16;
    static final int SIZE = 17;

    static final SoundEffect OFF = new SoundEffect(new float[SIZE]);
    final float[] values;

    SoundEffect(float[] values) {
        this.values = Arrays.copyOf(values, SIZE);
    }

    /** Whether it changes the speed or the pitch. */
    boolean changesSpeed() {
        return values[SPEED] > 0 || values[SEMITONES] != 0;
    }

    /** Whether it changes the sound; the room alone does nothing without reverb. */
    boolean changesSound() {
        for (int i = 0; i < SPEED; i++) {
            if (values[i] != 0 && i != ROOM) return true;
        }
        return false;
    }

    /** The speed and the pitch at which this effect plays a song. */
    float[] speedAndPitch() {
        float speed = values[SPEED] > 0 ? SoundValues.clampSpeed(values[SPEED]) : 1f;
        if (values[LINKED] > 0) return new float[] {speed, speed};
        float pitch = SoundValues.pitchOf(values[SEMITONES]);
        return new float[] {speed, SoundValues.clampPitch(pitch)};
    }

    /** The values of an effect from its saved text, or null when it cannot be read. */
    static float[] parse(String text) {
        if (text == null) return null;
        float[] values = new float[SIZE];
        try {
            String[] parts = text.split(",");
            for (int i = 0; i < Math.min(parts.length, SIZE); i++) {
                values[i] = Float.parseFloat(parts[i]);
            }
        } catch (Exception e) {
            return null;
        }
        // Bass boosted used to add a full-mix compressor and drive, and later used a 9 dB and then
        // a 12 dB boost; saved copies of any of them take the current values.
        return SoundScenes.isEarlierBassBoosted(values)
                ? SoundScenes.VALUES[SoundScenes.indexOf("Bass boosted")].clone()
                : values;
    }

    /** The text under which an effect with these values is saved. */
    static String format(float[] values) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < SIZE; i++) {
            if (i > 0) text.append(',');
            text.append(String.format(Locale.ROOT, "%.3f", i < values.length ? values[i] : 0f));
        }
        return text.toString();
    }
}
