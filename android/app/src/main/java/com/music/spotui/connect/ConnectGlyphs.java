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
package com.music.spotui.connect;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import java.util.Locale;

/** Draws device and output glyphs for the Connect mini-player icon and device picker. */
public final class ConnectGlyphs {
    public static final int BLUETOOTH = 1;
    public static final int HEADPHONES = 2;
    public static final int PHONE = 3;
    public static final int COMPUTER = 4;
    public static final int SPEAKER = 5;
    public static final int DEVICES = 6;
    public static final int TV = 7;
    public static final int USB = 8;
    public static final int CAST = 9;

    private ConnectGlyphs() { }

    public static int forType(String type) {
        String value = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (value.contains("computer")) return COMPUTER;
        if (value.contains("smartphone") || value.contains("tablet")) return PHONE;
        if (value.contains("tv") || value.contains("castvideo") || value.contains("stb")) return TV;
        return SPEAKER;
    }

    public static int forOutput(ConnectState.Output output) {
        if (output == null) return DEVICES;
        if (output.kind == ConnectState.REMOTE) return forType(output.detail);
        if (output.kind == ConnectState.BLUETOOTH) return BLUETOOTH;
        if (output.kind == ConnectState.WIRED) return HEADPHONES;
        if (output.kind == ConnectState.USB) return USB;
        return DEVICES;
    }

    /** The picture of the device itself, where {@link #forOutput} shows the way the music takes to it. */
    static int forDevice(ConnectState.Output output) {
        return output.kind == ConnectState.REMOTE ? forType(output.detail) : forLocal(output.kind);
    }

    /** The picture of this phone or of something connected to it. */
    static int forLocal(int kind) {
        if (kind == ConnectState.PHONE) return PHONE;
        return kind == ConnectState.USB ? USB : HEADPHONES;
    }

    public static void draw(Canvas canvas, int glyph, float left, float top, float size, int color, Paint paint) {
        float u = size / 24f;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, 1.9f * u));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path path = new Path();
        RectF box = new RectF();
        switch (glyph) {
            case BLUETOOTH:
                path.moveTo(left + 6.5f * u, top + 7f * u);
                path.lineTo(left + 17f * u, top + 16.5f * u);
                path.lineTo(left + 12f * u, top + 21.5f * u);
                path.lineTo(left + 12f * u, top + 2.5f * u);
                path.lineTo(left + 17f * u, top + 7.5f * u);
                path.lineTo(left + 6.5f * u, top + 17f * u);
                canvas.drawPath(path, paint);
                break;
            case HEADPHONES:
                box.set(left + 3.5f * u, top + 3f * u, left + 20.5f * u, top + 20f * u);
                path.arcTo(box, 180f, 180f);
                path.moveTo(left + 3.5f * u, top + 11.5f * u);
                path.lineTo(left + 3.5f * u, top + 15.5f * u);
                path.moveTo(left + 20.5f * u, top + 11.5f * u);
                path.lineTo(left + 20.5f * u, top + 15.5f * u);
                canvas.drawPath(path, paint);
                box.set(left + 3f * u, top + 13f * u, left + 8.5f * u, top + 21.5f * u);
                canvas.drawRoundRect(box, 2.6f * u, 2.6f * u, paint);
                box.set(left + 15.5f * u, top + 13f * u, left + 21f * u, top + 21.5f * u);
                canvas.drawRoundRect(box, 2.6f * u, 2.6f * u, paint);
                break;
            case PHONE:
                box.set(left + 6.5f * u, top + 2f * u, left + 17.5f * u, top + 22f * u);
                canvas.drawRoundRect(box, 2.4f * u, 2.4f * u, paint);
                canvas.drawLine(left + 10.5f * u, top + 18.5f * u, left + 13.5f * u, top + 18.5f * u, paint);
                break;
            case COMPUTER:
                box.set(left + 4f * u, top + 5f * u, left + 20f * u, top + 16f * u);
                canvas.drawRoundRect(box, 1.5f * u, 1.5f * u, paint);
                canvas.drawLine(left + 2f * u, top + 19.5f * u, left + 22f * u, top + 19.5f * u, paint);
                break;
            case TV:
                box.set(left + 2f * u, top + 4.5f * u, left + 22f * u, top + 17f * u);
                canvas.drawRoundRect(box, 1.5f * u, 1.5f * u, paint);
                canvas.drawLine(left + 8f * u, top + 20.5f * u, left + 16f * u, top + 20.5f * u, paint);
                break;
            case USB:
                canvas.drawLine(left + 12f * u, top + 2.5f * u, left + 12f * u, top + 21f * u, paint);
                path.moveTo(left + 12f * u, top + 15f * u);
                path.lineTo(left + 7f * u, top + 11f * u);
                path.lineTo(left + 7f * u, top + 8f * u);
                path.moveTo(left + 12f * u, top + 12.5f * u);
                path.lineTo(left + 17f * u, top + 9f * u);
                path.lineTo(left + 17f * u, top + 6.5f * u);
                canvas.drawPath(path, paint);
                canvas.drawCircle(left + 12f * u, top + 21f * u, 1.4f * u, paint);
                break;
            case CAST:
                path.moveTo(left + 3f * u, top + 8.5f * u);
                path.lineTo(left + 3f * u, top + 5f * u);
                path.lineTo(left + 21f * u, top + 5f * u);
                path.lineTo(left + 21f * u, top + 19f * u);
                path.lineTo(left + 14.5f * u, top + 19f * u);
                box.set(left - 5f * u, top + 11f * u, left + 11f * u, top + 27f * u);
                path.addArc(box, 270f, 90f);
                box.set(left - 1f * u, top + 15f * u, left + 7f * u, top + 23f * u);
                path.addArc(box, 270f, 90f);
                canvas.drawPath(path, paint);
                break;
            case DEVICES:
                box.set(left + 2f * u, top + 3.5f * u, left + 12.5f * u, top + 20.5f * u);
                canvas.drawRoundRect(box, 2f * u, 2f * u, paint);
                canvas.drawCircle(left + 7.25f * u, top + 14.5f * u, 2.6f * u, paint);
                canvas.drawCircle(left + 7.25f * u, top + 8f * u, 0.6f * u, paint);
                box.set(left + 15f * u, top + 8.5f * u, left + 22f * u, top + 20.5f * u);
                canvas.drawRoundRect(box, 1.6f * u, 1.6f * u, paint);
                break;
            default:
                box.set(left + 5.5f * u, top + 2f * u, left + 18.5f * u, top + 22f * u);
                canvas.drawRoundRect(box, 2.4f * u, 2.4f * u, paint);
                canvas.drawCircle(left + 12f * u, top + 14.5f * u, 3.6f * u, paint);
                canvas.drawCircle(left + 12f * u, top + 6.8f * u, 0.7f * u, paint);
                break;
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
