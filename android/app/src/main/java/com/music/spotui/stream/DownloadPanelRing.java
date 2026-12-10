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
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.os.SystemClock;
import android.view.View;

/** Draws the download panel’s overall progress and completion state. */
final class DownloadPanelRing extends View {
    private final Paint arc;
    private final Paint check;
    private final Path checkPath;
    private int color;
    private boolean done;
    private long doneAt;
    private final Paint halo;
    private boolean issues;
    private final RectF oval;
    private final Path partial;
    private final Paint percent;
    private boolean running;
    private SweepGradient shader;
    private int shaderSize;
    private float shown;
    private final Paint sign;
    private final Paint spark;
    private final float[] sparkAngle;
    private final float[] sparkSpeed;
    private float target;
    private final Paint tip;
    private final Paint track;

    public DownloadPanelRing(Context context) {
        super(context);
        this.track = new Paint(1);
        this.arc = new Paint(1);
        this.tip = new Paint(1);
        this.percent = new Paint(1);
        this.sign = new Paint(1);
        this.check = new Paint(1);
        this.spark = new Paint(1);
        this.halo = new Paint(1);
        this.oval = new RectF();
        this.checkPath = new Path();
        this.partial = new Path();
        this.sparkAngle = new float[26];
        this.sparkSpeed = new float[26];
        int map = ThemeStore.map(DownloadPanelStyle.RED);
        this.color = map;
        this.track.setStyle(Paint.Style.STROKE);
        Paint paint = this.track;
        int map2 = ThemeStore.map(DownloadPanelStyle.TEXT);
        paint.setColor(DownloadPanelStyle.alpha(map2, 26));
        this.arc.setStyle(Paint.Style.STROKE);
        this.arc.setStrokeCap(Paint.Cap.ROUND);
        this.tip.setStyle(Paint.Style.FILL);
        this.tip.setColor(-1);
        this.percent.setColor(map2);
        this.percent.setTextAlign(Paint.Align.CENTER);
        this.percent.setTypeface(DownloadPanelStyle.font(context, "montserrat_black", true));
        this.sign.setColor(map);
        this.sign.setTextAlign(Paint.Align.LEFT);
        this.sign.setTypeface(DownloadPanelStyle.font(context, "montserrat_bold", true));
        this.check.setStyle(Paint.Style.STROKE);
        this.check.setStrokeCap(Paint.Cap.ROUND);
        this.check.setStrokeJoin(Paint.Join.ROUND);
        this.spark.setStyle(Paint.Style.FILL);
        this.halo.setStyle(Paint.Style.FILL);
        for (int i = 0; i < this.sparkAngle.length; i++) {
            this.sparkAngle[i] = (float) ((((double) i) * (6.283185307179586d / ((double) this.sparkAngle.length))) + (((double) (i % 3)) * 0.07d));
            this.sparkSpeed[i] = ((i % 5) * 0.12f) + 0.55f;
        }
        setLayerType(1, null);
    }

