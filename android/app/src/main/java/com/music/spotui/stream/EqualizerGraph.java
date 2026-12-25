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

import static com.music.spotui.stream.SettingsRows.background;
import static com.music.spotui.stream.SettingsRows.brand;
import static com.music.spotui.stream.SettingsRows.dp;
import static com.music.spotui.stream.SettingsRows.muted;
import static com.music.spotui.stream.SettingsRows.outline;
import static com.music.spotui.stream.SettingsRows.raised;
import static com.music.spotui.stream.SettingsRows.text;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import com.music.spotui.ui.components.Haptics;
import java.util.Locale;

/**
 * Draws the curve of an equalizer with a dot for every band, which can be dragged up and down.
 */
final class EqualizerGraph extends View {
    interface Listener {
        /** A band was dragged to {@code value} decibels. */
        void moved(int band, float value);

        /** The finger let go. */
        void done();

        /** Android took the touch over, for example for the swipe that goes Home. */
        void taken();
    }

    /**
     * The sound is drawn for this sampling rate, in {@link #STEPS} pieces from 20 Hz to 20 kHz.
     */
    private static final int RATE = 48000;

    private static final int STEPS = 120;
    private static final double BAND_Q = 1.41;

    Listener listener;
    private final float[] bands = new float[EqualizerPresets.BANDS.length];
    private float bass;
    private float preamp;
    private boolean on;

    /** The band under the finger, or -1. */
    private int dragging = -1;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scaleText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();
    private final Path area = new Path();

    /** The filter of each band, see {@link SoundProcessor#peaking}. */
    private final double[][] filters = new double[EqualizerPresets.BANDS.length][5];

    EqualizerGraph(Context context) {
        super(context);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(px(2.5f));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(Math.max(1, px(1)));
        grid.setColor(outline());
        fill.setStyle(Paint.Style.FILL);
        scaleText.setTextSize(px(10));
        scaleText.setColor(muted());
        scaleText.setTypeface(PlaybackSettingsUi.font(context, 0));
        bubbleText.setTextSize(px(12));
        bubbleText.setTypeface(PlaybackSettingsUi.font(context, 1));
        Lang.describe(this, "Equalizer curve. Use Adjust each band below for sliders.");
        setFocusable(false);
    }

    void set(EqualizerProfile profile) {
        System.arraycopy(profile.bands, 0, bands, 0, bands.length);
        bass = profile.bass;
        preamp = profile.preamp;
        on = profile.on;
        invalidate();
    }

    private int px(float dp) {
        return dp(getContext(), dp);
    }

    private float left() {
        return px(30);
    }

    private float right() {
        return getWidth() - px(10);
    }

    private float top() {
        return px(22);
    }

    private float bottom() {
        return getHeight() - px(24);
    }

    private float x(double hz) {
        return (float) (left() + (right() - left()) * Math.log(hz / 20.0) / Math.log(1000.0));
    }

    private float y(double db) {
        double shown = Math.max(-15, Math.min(15, db));
        return (float) (top() + (bottom() - top()) * (15 - shown) / 30.0);
    }

    private float dbAt(float y) {
        return (float) (15 - (y - top()) / (bottom() - top()) * 30.0);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int accent = on ? brand() : muted();
        drawGrid(canvas);
        traceCurve();
        fill.setColor((accent & 0xffffff) | 0x30000000);
        canvas.drawPath(area, fill);
        line.setColor(accent);
        canvas.drawPath(curve, line);
        for (int band = 0; band < bands.length; band++) drawBand(canvas, band, accent);
        if (dragging >= 0) drawBubble(canvas);
    }

    private void drawGrid(Canvas canvas) {
        for (int db = -12; db <= 12; db += 6) {
            float y = y(db);
            grid.setAlpha(db == 0 ? 255 : 110);
            canvas.drawLine(left(), y, right(), y, grid);
            String text = db > 0 ? "+" + db : String.valueOf(db);
            canvas.drawText(text, px(2), y + px(3.5f), scaleText);
        }
    }

