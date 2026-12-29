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

package com.music.spotui.lyrics;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import com.music.spotui.stream.Lang;
import java.util.function.DoubleConsumer;
import java.util.function.LongConsumer;

/**
 * The bar that shows how far the song has played and moves it (#wave of the web page). A drag calls
 * {@code seekTo} with the part of the song, from 0 to 1, when it begins and when it ends; the arrow
 * keys call {@code seekBy} with milliseconds.
 */
final class LyricsScrubber extends View {
    private final LyricsMeasures measures;
    private final Runnable touched;
    private final DoubleConsumer seekTo;
    private final LongConsumer seekBy;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float progress;

    /** Whether a finger is on the bar; the thumb then follows the finger and not the song. */
    private boolean held;

    /** Where the layout runs from right to left, the song begins at the right, as the times above it do. */
    private boolean mirrored() { return getLayoutDirection() == LAYOUT_DIRECTION_RTL; }

    LyricsScrubber(Context context, LyricsMeasures measures, Runnable touched, DoubleConsumer seekTo, LongConsumer seekBy) {
        super(context);
        this.measures = measures;
        this.touched = touched;
        this.seekTo = seekTo;
        this.seekBy = seekBy;
        trackPaint.setColor(0x38FFFFFF);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        activePaint.setColor(0xEDFFFFFF);
        activePaint.setStrokeCap(Paint.Cap.ROUND);
        thumbPaint.setColor(0xFFFFFFFF);
        setContentDescription(Lang.t("Playback progress. Drag to seek"));
        setFocusable(true);
    }

    void updateProgress(float value) {
        if (!held) showProgress(value);
    }

    private void showProgress(float value) {
        float clamped = Math.max(0f, Math.min(1f, value));
        if (Math.abs(clamped - progress) >= 0.001f) {
            progress = clamped;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        float stroke = measures.dpF(3);
        float thumbR = measures.dpF(4);
        trackPaint.setStrokeWidth(stroke);
        activePaint.setStrokeWidth(stroke);
        float left = thumbR;
        float right = Math.max(left, w - thumbR);
        float cy = h * 0.5f;
        float point = left + progress * (right - left);
        if (mirrored()) canvas.scale(-1f, 1f, w * 0.5f, cy);
        canvas.drawLine(left, cy, right, cy, trackPaint);
        canvas.drawLine(left, cy, point, cy, activePaint);
        canvas.drawCircle(point, cy, thumbR, thumbPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            touched.run();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            float ratio = getWidth() > 0 ? Math.max(0f, Math.min(1f, event.getX() / getWidth())) : 0f;
            if (mirrored()) ratio = 1f - ratio;
            held = action != MotionEvent.ACTION_UP;
            showProgress(ratio);
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
                seekTo.accept(ratio);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) held = false;
        return super.onTouchEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == (mirrored() ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT)) {
            seekBy.accept(5000L);
            return true;
        }
        if (keyCode == (mirrored() ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT)) {
            seekBy.accept(-5000L);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