    public void update(float f, boolean z, boolean z2, boolean z3) {
        this.target = Math.max(0.0f, Math.min(1.0f, f));
        this.running = z;
        this.issues = z3;
        if (z2 && !this.done) {
            this.doneAt = SystemClock.uptimeMillis();
        }
        this.done = z2;
        this.color = z3 ? DownloadPanelStyle.AMBER : ThemeStore.map(DownloadPanelStyle.RED);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float width = getWidth();
        float height = getHeight();
        float f = width / 2.0f;
        float f2 = height / 2.0f;
        float f3 = width * 0.085f;
        float f4 = f3 * 1.5f;
        float fMin = ((Math.min(width, height) / 2.0f) - (f3 / 2.0f)) - f4;
        long jUptimeMillis = SystemClock.uptimeMillis();
        this.track.setStrokeWidth(f3);
        this.arc.setStrokeWidth(f3);
        this.shown += (this.target - this.shown) * 0.12f;
        if (Math.abs(this.target - this.shown) < 7.0E-4f) {
            this.shown = this.target;
        }
        float fSin = this.running ? (((float) Math.sin(jUptimeMillis / 520.0d)) * 0.5f) + 0.5f : 0.4f;
        this.halo.setColor(DownloadPanelStyle.alpha(this.color, Math.round((22.0f * fSin) + 18.0f)));
        canvas.drawCircle(f, f2, (0.2f * f3) + fMin, this.halo);
        this.oval.set(f - fMin, f2 - fMin, f + fMin, f2 + fMin);
        canvas.drawCircle(f, f2, fMin, this.track);
        SweepGradient sweepGradient = this.shader;
        int map = ThemeStore.map(DownloadPanelStyle.RED);
        if (sweepGradient == null || this.shaderSize != ((int) width)) {
            this.shaderSize = (int) width;
            this.shader = new SweepGradient(f, f2, new int[]{-4053441, map, -25947, -4053441}, new float[]{0.0f, 0.55f, 0.97f, 1.0f});
        }
        float f5 = this.shown * 360.0f;
        if (f5 > 0.5f) {
            canvas.save();
            canvas.rotate(-90.0f, f, f2);
            if (!this.issues) {
                this.arc.setShader(this.shader);
            } else {
                this.arc.setShader(null);
                this.arc.setColor(DownloadPanelStyle.AMBER);
            }
            this.arc.setShadowLayer(((fSin * 0.3f) + 0.7f) * f4, 0.0f, 0.0f, DownloadPanelStyle.alpha(this.color, 215));
            canvas.drawArc(this.oval, 0.0f, f5, false, this.arc);
            canvas.restore();
            double radians = Math.toRadians(f5 - 90.0f);
            float fCos = (((float) Math.cos(radians)) * fMin) + f;
            float fSin2 = (((float) Math.sin(radians)) * fMin) + f2;
            this.tip.setShadowLayer(f4, 0.0f, 0.0f, DownloadPanelStyle.alpha(this.color, 255));
            canvas.drawCircle(fCos, fSin2, f3 * 0.3f, this.tip);
        }
        if (this.done) {
            float fMin2 = Math.min(1.0f, (jUptimeMillis - this.doneAt) / 520.0f);
            this.check.setColor(this.color);
            float f6 = 0.9f;
            this.check.setStrokeWidth(f3 * 0.9f);
            this.check.setShadowLayer(f4, 0.0f, 0.0f, DownloadPanelStyle.alpha(this.color, 220));
            float f7 = fMin * 0.46f;
            this.checkPath.reset();
            this.checkPath.moveTo(f - (0.62f * f7), f2 + (0.02f * f7));
            this.checkPath.lineTo(f - (f7 * 0.12f), (0.52f * f7) + f2);
            this.checkPath.lineTo((0.72f * f7) + f, f2 - (f7 * 0.46f));
            int i = 0;
            PathMeasure pathMeasure = new PathMeasure(this.checkPath, false);
            this.partial.reset();
            pathMeasure.getSegment(0.0f, pathMeasure.getLength() * fMin2, this.partial, true);
            canvas.drawPath(this.partial, this.check);
            long j = jUptimeMillis - this.doneAt;
            if (j < 1300) {
                float f8 = j / 1300.0f;
                while (i < this.sparkAngle.length) {
                    float f9 = ((this.sparkSpeed[i] * f6 * f8) + 0.95f) * fMin;
                    int i2 = i;
                    float fCos2 = (((float) Math.cos(this.sparkAngle[i])) * f9) + f;
                    float fSin3 = (((float) Math.sin(this.sparkAngle[i2])) * f9) + f2;
                    this.spark.setColor(DownloadPanelStyle.alpha(i2 % 2 == 0 ? map : -15671, (int) ((1.0f - f8) * 255.0f)));
                    canvas.drawCircle(fCos2, fSin3, 0.24f * f3 * (1.0f - (0.6f * f8)), this.spark);
                    i = i2 + 1;
                    f6 = 0.9f;
                }
            }
        } else {
            int iRound = Math.round(this.shown * 100.0f);
            this.percent.setTextSize(0.74f * fMin);
            this.sign.setTextSize(fMin * 0.34f);
            this.percent.setShadowLayer(0.14f * fMin, 0.0f, 0.0f, DownloadPanelStyle.alpha(map, 150));
            String strValueOf = String.valueOf(iRound);
            float fMeasureText = this.percent.measureText(strValueOf);
            float f10 = fMin * 0.04f;
            float fMeasureText2 = f - (((this.sign.measureText("%") + fMeasureText) + f10) / 2.0f);
            float textSize = f2 + (this.percent.getTextSize() * 0.34f);
            this.percent.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(strValueOf, fMeasureText2, textSize, this.percent);
            canvas.drawText("%", fMeasureText2 + fMeasureText + f10, textSize - (this.percent.getTextSize() * 0.42f), this.sign);
        }
        if (this.running || ((this.done && jUptimeMillis - this.doneAt < 1500) || this.shown != this.target)) {
            postInvalidateOnAnimation();
        }
    }
}
