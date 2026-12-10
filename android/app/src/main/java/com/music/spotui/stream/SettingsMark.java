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

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class SettingsMark extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path ring = new Path(), cut = new Path(), sweep = new Path(), arrow = new Path();
    private final int size;

    SettingsMark(int color, int size) {
        this.size = size; paint.setColor(color);
        ring.setFillType(Path.FillType.EVEN_ODD);
        ring.addOval(new RectF(8, 9, 56, 57), Path.Direction.CW);
        ring.addOval(new RectF(16.6f, 15.2f, 50.6f, 49.2f), Path.Direction.CW);
        cut.moveTo(32, 33); cut.lineTo(40, -10); cut.lineTo(72, -10); cut.lineTo(72, 18); cut.close();
        sweep.moveTo(14.6f, 37.5f); sweep.cubicTo(13.4f, 24.6f, 25.4f, 13.6f, 46.4f, 13.4f);
        sweep.lineTo(48.4f, 15.6f); sweep.cubicTo(30.8f, 17.4f, 19.8f, 25.2f, 14.6f, 37.5f); sweep.close();
        arrow.moveTo(55, 8); arrow.lineTo(41.6f, 11.2f); arrow.lineTo(47.4f, 14.4f); arrow.lineTo(48.8f, 21.4f); arrow.close();
    }
    public void draw(Canvas canvas) {
        canvas.save(); canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 64f, getBounds().height() / 64f);
        canvas.save(); canvas.clipOutPath(cut); canvas.drawPath(ring, paint); canvas.restore();
        canvas.drawPath(sweep, paint); canvas.drawPath(arrow, paint); canvas.drawCircle(56, 54, 3.4f, paint); canvas.restore();
    }
    public int getIntrinsicWidth() { return size; }
    public int getIntrinsicHeight() { return size; }
    public void setAlpha(int value) { paint.setAlpha(value); invalidateSelf(); }
    public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
