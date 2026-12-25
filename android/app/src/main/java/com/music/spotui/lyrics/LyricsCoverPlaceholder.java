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
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** The rings of a record, shown until the cover of the song is there (#art in style.css). */
final class LyricsCoverPlaceholder extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int lastW = -1;
    private int lastH = -1;

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.width() <= 0 || b.height() <= 0) return;
        if (b.width() != lastW || b.height() != lastH) {
            lastW = b.width();
            lastH = b.height();
            paint.setShader(new RadialGradient(
                    b.exactCenterX(),
                    b.exactCenterY(),
                    Math.max(1f, Math.max(b.width(), b.height()) * 0.5f),
                    new int[] {0x14FFFFFF, 0xFF211B2B, 0x0BFFFFFF, 0xFF211B2B, 0x0BFFFFFF, 0xFF211B2B},
                    new float[] {0.06f, 0.25f, 0.28f, 0.42f, 0.45f, 1.0f},
                    Shader.TileMode.CLAMP));
        }
        canvas.drawRect(b, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
    @Override public int getOpacity() { return PixelFormat.OPAQUE; }
}