    private void traceCurve() {
        for (int band = 0; band < bands.length; band++) {
            SoundProcessor.peaking(
                    EqualizerPresets.BANDS[band], bands[band], BAND_Q, RATE, filters[band]);
        }
        boolean speaker = SoundFx.route().kind == SoundRoute.SPEAKER;
        curve.reset();
        area.reset();
        for (int step = 0; step <= STEPS; step++) {
            double hz = 20 * Math.pow(1000, step / (double) STEPS);
            float x = x(hz);
            float y = y(on ? levelAt(hz, speaker) : 0);
            if (step == 0) {
                curve.moveTo(x, y);
                area.moveTo(x, y(0));
            } else {
                curve.lineTo(x, y);
            }
            area.lineTo(x, y);
        }
        area.lineTo(right(), y(0));
        area.close();
    }

    private double levelAt(double hz, boolean speaker) {
        double level = preamp;
        for (double[] filter : filters) level += SoundProcessor.response(filter, hz, RATE);
        return level + BassBoost.responseDb(bass, hz, RATE, speaker);
    }

    private void drawBand(Canvas canvas, int band, int accent) {
        float x = x(EqualizerPresets.BANDS[band]);
        float y = y(bands[band]);
        float radius = band == dragging ? px(7) * 1.5f : px(7);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(background());
        canvas.drawCircle(x, y, radius + px(2), dot);
        dot.setColor(on ? brand() : raised());
        canvas.drawCircle(x, y, radius, dot);
        dot.setStyle(Paint.Style.STROKE);
        dot.setStrokeWidth(px(1.5f));
        dot.setColor(accent);
        canvas.drawCircle(x, y, radius, dot);
        String name = EqualizerPresets.BAND_NAMES[band];
        canvas.drawText(
                name, x - scaleText.measureText(name) / 2, getHeight() - px(6), scaleText);
    }

    /** The level and frequency of the band under the finger, above it. */
    private void drawBubble(Canvas canvas) {
        int hz = EqualizerPresets.BANDS[dragging];
        String text = db(bands[dragging]) + " · " + frequencyText(hz);
        float width = bubbleText.measureText(text) + px(20);
        float height = px(26);
        float x = Math.max(left(), Math.min(right() - width, x(hz) - width / 2));
        float y = Math.max(0, y(bands[dragging]) - height - px(16));
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(raised());
        canvas.drawRoundRect(x, y, x + width, y + height, height / 2, height / 2, dot);
        bubbleText.setColor(text());
        canvas.drawText(text, x + px(10), y + height / 2 + px(4), bubbleText);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) return grab(event.getX());
        if (dragging < 0) return false;
        if (action == MotionEvent.ACTION_MOVE) {
            drag(event.getY());
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            release(action == MotionEvent.ACTION_CANCEL);
        }
        return true;
    }

    /** Takes hold of the nearest band, when there is one within reach. */
    private boolean grab(float x) {
        float nearest = Float.MAX_VALUE;
        int found = -1;
        for (int band = 0; band < bands.length; band++) {
            float distance = Math.abs(x(EqualizerPresets.BANDS[band]) - x);
            if (distance < nearest) {
                nearest = distance;
                found = band;
            }
        }
        if (found < 0 || nearest > px(28)) return false;
        dragging = found;
        getParent().requestDisallowInterceptTouchEvent(true);
        Haptics.play(this, HapticFeedbackConstants.CLOCK_TICK);
        invalidate();
        return true;
    }

    /** Moves the band in half decibels; it rests at 0 a little longer. */
    private void drag(float y) {
        float value = Math.max(-12f, Math.min(12f, Math.round(dbAt(y) * 2) / 2f));
        if (Math.abs(value) <= 0.5f) value = 0f;
        if (value == bands[dragging]) return;
        if (value == 0f || Math.abs(value) == 12f) {
            Haptics.play(this, HapticFeedbackConstants.CLOCK_TICK);
        }
        bands[dragging] = value;
        if (listener != null) listener.moved(dragging, value);
        invalidate();
    }

    private void release(boolean taken) {
        dragging = -1;
        invalidate();
        getParent().requestDisallowInterceptTouchEvent(false);
        if (listener == null) return;
        if (taken) listener.taken();
        else listener.done();
    }

    static String db(float value) {
        return value == 0 ? "0 dB" : String.format(Locale.ROOT, "%+.1f dB", value);
    }

    static String frequencyText(int hz) {
        return hz >= 1000 ? hz / 1000 + " kHz" : hz + " Hz";
    }
}
