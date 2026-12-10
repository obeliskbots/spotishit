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

package com.music.spotui.desk;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

public final class DeskIcons extends Drawable {
    static final int HOME = 0;
    static final int HOME_FILL = 1;
    static final int SEARCH = 2;
    static final int BACK = 3;
    static final int FORWARD = 4;
    static final int LIBRARY = 5;
    static final int PLUS = 6;
    static final int SHUFFLE = 7;
    static final int PREV = 8;
    static final int NEXT = 9;
    static final int PLAY = 10;
    static final int PAUSE = 11;
    static final int REPEAT = 12;
    static final int ADD_CIRCLE = 13;
    static final int CHECK_CIRCLE = 14;
    static final int LYRICS = 15;
    static final int QUEUE = 16;
    static final int NOWPLAY = 17;
    static final int FULLSCREEN = 18;
    static final int DOWNLOAD = 19;
    static final int HISTORY = 20;
    static final int SETTINGS = 21;
    static final int CLOSE = 22;
    static final int MORE = 23;
    static final int BROWSE = 24;
    static final int NOTE = 25;
    static final int HEART_FILL = 26;
    static final int COLLAPSE = 27;
    static final int EXPAND = 28;
    static final int ARTIST = 29;
    static final int DEVICES = 30;
    static final int EXIT_FULL = 31;
    static final int VOLUME = 32;
    static final int VOLUME_LOW = 33;
    static final int VOLUME_MUTE = 34;
    static final int LIBRARY_CLOSE = 35;
    static final int LIBRARY_OPEN = 36;
    static final int REPEAT_ONCE = 37;

    private final int kind;
    private final int color;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();

    public DeskIcons(int kind, int color, int size) {
        this.kind = kind;
        this.color = color;
        this.size = size;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    boolean same(int k, int c) {
        return k == kind && c == color;
    }

    public int getIntrinsicWidth() {
        return size;
    }

    public int getIntrinsicHeight() {
        return size;
    }

    private void stroke(float w) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(w);
        paint.setColor(color);
    }

    private void fill() {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
    }

    private void lines(Canvas c, float... p) {
        path.reset();
        path.moveTo(p[0], p[1]);
        for (int i = 2; i + 1 < p.length; i += 2) {
            path.lineTo(p[i], p[i + 1]);
        }
        c.drawPath(path, paint);
    }

