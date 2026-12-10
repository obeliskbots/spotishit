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

package com.music.spotui.dj;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

final class DjGlyphButton extends View {
    static final int DOWN = 0;
    static final int RING = 1;
    static final int UP = 2;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int kind;
    private final float density;
    private final int fill;
    private boolean pressed;
    private boolean on;
    private long pulseAt;

    DjGlyphButton(Context context, int kind, int fill) {
        super(context);
        this.kind = kind;
        this.fill = fill;
        density = context.getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);
        com.music.spotui.stream.Lang.describe(this, kind == DOWN ? "Thumbs down: less like this and skip" : kind == UP ? "Thumbs up: more like this" : "Switch it up");
    }

    void setOn(boolean value) {
        if (on != value) {
            on = value;
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = (int) ((kind == RING ? 84 : 58) * density);
        setMeasuredDimension(size, size);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                pressed = false;
                pulseAt = SystemClock.uptimeMillis();
                performHapticFeedback(kind == RING ? HapticFeedbackConstants.LONG_PRESS : android.os.Build.VERSION.SDK_INT >= 30 ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY);
                performClick();
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float cx = w / 2f;
        float cy = getHeight() / 2f;
        float pulse = Math.max(0, 1 - (SystemClock.uptimeMillis() - pulseAt) / 450f);
        float scale = pressed ? 0.92f : 1f + 0.06f * pulse;
        canvas.save();
        canvas.scale(scale, scale, cx, cy);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        if (kind == RING) {
            paint.setColor(0xff22080b);
            canvas.drawCircle(cx, cy, w / 2f - density, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(density * 1.2f);
            paint.setColor(0x66ff3b4a);
            canvas.drawCircle(cx, cy, w / 2f - density, paint);
            DjArt.ring(canvas, paint, cx, cy, w * 0.28f, SystemClock.uptimeMillis() / 1000f, 0.5f + 0.5f * pulse, DjArt.RED);
        } else {
            paint.setColor(on ? (kind == UP ? com.music.spotui.stream.ThemeStore.map(0xffc8ecfa) : DjArt.RED) : fill);
            canvas.drawCircle(cx, cy, w / 2f - density, paint);
            drawThumb(canvas, cx, cy, w * 0.2f, kind == UP, on ? 0xff101719 : 0xffeaf6fb);
        }
        canvas.restore();
        if (pulse > 0 || kind == RING && isShown()) {
            postInvalidateDelayed(kind == RING && pulse <= 0 ? 60 : 16);
        }
    }

    private void drawThumb(Canvas canvas, float cx, float cy, float size, boolean up, int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        canvas.save();
        canvas.translate(cx, cy);
        if (!up) {
            canvas.rotate(180);
        }
        float s = size / 12f;
        canvas.drawRoundRect(new RectF(-11 * s, -1 * s, -7 * s, 10 * s), 1.2f * s, 1.2f * s, paint);
        Path hand = new Path();
        hand.moveTo(-5.5f * s, 10 * s);
        hand.lineTo(-5.5f * s, -1 * s);
        hand.lineTo(-1.5f * s, -6 * s);
        hand.quadTo(-0.5f * s, -11 * s, 1.5f * s, -10.5f * s);
        hand.quadTo(3.5f * s, -9.5f * s, 2.5f * s, -5 * s);
        hand.lineTo(1.5f * s, -1.5f * s);
        hand.lineTo(8.5f * s, -1.5f * s);
        hand.quadTo(11 * s, -1.2f * s, 10.6f * s, 1.5f * s);
        hand.lineTo(9.2f * s, 8 * s);
        hand.quadTo(8.6f * s, 10 * s, 6.5f * s, 10 * s);
        hand.close();
        canvas.drawPath(hand, paint);
        canvas.restore();
    }
}
