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

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;
import java.util.function.IntConsumer;

/** Framework component for theme picker. */
public final class ThemePicker extends View {
    private final float[] hsv = new float[3];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF area = new RectF();
    private final Path clip = new Path();
    private final IntConsumer changed;
    private final float density;
    private Runnable start;

    public ThemePicker(Context context, int color, IntConsumer changed) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        Color.colorToHSV(color, hsv);
        this.changed = changed;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public static float unit(float position, float start, float length) {
        return length <= 0 ? 0 : Math.max(0, Math.min(1, (position - start) / length));
    }

    public void setOnStart(Runnable start) { this.start = start; }

    public int color() { return Color.HSVToColor(hsv); }
    public float hue() { return hsv[0]; }
    public float saturation() { return hsv[1]; }
    public float brightness() { return hsv[2]; }

    public void setColor(int color) {
        if (color == color()) return;
        Color.colorToHSV(color, hsv);
        invalidate();
    }

    public void setComponent(int component, float value) {
        hsv[component] = value;
        invalidate();
        changed.accept(color());
    }

    protected void onDraw(Canvas canvas) {
        float pad = 12 * density;
        area.set(pad, pad, getWidth() - pad, getHeight() - pad);
        if (area.width() <= 0 || area.height() <= 0) return;
        clip.reset();
        clip.addRoundRect(area, 8 * density, 8 * density, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(area.left, 0, area.right, 0, Color.WHITE,
                Color.HSVToColor(new float[]{hsv[0], 1, 1}), Shader.TileMode.CLAMP));
        canvas.drawRect(area, paint);
        paint.setShader(new LinearGradient(0, area.top, 0, area.bottom, 0x00000000,
                Color.BLACK, Shader.TileMode.CLAMP));
        canvas.drawRect(area, paint);
        canvas.restore();
        paint.setShader(null);
        float x = area.left + hsv[1] * area.width();
        float y = area.top + (1 - hsv[2]) * area.height();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(5 * density);
        paint.setColor(0x80000000);
        canvas.drawCircle(x, y, 7 * density, paint);
        paint.setStrokeWidth(2.5f * density);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(x, y, 7 * density, paint);
    }

    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) return false;
        if (action == MotionEvent.ACTION_DOWN && start != null) start.run();
        getParent().requestDisallowInterceptTouchEvent(true);
        hsv[1] = unit(event.getX(), area.left, area.width());
        hsv[2] = 1 - unit(event.getY(), area.top, area.height());
        invalidate();
        changed.accept(color());
        if (action == MotionEvent.ACTION_UP) {
            getParent().requestDisallowInterceptTouchEvent(false);
            performClick();
        }
        return true;
    }

    public boolean performClick() { super.performClick(); return true; }
}
