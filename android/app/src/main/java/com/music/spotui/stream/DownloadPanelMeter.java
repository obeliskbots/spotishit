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
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** Draws the current track’s progress over its cover. */
final class DownloadPanelMeter extends View {
    private boolean active;
    private final Paint arc;
    private final Paint label;
    private final RectF oval;
    private int percent;
    private final Paint scrim;
    private float shown;
    private final Paint track;

    public DownloadPanelMeter(Context context) {
        super(context);
        this.scrim = new Paint(1);
        this.track = new Paint(1);
        this.arc = new Paint(1);
        this.label = new Paint(1);
        this.oval = new RectF();
        this.percent = -1;
        this.scrim.setColor(-1728053248);
        this.track.setStyle(Paint.Style.STROKE);
        this.track.setColor(DownloadPanelStyle.alpha(-1, 70));
        this.arc.setStyle(Paint.Style.STROKE);
        this.arc.setStrokeCap(Paint.Cap.ROUND);
        this.arc.setColor(ThemeStore.map(DownloadPanelStyle.RED));
        this.label.setColor(-1);
        this.label.setTextAlign(Paint.Align.CENTER);
        this.label.setTypeface(Typeface.create("sans-serif", 1));
        setLayerType(1, null);
    }

    public void set(boolean z, int i) {
        this.active = z;
        this.percent = i;
        setVisibility(z ? 0 : 8);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!this.active) {
            return;
        }
        float width = getWidth();
        float height = getHeight();
        float f = width / 2.0f;
        float f2 = height / 2.0f;
        float fMax = Math.max(2.0f, 0.075f * width);
        this.track.setStrokeWidth(fMax);
        this.arc.setStrokeWidth(fMax);
        float fMin = Math.min(width, height) * 0.34f;
        canvas.drawRect(0.0f, 0.0f, width, height, this.scrim);
        this.oval.set(f - fMin, f2 - fMin, f + fMin, f2 + fMin);
        canvas.drawCircle(f, f2, fMin, this.track);
        this.arc.setShadowLayer(fMax * 1.6f, 0.0f, 0.0f, DownloadPanelStyle.alpha(ThemeStore.map(DownloadPanelStyle.RED), 230));
        if (this.percent <= 0) {
            canvas.drawArc(this.oval, 360.0f * ((SystemClock.uptimeMillis() % 900) / 900.0f), 110.0f, false, this.arc);
        } else {
            this.shown += (Math.min(1.0f, this.percent / 100.0f) - this.shown) * 0.2f;
            canvas.drawArc(this.oval, -90.0f, this.shown * 360.0f, false, this.arc);
            this.label.setTextSize(0.78f * fMin);
            canvas.drawText(this.percent + "%", f, f2 + (fMin * 0.28f), this.label);
        }
        postInvalidateOnAnimation();
    }
}