    private void poly(Canvas c, float... p) {
        path.reset();
        path.moveTo(p[0], p[1]);
        for (int i = 2; i + 1 < p.length; i += 2) {
            path.lineTo(p[i], p[i + 1]);
        }
        path.close();
        c.drawPath(path, paint);
    }

    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height()) / 24f;
        if (s <= 0) {
            return;
        }
        int save = c.save();
        c.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
        c.scale(s, s);
        float w = 2f;
        switch (kind) {
            case HOME:
                stroke(w);
                poly(c, 4f, 10.5f, 12f, 4f, 20f, 10.5f, 20f, 20f, 14.5f, 20f, 14.5f, 14.5f, 9.5f, 14.5f, 9.5f, 20f, 4f, 20f);
                break;
            case HOME_FILL:
                fill();
                poly(c, 3.5f, 10.5f, 12f, 3.5f, 20.5f, 10.5f, 20.5f, 20.5f, 14.5f, 20.5f, 14.5f, 14.5f, 9.5f, 14.5f, 9.5f, 20.5f, 3.5f, 20.5f);
                break;
            case SEARCH:
                stroke(w);
                c.drawCircle(10.5f, 10.5f, 6.5f, paint);
                c.drawLine(15.3f, 15.3f, 20f, 20f, paint);
                break;
            case BACK:
                stroke(w);
                lines(c, 15f, 5f, 8f, 12f, 15f, 19f);
                break;
            case FORWARD:
                stroke(w);
                lines(c, 9f, 5f, 16f, 12f, 9f, 19f);
                break;
            case LIBRARY:
                stroke(w);
                c.drawLine(5f, 4f, 5f, 20f, paint);
                c.drawLine(10f, 4f, 10f, 20f, paint);
                c.drawLine(14.5f, 4.8f, 19.5f, 19.5f, paint);
                break;
            case PLUS:
                stroke(w);
                c.drawLine(12f, 5f, 12f, 19f, paint);
                c.drawLine(5f, 12f, 19f, 12f, paint);
                break;
            case SHUFFLE:
                stroke(1.8f);
                path.reset();
                path.moveTo(3f, 7f);
                path.lineTo(6.5f, 7f);
                path.cubicTo(12f, 7f, 12f, 17f, 17.5f, 17f);
                path.lineTo(20.5f, 17f);
                path.moveTo(3f, 17f);
                path.lineTo(6.5f, 17f);
                path.cubicTo(12f, 17f, 12f, 7f, 17.5f, 7f);
                path.lineTo(20.5f, 7f);
                c.drawPath(path, paint);
                lines(c, 17.5f, 4f, 20.5f, 7f, 17.5f, 10f);
                lines(c, 17.5f, 14f, 20.5f, 17f, 17.5f, 20f);
                break;
            case PREV:
                fill();
                poly(c, 19f, 5f, 19f, 19f, 8.5f, 12f);
                c.drawRoundRect(4.5f, 5f, 7f, 19f, 1f, 1f, paint);
                break;
            case NEXT:
                fill();
                poly(c, 5f, 5f, 5f, 19f, 15.5f, 12f);
                c.drawRoundRect(17f, 5f, 19.5f, 19f, 1f, 1f, paint);
                break;
            case PLAY:
                fill();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(1.6f);
                poly(c, 7.5f, 4.8f, 19f, 12f, 7.5f, 19.2f);
                break;
            case PAUSE:
                fill();
                c.drawRoundRect(6f, 4.5f, 10f, 19.5f, 1.2f, 1.2f, paint);
                c.drawRoundRect(14f, 4.5f, 18f, 19.5f, 1.2f, 1.2f, paint);
                break;
            case REPEAT:
            case REPEAT_ONCE:
                stroke(1.8f);
                path.reset();
                path.moveTo(4f, 13f);
                path.lineTo(4f, 10f);
                path.quadTo(4f, 7f, 7f, 7f);
                path.lineTo(19.5f, 7f);
                path.moveTo(20f, 11f);
                path.lineTo(20f, 14f);
                path.quadTo(20f, 17f, 17f, 17f);
                path.lineTo(4.5f, 17f);
                c.drawPath(path, paint);
                lines(c, 16.5f, 4f, 19.5f, 7f, 16.5f, 10f);
                lines(c, 7.5f, 14f, 4.5f, 17f, 7.5f, 20f);
                if (kind == REPEAT_ONCE) lines(c, 10.5f, 11f, 12.5f, 9.8f, 12.5f, 14.2f);
                break;
            case ADD_CIRCLE:
                stroke(1.6f);
                c.drawCircle(12f, 12f, 9f, paint);
                c.drawLine(12f, 8f, 12f, 16f, paint);
                c.drawLine(8f, 12f, 16f, 12f, paint);
                break;
            case CHECK_CIRCLE:
                fill();
                c.drawCircle(12f, 12f, 9.6f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2f);
                paint.setColor(0xFF0C1315);
                lines(c, 7.8f, 12.3f, 10.8f, 15.2f, 16.4f, 9.2f);
                break;
            case LYRICS:
                stroke(1.8f);
                c.drawRoundRect(9f, 2.5f, 15f, 13.5f, 3f, 3f, paint);
                c.drawArc(6f, 7f, 18f, 18f, 0f, 180f, false, paint);
                c.drawLine(12f, 18f, 12f, 21.5f, paint);
                c.drawLine(8.5f, 21.5f, 15.5f, 21.5f, paint);
                break;
            case LIBRARY_CLOSE:
            case LIBRARY_OPEN:
                stroke(1.6f);
                c.drawRect(3f,4f,21f,20f,paint);
                c.drawLine(8f,4f,8f,20f,paint);
                if(kind==LIBRARY_CLOSE)lines(c,16f,8f,12f,12f,16f,16f);
                else lines(c,12f,8f,16f,12f,12f,16f);
                break;
            case QUEUE:
                stroke(1.8f);
                c.drawLine(4f, 6f, 20f, 6f, paint);
                c.drawLine(4f, 11f, 20f, 11f, paint);
                c.drawLine(4f, 16f, 11f, 16f, paint);
                fill();
                poly(c, 14.5f, 13.5f, 20f, 16.8f, 14.5f, 20f);
                break;
            case NOWPLAY:
                stroke(1.8f);
                c.drawRoundRect(3f, 5f, 21f, 19f, 2f, 2f, paint);
                c.drawLine(13.5f, 5f, 13.5f, 19f, paint);
                fill();
                c.drawRoundRect(15.5f, 8f, 18.5f, 11f, 0.6f, 0.6f, paint);
                break;
            case FULLSCREEN:
                stroke(1.8f);
                lines(c, 4f, 9f, 4f, 4f, 9f, 4f);
                lines(c, 15f, 4f, 20f, 4f, 20f, 9f);
                lines(c, 20f, 15f, 20f, 20f, 15f, 20f);
                lines(c, 9f, 20f, 4f, 20f, 4f, 15f);
                break;
            case DOWNLOAD:
                stroke(1.8f);
                c.drawCircle(12f, 12f, 9f, paint);
                c.drawLine(12f, 7f, 12f, 16f, paint);
                lines(c, 8.5f, 12.5f, 12f, 16f, 15.5f, 12.5f);
                break;
            case HISTORY:
                stroke(1.8f);
                c.drawCircle(12f, 12f, 8.5f, paint);
                lines(c, 12f, 7.5f, 12f, 12f, 15f, 14f);
                break;
            case SETTINGS:
                stroke(1.8f);
                c.drawCircle(12f, 12f, 3f, paint);
                c.drawCircle(12f, 12f, 7f, paint);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4.0 * i;
                    float cx = (float) Math.cos(a);
                    float cy = (float) Math.sin(a);
                    c.drawLine(12f + cx * 7f, 12f + cy * 7f, 12f + cx * 9.5f, 12f + cy * 9.5f, paint);
                }
                break;
            case CLOSE:
                stroke(w);
                c.drawLine(6f, 6f, 18f, 18f, paint);
                c.drawLine(18f, 6f, 6f, 18f, paint);
                break;
            case MORE:
                fill();
                c.drawCircle(5f, 12f, 1.8f, paint);
                c.drawCircle(12f, 12f, 1.8f, paint);
                c.drawCircle(19f, 12f, 1.8f, paint);
                break;
            case BROWSE:
                stroke(1.8f);
                c.drawRoundRect(3.5f, 7f, 20.5f, 19.5f, 2f, 2f, paint);
                c.drawLine(3.5f, 11.5f, 20.5f, 11.5f, paint);
                lines(c, 7f, 4.5f, 17f, 4.5f);
                break;
            case NOTE:
                fill();
                c.drawCircle(9f, 17f, 2.8f, paint);
                stroke(1.8f);
                lines(c, 11.6f, 17f, 11.6f, 5f, 18f, 7f);
                break;
            case HEART_FILL:
                fill();
                path.reset();
                path.moveTo(12f, 20f);
                path.cubicTo(5f, 15f, 3f, 12f, 3f, 8.8f);
                path.cubicTo(3f, 6f, 5.2f, 4f, 7.8f, 4f);
                path.cubicTo(9.6f, 4f, 11.1f, 5f, 12f, 6.5f);
                path.cubicTo(12.9f, 5f, 14.4f, 4f, 16.2f, 4f);
                path.cubicTo(18.8f, 4f, 21f, 6f, 21f, 8.8f);
                path.cubicTo(21f, 12f, 19f, 15f, 12f, 20f);
                path.close();
                c.drawPath(path, paint);
                break;
            case COLLAPSE:
                stroke(1.8f);
                c.drawRoundRect(3.5f, 4.5f, 20.5f, 19.5f, 2f, 2f, paint);
                c.drawLine(9f, 4.5f, 9f, 19.5f, paint);
                lines(c, 16f, 9f, 13f, 12f, 16f, 15f);
                break;
            case EXPAND:
                stroke(1.8f);
                c.drawRoundRect(3.5f, 4.5f, 20.5f, 19.5f, 2f, 2f, paint);
                c.drawLine(9f, 4.5f, 9f, 19.5f, paint);
                lines(c, 13f, 9f, 16f, 12f, 13f, 15f);
                break;
            case ARTIST:
                stroke(1.8f);
                c.drawCircle(12f, 8.5f, 4f, paint);
                oval.set(4.5f, 14f, 19.5f, 26f);
                c.drawArc(oval, 200f, 140f, false, paint);
                break;
            case DEVICES:
                stroke(1.8f);
                c.drawRoundRect(3f, 5f, 15f, 15.5f, 1.5f, 1.5f, paint);
                c.drawLine(6.5f, 19f, 11.5f, 19f, paint);
                c.drawLine(9f, 15.5f, 9f, 19f, paint);
                c.drawRoundRect(16.5f, 7f, 21f, 19f, 1.5f, 1.5f, paint);
                fill();
                c.drawCircle(18.75f, 15.8f, 1.1f, paint);
                break;
            case EXIT_FULL:
                stroke(1.8f);
                lines(c, 9f, 4f, 9f, 9f, 4f, 9f);
                lines(c, 15f, 4f, 15f, 9f, 20f, 9f);
                lines(c, 20f, 15f, 15f, 15f, 15f, 20f);
                lines(c, 4f, 15f, 9f, 15f, 9f, 20f);
                break;
            case VOLUME:
            case VOLUME_LOW:
            case VOLUME_MUTE:
                fill();
                poly(c, 3.5f, 9.5f, 7.5f, 9.5f, 12.5f, 5f, 12.5f, 19f, 7.5f, 14.5f, 3.5f, 14.5f);
                stroke(1.8f);
                if (kind == VOLUME_MUTE) {
                    c.drawLine(15.5f, 9.5f, 20.5f, 14.5f, paint);
                    c.drawLine(20.5f, 9.5f, 15.5f, 14.5f, paint);
                } else {
                    oval.set(11f, 8f, 17f, 16f);
                    c.drawArc(oval, -60f, 120f, false, paint);
                    if (kind == VOLUME) {
                        oval.set(10f, 4.5f, 21f, 19.5f);
                        c.drawArc(oval, -60f, 120f, false, paint);
                    }
                }
                break;
            default:
                break;
        }
        c.restoreToCount(save);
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
