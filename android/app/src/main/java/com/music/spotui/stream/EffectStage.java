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

/**
 * The sound effects of one player. {@link #run} changes one frame of samples; the compressor works
 * later, on the finished level.
 */
final class EffectStage {
    /** Below this frequency the vocal effect and the crossfeed leave the sound in the middle. */
    private static final double LOW_HZ = 180;

    final BassBoost bass = new BassBoost();
    final Compressor compressor = new Compressor();
    private final FilterBank filters = new FilterBank(3);
    private final Reverb reverb = new Reverb();

    /** True while at least one effect is on. */
    private boolean on;

    private float drive;

    /** Brings the driven sound back to full scale. */
    private float driveLevel;

    private float vocal;
    private float width;
    private float crossfeed;

    /** How quickly the two low-pass filters below follow the sound. */
    private float lowSpeed;

    private float vocalLow;
    private float crossfeedLow;

    /** Where the circling sound stands, and how far it goes with each frame. */
    private double circlePhase;

    private double circleStep;

    boolean on() {
        return on;
    }

    /** Takes over the values of [effect]. */
    void configure(SoundEffect effect, int rate) {
        float[] v = effect.values;
        configureFilters(v, rate);
        bass.configure(Math.max(0f, v[SoundEffect.BASS]), rate);
        float mix = share(v[SoundEffect.REVERB]);
        reverb.configure(
                rate,
                mix,
                v[SoundEffect.ROOM],
                v[SoundEffect.PREDELAY],
                v[SoundEffect.DAMPING],
                v[SoundEffect.REVERB_WIDTH]);
        width = Math.max(-1f, Math.min(1f, v[SoundEffect.WIDTH]));
        crossfeed = share(v[SoundEffect.CROSSFEED]) * 0.45f;
        vocal = share(v[SoundEffect.VOCAL]);
        drive = share(v[SoundEffect.DRIVE]);
        driveLevel = drive > 0 ? (float) (1 / Math.tanh(1 + 4 * drive)) : 1f;
        lowSpeed = rate > 0 ? (float) (1 - Math.exp(-2 * Math.PI * LOW_HZ / rate)) : 0f;
        float turns = Math.max(0f, Math.min(2f, v[SoundEffect.PAN]));
        circleStep = rate > 0 ? 2 * Math.PI * turns / rate : 0;
        compressor.configure(share(v[SoundEffect.COMPRESS]), rate);
        on = filters.count() > 0
                || bass.active()
                || mix > 0
                || width != 0
                || crossfeed > 0
                || vocal > 0
                || drive > 0
                || circleStep > 0
                || compressor.active();
    }

    private static float share(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private void configureFilters(float[] v, int rate) {
        filters.empty();
        if (rate <= 0) return;
        float highest = rate * 0.45f;
        float highPass = v[SoundEffect.HIGHPASS];
        float lowPass = v[SoundEffect.LOWPASS];
        if (highPass >= 20 && highPass < highest)
            SoundProcessor.pass(highPass, true, rate, filters.add());
        if (lowPass >= 200 && lowPass < highest)
            SoundProcessor.pass(lowPass, false, rate, filters.add());
        // A cut stays a plain shelf; a boost uses the bass band processing in BassBoost.
        if (v[SoundEffect.BASS] <= -0.05f)
            SoundProcessor.shelf(90, v[SoundEffect.BASS], rate, filters.add());
    }

    /** Forgets the sound that has passed so far. */
    void clear() {
        filters.clear();
        reverb.clear();
        crossfeedLow = 0;
        vocalLow = 0;
        compressor.clear();
        bass.reset();
    }

    /** Changes the first two channels of [frame]; the others are left as they are. */
    void run(float[] frame, int channels) {
        boolean stereo = channels > 1;
        int count = stereo ? 2 : 1;
        if (bass.active()) bass.process(frame, count);
        for (int c = 0; c < count; c++) {
            double x = filters.run(frame[c], c);
            if (drive > 0) x = Math.tanh(x * (1 + 4 * drive)) * driveLevel;
            frame[c] = (float) x;
        }
        if (stereo) {
            if (vocal > 0) lowerVocal(frame);
            if (width != 0) widen(frame);
            if (crossfeed > 0) feedAcross(frame);
        }
        if (reverb.on()) addReverb(frame, stereo);
        if (stereo && circleStep > 0) circle(frame);
    }

    /** Takes out what both sides share, where voices are, except for the low sounds. */
    private void lowerVocal(float[] frame) {
        float left = frame[0];
        float right = frame[1];
        float middle = (left + right) * 0.5f;
        float side = (left - right) * 0.5f;
        vocalLow += (middle - vocalLow) * lowSpeed;
        frame[0] = left * (1 - vocal) + (side + vocalLow) * vocal;
        frame[1] = right * (1 - vocal) + (vocalLow - side) * vocal;
    }

    /** Raises the difference between the sides, or lowers it when the width is below 0. */
    private void widen(float[] frame) {
        float left = frame[0];
        float right = frame[1];
        float middle = (left + right) * 0.5f;
        float side = (left - right) * 0.5f * (width > 0 ? 1 + width * 1.6f : 1 + width);
        if (width > 0) middle *= 1 - width * 0.12f;
        frame[0] = middle + side;
        frame[1] = middle - side;
    }

    /** Lets each side be heard a little on the other one, low sounds more. */
    private void feedAcross(float[] frame) {
        float left = frame[0];
        float right = frame[1];
        float middle = (left + right) * 0.5f;
        crossfeedLow += (middle - crossfeedLow) * lowSpeed * 4f;
        float keep = 1 - crossfeed * 0.5f;
        float low = crossfeedLow * crossfeed * 0.3f;
        frame[0] = left * keep + (right - left) * crossfeed * 0.5f + low;
        frame[1] = right * keep + (left - right) * crossfeed * 0.5f + low;
    }

    private void addReverb(float[] frame, boolean stereo) {
        reverb.run(frame[0], stereo ? frame[1] : frame[0]);
        float keep = reverb.dry();
        frame[0] = frame[0] * keep + reverb.outL;
        if (stereo) frame[1] = frame[1] * keep + reverb.outR;
    }

    /** Moves the sound around the listener ("8D audio"). */
    private void circle(float[] frame) {
        circlePhase += circleStep;
        if (circlePhase > 2 * Math.PI) circlePhase -= 2 * Math.PI;
        double position = (0.5 + 0.46 * Math.sin(circlePhase)) * Math.PI / 2;
        float left = frame[0];
        float right = frame[1];
        float shared = (left + right) * 0.5f * 0.55f;
        frame[0] = (left * 0.45f + shared) * (float) (Math.cos(position) * 1.3);
        frame[1] = (right * 0.45f + shared) * (float) (Math.sin(position) * 1.3);
    }
}
