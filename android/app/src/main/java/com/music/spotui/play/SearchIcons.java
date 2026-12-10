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

package com.music.spotui.play;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class SearchIcons extends Drawable {
    static final int BACK = 0;
    static final int CLOSE = 1;
    static final int SEARCH = 2;
    static final int MORE = 3;
    static final int ADD = 4;
    static final int CHECK = 5;
    static final int FILL = 6;
    static final int CLEAR = 7;
    static final int QUEUE = 8;
    static final int ALBUM = 9;
    static final int ARTIST = 10;
    static final int SHARE = 11;
    static final int RADIO = 12;

    private final int kind;
    private final int color;
    private final int second;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();

    SearchIcons(int kind, int color) {
        this(kind, color, 0, 0xFF000000);
    }

    SearchIcons(int kind, int color, int size, int second) {
        this.kind = kind;
        this.color = color;
        this.second = second;
        this.size = size;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    public int getIntrinsicWidth() {
        return size > 0 ? size : -1;
    }

    public int getIntrinsicHeight() {
        return size > 0 ? size : -1;
    }

    private void stroke(float width) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(color);
    }

    private void fill(int c) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(c);
    }

    public void draw(Canvas canvas) {
        float w = getBounds().width();
        float h = getBounds().height();
        float s = Math.min(w, h);
        float cx = getBounds().left + w / 2f;
        float cy = getBounds().top + h / 2f;
        float line = Math.max(1.5f, s / 15f);
        switch (kind) {
            case BACK: {
                stroke(Math.max(1.5f, s / 12f));
                float r = s * 0.33f;
                canvas.drawLine(cx + r, cy, cx - r, cy, paint);
                path.reset();
                path.moveTo(cx - r * 0.05f, cy - r * 0.95f);
                path.lineTo(cx - r, cy);
                path.lineTo(cx - r * 0.05f, cy + r * 0.95f);
                canvas.drawPath(path, paint);
                break;
            }
            case CLOSE: {
                stroke(line);
                float r = s * 0.27f;
                canvas.drawLine(cx - r, cy - r, cx + r, cy + r, paint);
                canvas.drawLine(cx - r, cy + r, cx + r, cy - r, paint);
                break;
            }
            case SEARCH: {
                stroke(line);
                float r = s * 0.24f;
                float ox = cx - s * 0.06f;
                float oy = cy - s * 0.06f;
                canvas.drawCircle(ox, oy, r, paint);
                float k = r * 0.7071f;
                canvas.drawLine(ox + k, oy + k, cx + s * 0.33f, cy + s * 0.33f, paint);
                break;
            }
            case MORE: {
                fill(color);
                float r = s * 0.065f;
                canvas.drawCircle(cx, cy - s * 0.27f, r, paint);
                canvas.drawCircle(cx, cy, r, paint);
                canvas.drawCircle(cx, cy + s * 0.27f, r, paint);
                break;
            }
            case ADD: {
                stroke(line);
                float r = s * 0.31f;
                canvas.drawCircle(cx, cy, r, paint);
                float a = r * 0.48f;
                canvas.drawLine(cx - a, cy, cx + a, cy, paint);
                canvas.drawLine(cx, cy - a, cx, cy + a, paint);
                break;
            }
            case CHECK: {
                fill(color);
                float r = s * 0.33f;
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.5f, s / 13f));
                paint.setColor(second);
                path.reset();
                path.moveTo(cx - r * 0.42f, cy + r * 0.02f);
                path.lineTo(cx - r * 0.1f, cy + r * 0.34f);
                path.lineTo(cx + r * 0.46f, cy - r * 0.3f);
                canvas.drawPath(path, paint);
                break;
            }
            case FILL: {
                stroke(line);
                float r = s * 0.25f;
                canvas.drawLine(cx + r, cy + r, cx - r, cy - r, paint);
                path.reset();
                path.moveTo(cx + r * 0.35f, cy - r);
                path.lineTo(cx - r, cy - r);
                path.lineTo(cx - r, cy + r * 0.35f);
                canvas.drawPath(path, paint);
                break;
            }
            case CLEAR: {
                fill(color);
                float r = s * 0.34f;
                canvas.drawCircle(cx, cy, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.5f, s / 12f));
                paint.setColor(second);
                float a = r * 0.4f;
                canvas.drawLine(cx - a, cy - a, cx + a, cy + a, paint);
                canvas.drawLine(cx - a, cy + a, cx + a, cy - a, paint);
                break;
            }
            case QUEUE: {
                stroke(line);
                float l = cx - s * 0.32f;
                canvas.drawLine(l, cy - s * 0.22f, cx + s * 0.32f, cy - s * 0.22f, paint);
                canvas.drawLine(l, cy - s * 0.04f, cx + s * 0.32f, cy - s * 0.04f, paint);
                canvas.drawLine(l, cy + s * 0.14f, cx - s * 0.02f, cy + s * 0.14f, paint);
                float px = cx + s * 0.2f;
                float py = cy + s * 0.2f;
                float a = s * 0.12f;
                canvas.drawLine(px - a, py, px + a, py, paint);
                canvas.drawLine(px, py - a, px, py + a, paint);
                break;
            }
            case ALBUM: {
                stroke(line);
                canvas.drawCircle(cx, cy, s * 0.34f, paint);
                canvas.drawCircle(cx, cy, s * 0.08f, paint);
                break;
            }
            case ARTIST: {
                stroke(line);
                canvas.drawCircle(cx, cy - s * 0.12f, s * 0.15f, paint);
                oval.set(cx - s * 0.3f, cy + s * 0.08f, cx + s * 0.3f, cy + s * 0.62f);
                canvas.drawArc(oval, 180f, 180f, false, paint);
                break;
            }
            case SHARE: {
                stroke(line);
                float x1 = cx + s * 0.22f;
                float y1 = cy - s * 0.24f;
                float x2 = cx - s * 0.22f;
                float y2 = cy;
                float x3 = cx + s * 0.22f;
                float y3 = cy + s * 0.24f;
                canvas.drawLine(x2, y2, x1, y1, paint);
                canvas.drawLine(x2, y2, x3, y3, paint);
                fill(color);
                float r = s * 0.085f;
                canvas.drawCircle(x1, y1, r, paint);
                canvas.drawCircle(x2, y2, r, paint);
                canvas.drawCircle(x3, y3, r, paint);
                break;
            }
            case RADIO: {
                stroke(line);
                canvas.drawCircle(cx, cy, s * 0.07f, paint);
                oval.set(cx - s * 0.2f, cy - s * 0.2f, cx + s * 0.2f, cy + s * 0.2f);
                canvas.drawArc(oval, 135f, 90f, false, paint);
                canvas.drawArc(oval, -45f, 90f, false, paint);
                oval.set(cx - s * 0.34f, cy - s * 0.34f, cx + s * 0.34f, cy + s * 0.34f);
                canvas.drawArc(oval, 135f, 90f, false, paint);
                canvas.drawArc(oval, -45f, 90f, false, paint);
                break;
            }
            default:
                break;
        }
    }

    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
    }

    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
