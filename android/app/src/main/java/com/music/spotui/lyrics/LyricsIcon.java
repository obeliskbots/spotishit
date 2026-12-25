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

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** The icons of the Classic lyrics style, drawn from the 24x24 paths of its web page. */
final class LyricsIcon extends Drawable {
    static final int SETTINGS = 0;
    static final int PREVIOUS = 1;
    static final int PLAY = 2;
    static final int PAUSE = 3;
    static final int NEXT = 4;
    static final int EXPAND = 5;
    static final int COLLAPSE = 6;

    private final int kind;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    LyricsIcon(int kind, int color) {
        this.kind = kind;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(color);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(color);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        float sx = b.width() / 24f;
        float sy = b.height() / 24f;
        float s = Math.min(sx, sy);
        canvas.save();
        canvas.translate(b.left + (b.width() - 24f * s) * 0.5f, b.top + (b.height() - 24f * s) * 0.5f);
        canvas.scale(s, s);
        path.reset();
        switch (kind) {
            case SETTINGS:
                canvas.drawLine(4f, 7f, 20f, 7f, stroke);
                canvas.drawLine(4f, 17f, 20f, 17f, stroke);
                canvas.drawCircle(9f, 7f, 3f, stroke);
                canvas.drawCircle(15f, 17f, 3f, stroke);
                break;
            case PREVIOUS:
                canvas.drawRect(5f, 5f, 7f, 19f, fill);
                path.moveTo(19f, 5f);
                path.lineTo(19f, 19f);
                path.lineTo(8f, 12f);
                path.close();
                canvas.drawPath(path, fill);
                break;
            case PLAY:
                path.moveTo(8f, 5f);
                path.lineTo(8f, 19f);
                path.lineTo(19f, 12f);
                path.close();
                canvas.drawPath(path, fill);
                break;
            case PAUSE:
                canvas.drawRect(6f, 5f, 10f, 19f, fill);
                canvas.drawRect(14f, 5f, 18f, 19f, fill);
                break;
            case NEXT:
                canvas.drawRect(17f, 5f, 19f, 19f, fill);
                path.moveTo(5f, 5f);
                path.lineTo(5f, 19f);
                path.lineTo(16f, 12f);
                path.close();
                canvas.drawPath(path, fill);
                break;
            case EXPAND:
                path.moveTo(8f, 3f); path.lineTo(3f, 3f); path.lineTo(3f, 8f);
                path.moveTo(16f, 3f); path.lineTo(21f, 3f); path.lineTo(21f, 8f);
                path.moveTo(3f, 16f); path.lineTo(3f, 21f); path.lineTo(8f, 21f);
                path.moveTo(16f, 21f); path.lineTo(21f, 21f); path.lineTo(21f, 16f);
                canvas.drawPath(path, stroke);
                break;
            case COLLAPSE:
                path.moveTo(3f, 8f); path.lineTo(8f, 8f); path.lineTo(8f, 3f);
                path.moveTo(16f, 3f); path.lineTo(16f, 8f); path.lineTo(21f, 8f);
                path.moveTo(8f, 21f); path.lineTo(8f, 16f); path.lineTo(3f, 16f);
                path.moveTo(16f, 21f); path.lineTo(16f, 16f); path.lineTo(21f, 16f);
                canvas.drawPath(path, stroke);
                break;
            default:
                break;
        }
        canvas.restore();
    }

    @Override
    public void setAlpha(int alpha) {
        stroke.setAlpha(alpha);
        fill.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        stroke.setColorFilter(colorFilter);
        fill.setColorFilter(colorFilter);
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
