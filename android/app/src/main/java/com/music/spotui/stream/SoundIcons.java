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
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

final class SoundIcons extends Drawable {
    static final int EQ = 0, LEVEL = 1, SPEED = 2, BALANCE = 3, MONO = 4, CROSSFADE = 5, SILENCE = 6, HEADPHONES = 7, SPEAKER = 8,
            BLUETOOTH = 9, CAR = 10, USB = 11, HOME = 12, MOON = 13, RESET = 14, CHEVRON = 15, UP = 16, DOWN = 17, EYE = 18, EYE_OFF = 19,
            INFO = 20, BASS = 21, PITCH = 22, SHUFFLE = 23, ALBUM = 24, TRASH = 25, CHECK = 26, PLAYLIST = 27, SONG = 28, ALL = 29,
            PLUS = 30, MINUS = 31, SAVE = 32, GRID = 33, SOUND = 34, DEVICE = 35, PREAMP = 36, SPARK = 37, TIMER = 38, BLOCK = 39, NEXT = 40,
            PREVIOUS = 41, PLAY = 42, HEART = 43, CUT = 44, CLOUD = 45, BACKUP = 46, SWIPE = 47, BELL = 48, TABS = 49, LYRICS = 50, TEXT_SIZE = 51,
            ALIGN_LEFT = 52, ALIGN_CENTER = 53, ALIGN_RIGHT = 54, HALL = 55, WIFI = 56, CELL = 57, DOWNLOAD = 58, HISTORY = 59, SEARCH = 60, LIBRARY = 61,
            CARDS = 62, COPY = 63, PASTE = 64, VIDEO = 65, TAP = 66, HOLD = 67, GEAR = 68, MIC = 69, CLOSE = 70, STAR = 71, WAVE = 72, UPLOAD = 73,
            LEFT = 74, RIGHT = 75, REWIND = 76, FORWARD = 77, SHARE = 78, PIN = 79, RADIO = 80, WATER = 81, ROCKET = 82, SNAIL = 83, SPIN = 84, FLAG = 85, GLOW = 86;
    private final int kind, color, size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();

    SoundIcons(int kind, int color, int size) {
        this.kind = kind; this.color = color; this.size = size;
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
    }

    static int forRoute(int kind) {
        return kind == SoundFx.WIRED ? HEADPHONES : kind == SoundFx.BLUETOOTH ? BLUETOOTH : kind == SoundFx.USB ? USB : kind == SoundFx.CAR ? CAR : kind == SoundFx.SPEAKER ? SPEAKER : DEVICE;
    }

    public int getIntrinsicWidth() { return size; }
    public int getIntrinsicHeight() { return size; }
    public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    private void stroke(float w) { paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(w); paint.setColor(color); }
    private void fill() { paint.setStyle(Paint.Style.FILL); paint.setColor(color); }
    private void lines(Canvas c, boolean close, float... p) {
        path.reset(); path.moveTo(p[0], p[1]);
        for (int i = 2; i + 1 < p.length; i += 2) path.lineTo(p[i], p[i + 1]);
        if (close) path.close();
        c.drawPath(path, paint);
    }
    private void arc(Canvas c, float l, float t, float r, float b, float start, float sweep) { oval.set(l, t, r, b); c.drawArc(oval, start, sweep, false, paint); }
    private void round(Canvas c, float l, float t, float r, float b, float radius) { oval.set(l, t, r, b); c.drawRoundRect(oval, radius, radius, paint); }

    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height()) / 24f;
        if (s <= 0) return;
        int save = c.save();
        c.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f);
        c.scale(s, s);
        float w = 2f;
        switch (kind) {
            case EQ:
                stroke(w);
                c.drawLine(6f, 4f, 6f, 20f, paint); c.drawLine(12f, 4f, 12f, 20f, paint); c.drawLine(18f, 4f, 18f, 20f, paint);
                fill(); c.drawCircle(6f, 14f, 2.6f, paint); c.drawCircle(12f, 8f, 2.6f, paint); c.drawCircle(18f, 12.5f, 2.6f, paint);
                break;
            case LEVEL:
                stroke(w);
                c.drawLine(5f, 9f, 5f, 15f, paint); c.drawLine(9.5f, 6f, 9.5f, 18f, paint); c.drawLine(14.5f, 6f, 14.5f, 18f, paint); c.drawLine(19f, 9f, 19f, 15f, paint);
                stroke(1.4f); c.drawLine(2.5f, 4f, 21.5f, 4f, paint); c.drawLine(2.5f, 20f, 21.5f, 20f, paint);
                break;
            case SPEED:
                stroke(w);
                arc(c, 3f, 5f, 21f, 23f, 180f, 180f);
                c.drawLine(12f, 14f, 16.5f, 8.5f, paint);
                fill(); c.drawCircle(12f, 14f, 1.8f, paint);
                stroke(1.6f); c.drawLine(5.2f, 14f, 6.6f, 14f, paint); c.drawLine(17.4f, 14f, 18.8f, 14f, paint); c.drawLine(12f, 6.6f, 12f, 8f, paint);
                break;
            case BALANCE:
                stroke(w);
                c.drawLine(3f, 12f, 21f, 12f, paint);
                c.drawLine(3f, 8.5f, 3f, 15.5f, paint); c.drawLine(21f, 8.5f, 21f, 15.5f, paint);
                fill(); c.drawCircle(14f, 12f, 3.2f, paint);
                break;
            case MONO:
                stroke(w);
                arc(c, 4f, 4f, 20f, 20f, 200f, 140f);
                round(c, 3.5f, 12f, 7.5f, 19f, 1.6f); round(c, 16.5f, 12f, 20.5f, 19f, 1.6f);
                fill(); c.drawCircle(12f, 15.5f, 1.8f, paint);
                break;
            case CROSSFADE:
                stroke(w);
                path.reset(); path.moveTo(3f, 6f); path.cubicTo(10f, 6f, 14f, 18f, 21f, 18f); c.drawPath(path, paint);
                path.reset(); path.moveTo(3f, 18f); path.cubicTo(10f, 18f, 14f, 6f, 21f, 6f); c.drawPath(path, paint);
                break;
            case SILENCE:
                stroke(w);
                c.drawLine(3f, 12f, 7f, 12f, paint); c.drawLine(17f, 12f, 21f, 12f, paint);
                lines(c, false, 7f, 12f, 8.5f, 8f, 10f, 16f, 11.5f, 10f, 12.5f, 14f, 14f, 7f, 15.5f, 15f, 17f, 12f);
                stroke(1.4f); c.drawLine(3f, 5f, 3f, 19f, paint); c.drawLine(21f, 5f, 21f, 19f, paint);
                break;
            case HEADPHONES:
                stroke(w);
                arc(c, 4f, 4f, 20f, 20f, 180f, 180f);
                c.drawLine(4f, 12f, 4f, 16f, paint); c.drawLine(20f, 12f, 20f, 16f, paint);
                fill(); round(c, 3f, 13f, 8f, 20.5f, 2f); round(c, 16f, 13f, 21f, 20.5f, 2f);
                break;
            case SPEAKER:
                stroke(w);
                round(c, 6f, 2.5f, 18f, 21.5f, 2.5f);
                c.drawCircle(12f, 14.5f, 3.2f, paint);
                fill(); c.drawCircle(12f, 7f, 1.2f, paint);
                break;
            case BLUETOOTH:
                stroke(w);
                lines(c, false, 7f, 7.5f, 16.5f, 16f, 12f, 20.5f, 12f, 3.5f, 16.5f, 8f, 7f, 16.5f);
                break;
            case CAR:
                stroke(w);
                lines(c, false, 4f, 13f, 6f, 7.5f, 18f, 7.5f, 20f, 13f);
                round(c, 3f, 12.5f, 21f, 18f, 2.5f);
                c.drawLine(5.5f, 18f, 5.5f, 20.5f, paint); c.drawLine(18.5f, 18f, 18.5f, 20.5f, paint);
                fill(); c.drawCircle(7.5f, 15.2f, 1.3f, paint); c.drawCircle(16.5f, 15.2f, 1.3f, paint);
                break;
            case USB:
                stroke(w);
                c.drawLine(12f, 3f, 12f, 20f, paint);
                lines(c, false, 9.5f, 5.5f, 12f, 3f, 14.5f, 5.5f);
                lines(c, false, 12f, 15f, 7f, 11.5f, 7f, 9f);
                lines(c, false, 12f, 12.5f, 17f, 9.5f, 17f, 7.5f);
                fill(); c.drawCircle(12f, 20f, 1.8f, paint); c.drawCircle(7f, 8.2f, 1.5f, paint); oval.set(15.6f, 5.4f, 18.4f, 8.2f); c.drawRect(oval, paint);
                break;
            case HOME: case GRID:
                stroke(w);
                round(c, 3.5f, 3.5f, 10.5f, 10.5f, 1.6f); round(c, 13.5f, 3.5f, 20.5f, 10.5f, 1.6f);
                if (kind == HOME) { c.drawLine(3.5f, 14.5f, 20.5f, 14.5f, paint); c.drawLine(3.5f, 19.5f, 15f, 19.5f, paint); }
                else { round(c, 3.5f, 13.5f, 10.5f, 20.5f, 1.6f); round(c, 13.5f, 13.5f, 20.5f, 20.5f, 1.6f); }
                break;
            case GLOW:
                // A screen whose top edge glows: the outline of a phone screen, a soft band of
                // light across its top and a small sun above it.
                stroke(w); round(c, 4.5f, 6.5f, 19.5f, 21.5f, 2.6f);
                fill(); paint.setAlpha(110); round(c, 6f, 8f, 18f, 13f, 1.4f); paint.setAlpha(255);
                c.drawCircle(12f, 3.6f, 1.7f, paint);
                stroke(1.4f); c.drawLine(7.5f, 3.6f, 9f, 3.6f, paint); c.drawLine(15f, 3.6f, 16.5f, 3.6f, paint);
                break;
            case MOON:
                fill();
                path.reset();
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW);
                Path bite = new Path(); bite.addCircle(16.5f, 8f, 7f, Path.Direction.CW);
                path.op(bite, Path.Op.DIFFERENCE);
                c.drawPath(path, paint);
                stroke(1.4f); c.drawLine(19f, 15f, 19f, 18f, paint); c.drawLine(17.5f, 16.5f, 20.5f, 16.5f, paint);
                break;
            case RESET:
                stroke(w);
                arc(c, 4f, 4f, 20f, 20f, -60f, 300f);
                lines(c, false, 15.5f, 3.5f, 16.2f, 6.2f, 13.4f, 7.2f);
                break;
            case CHEVRON:
                stroke(w); lines(c, false, 9f, 5f, 16f, 12f, 9f, 19f);
                break;
            case UP:
                stroke(w); lines(c, false, 5f, 15f, 12f, 8f, 19f, 15f);
                break;
            case DOWN:
                stroke(w); lines(c, false, 5f, 9f, 12f, 16f, 19f, 9f);
                break;
            case EYE: case EYE_OFF:
                stroke(w);
                path.reset(); path.moveTo(2.5f, 12f); path.quadTo(12f, 2f, 21.5f, 12f); path.quadTo(12f, 22f, 2.5f, 12f); c.drawPath(path, paint);
                c.drawCircle(12f, 12f, 3f, paint);
                if (kind == EYE_OFF) c.drawLine(4f, 4f, 20f, 20f, paint);
                break;
            case INFO:
                stroke(w); c.drawCircle(12f, 12f, 9f, paint); c.drawLine(12f, 11f, 12f, 16.5f, paint);
                fill(); c.drawCircle(12f, 7.6f, 1.3f, paint);
                break;
            case BASS:
                stroke(w); c.drawCircle(12f, 12f, 9f, paint); c.drawCircle(12f, 12f, 4.5f, paint);
                fill(); c.drawCircle(12f, 12f, 1.6f, paint);
                break;
            case PITCH:
                stroke(w);
                c.drawLine(9f, 17f, 9f, 5f, paint); c.drawLine(9f, 5f, 14f, 6.5f, paint);
                fill(); oval.set(4.5f, 14.5f, 10f, 19.5f); c.drawOval(oval, paint);
                stroke(1.8f); lines(c, false, 17f, 9f, 19f, 6.5f, 21f, 9f); lines(c, false, 17f, 15f, 19f, 17.5f, 21f, 15f);
                break;
            case SHUFFLE:
                stroke(w);
                lines(c, false, 3f, 7f, 7f, 7f, 15f, 17f, 20f, 17f);
                lines(c, false, 3f, 17f, 7f, 17f, 15f, 7f, 20f, 7f);
                lines(c, false, 17.5f, 4.5f, 20f, 7f, 17.5f, 9.5f); lines(c, false, 17.5f, 14.5f, 20f, 17f, 17.5f, 19.5f);
                break;
            case ALBUM:
                stroke(w); c.drawCircle(12f, 12f, 9f, paint); c.drawCircle(12f, 12f, 2.5f, paint);
                stroke(1.2f); arc(c, 6f, 6f, 18f, 18f, 200f, 60f);
                break;
            case TRASH:
                stroke(w);
                c.drawLine(4f, 6.5f, 20f, 6.5f, paint); lines(c, false, 9f, 6.5f, 9.5f, 3.5f, 14.5f, 3.5f, 15f, 6.5f);
                lines(c, false, 6f, 6.5f, 7f, 20.5f, 17f, 20.5f, 18f, 6.5f);
                c.drawLine(10f, 10f, 10f, 17f, paint); c.drawLine(14f, 10f, 14f, 17f, paint);
                break;
            case CHECK:
                stroke(2.4f); lines(c, false, 5f, 12.5f, 10f, 17.5f, 19.5f, 7f);
                break;
            case PLAYLIST:
                stroke(w);
                c.drawLine(3f, 6f, 15f, 6f, paint); c.drawLine(3f, 11f, 15f, 11f, paint); c.drawLine(3f, 16f, 10f, 16f, paint);
                c.drawLine(18f, 8f, 18f, 18f, paint);
                fill(); c.drawCircle(16f, 18f, 2.4f, paint);
                break;
            case SONG:
                stroke(w); c.drawLine(15f, 17f, 15f, 4f, paint); lines(c, false, 15f, 4f, 20f, 6f);
                fill(); oval.set(8.5f, 14f, 15.5f, 20.5f); c.drawOval(oval, paint);
                break;
            case ALL:
                stroke(w); c.drawCircle(12f, 12f, 9f, paint); c.drawLine(3f, 12f, 21f, 12f, paint);
                oval.set(8f, 3f, 16f, 21f); c.drawOval(oval, paint);
                break;
            case PLUS:
                stroke(w); c.drawLine(12f, 5f, 12f, 19f, paint); c.drawLine(5f, 12f, 19f, 12f, paint);
                break;
            case MINUS:
                stroke(w); c.drawLine(5f, 12f, 19f, 12f, paint);
                break;
            case SAVE:
                stroke(w);
                lines(c, true, 5f, 4f, 16f, 4f, 20f, 8f, 20f, 20f, 5f, 20f);
                round(c, 8f, 13f, 16f, 20f, 1f); c.drawLine(8f, 4f, 8f, 8f, paint); c.drawLine(8f, 8f, 14f, 8f, paint);
                break;
            case SOUND:
                fill(); lines(c, true, 3.5f, 9.5f, 7.5f, 9.5f, 12.5f, 5f, 12.5f, 19f, 7.5f, 14.5f, 3.5f, 14.5f);
                stroke(1.8f); arc(c, 11f, 8f, 17f, 16f, -60f, 120f); arc(c, 10f, 4.5f, 21f, 19.5f, -60f, 120f);
                break;
            case DEVICE:
                stroke(w); round(c, 3f, 6f, 21f, 18f, 2.5f); c.drawCircle(8f, 12f, 2.5f, paint);
                c.drawLine(13f, 10f, 18f, 10f, paint); c.drawLine(13f, 14f, 18f, 14f, paint);
                break;
            case PREAMP:
                stroke(w); c.drawLine(4f, 18f, 20f, 18f, paint); lines(c, false, 12f, 15f, 12f, 5f); lines(c, false, 8f, 9f, 12f, 5f, 16f, 9f);
                break;
            case SPARK:
                fill(); lines(c, true, 12f, 2.5f, 14f, 10f, 21.5f, 12f, 14f, 14f, 12f, 21.5f, 10f, 14f, 2.5f, 12f, 10f, 10f);
                break;
            case TIMER:
                stroke(w); c.drawCircle(12f, 13.5f, 7.5f, paint); c.drawLine(12f, 13.5f, 12f, 9.5f, paint); c.drawLine(12f, 13.5f, 15f, 15f, paint);
                c.drawLine(9.5f, 3f, 14.5f, 3f, paint); c.drawLine(12f, 3f, 12f, 6f, paint);
                break;
            case BLOCK:
                stroke(w); c.drawCircle(12f, 12f, 9f, paint); c.drawLine(5.8f, 5.8f, 18.2f, 18.2f, paint);
                break;
            case NEXT:
                fill(); lines(c, true, 5f, 5f, 15f, 12f, 5f, 19f);
                stroke(2.4f); c.drawLine(18.5f, 5.5f, 18.5f, 18.5f, paint);
                break;
            case PREVIOUS:
                fill(); lines(c, true, 19f, 5f, 9f, 12f, 19f, 19f);
                stroke(2.4f); c.drawLine(5.5f, 5.5f, 5.5f, 18.5f, paint);
                break;
            case PLAY:
                fill(); lines(c, true, 7f, 4.5f, 19.5f, 12f, 7f, 19.5f);
                break;
            case HEART:
                stroke(w);
                path.reset(); path.moveTo(12f, 20f); path.cubicTo(3f, 14f, 2.5f, 8f, 6.5f, 5.5f); path.cubicTo(9f, 4f, 11f, 5.5f, 12f, 7.5f);
                path.cubicTo(13f, 5.5f, 15f, 4f, 17.5f, 5.5f); path.cubicTo(21.5f, 8f, 21f, 14f, 12f, 20f); path.close(); c.drawPath(path, paint);
                break;
            case CUT:
                stroke(w); c.drawCircle(6.5f, 7f, 2.8f, paint); c.drawCircle(6.5f, 17f, 2.8f, paint);
                c.drawLine(8.8f, 8.6f, 20f, 17.5f, paint); c.drawLine(8.8f, 15.4f, 20f, 6.5f, paint);
                break;
            case CLOUD:
                stroke(w);
                path.reset(); path.moveTo(7f, 18.5f); path.cubicTo(1.5f, 18.5f, 1.5f, 11f, 7f, 11f); path.cubicTo(7.5f, 4.5f, 16.5f, 4.5f, 17.5f, 10.5f);
                path.cubicTo(23f, 10.5f, 23f, 18.5f, 17.5f, 18.5f); path.close(); c.drawPath(path, paint);
                break;
            case BACKUP: case DOWNLOAD:
                stroke(w); c.drawLine(12f, 3.5f, 12f, 15f, paint); lines(c, false, 7.5f, 10.5f, 12f, 15f, 16.5f, 10.5f);
                lines(c, false, 4f, 16f, 4f, 20f, 20f, 20f, 20f, 16f);
                break;
            case UPLOAD:
                stroke(w); c.drawLine(12f, 15f, 12f, 3.5f, paint); lines(c, false, 7.5f, 8f, 12f, 3.5f, 16.5f, 8f);
                lines(c, false, 4f, 16f, 4f, 20f, 20f, 20f, 20f, 16f);
                break;
            case SWIPE:
                stroke(w); c.drawLine(3f, 12f, 21f, 12f, paint); lines(c, false, 7f, 8f, 3f, 12f, 7f, 16f); lines(c, false, 17f, 8f, 21f, 12f, 17f, 16f);
                fill(); c.drawCircle(12f, 12f, 2.6f, paint);
                break;
            case BELL:
                stroke(w);
                path.reset(); path.moveTo(5f, 17f); path.cubicTo(7f, 15f, 6f, 5f, 12f, 5f); path.cubicTo(18f, 5f, 17f, 15f, 19f, 17f); path.close(); c.drawPath(path, paint);
                c.drawLine(10.5f, 20.5f, 13.5f, 20.5f, paint); c.drawLine(12f, 3f, 12f, 5f, paint);
                break;
            case TABS:
                stroke(w); round(c, 3f, 4f, 21f, 20f, 2.5f); c.drawLine(3f, 15f, 21f, 15f, paint);
                fill(); c.drawCircle(7.5f, 17.5f, 1.2f, paint); c.drawCircle(12f, 17.5f, 1.2f, paint); c.drawCircle(16.5f, 17.5f, 1.2f, paint);
                break;
            case LYRICS:
                stroke(w); c.drawLine(4f, 6f, 16f, 6f, paint); c.drawLine(4f, 11f, 20f, 11f, paint); c.drawLine(4f, 16f, 12f, 16f, paint);
                fill(); c.drawCircle(17.5f, 17f, 2.2f, paint); stroke(1.8f); c.drawLine(19.6f, 17f, 19.6f, 13f, paint);
                break;
            case TEXT_SIZE:
                stroke(w); lines(c, false, 3f, 19f, 8.5f, 5f, 14f, 19f); c.drawLine(5f, 14.5f, 12f, 14.5f, paint);
                stroke(1.8f); lines(c, false, 15f, 19f, 18f, 11.5f, 21f, 19f); c.drawLine(16.1f, 16.5f, 19.9f, 16.5f, paint);
                break;
            case ALIGN_LEFT:
                stroke(w); c.drawLine(4f, 6f, 20f, 6f, paint); c.drawLine(4f, 10f, 13f, 10f, paint); c.drawLine(4f, 14f, 20f, 14f, paint); c.drawLine(4f, 18f, 13f, 18f, paint);
                break;
            case ALIGN_CENTER:
                stroke(w); c.drawLine(4f, 6f, 20f, 6f, paint); c.drawLine(7.5f, 10f, 16.5f, 10f, paint); c.drawLine(4f, 14f, 20f, 14f, paint); c.drawLine(7.5f, 18f, 16.5f, 18f, paint);
                break;
            case ALIGN_RIGHT:
                stroke(w); c.drawLine(4f, 6f, 20f, 6f, paint); c.drawLine(11f, 10f, 20f, 10f, paint); c.drawLine(4f, 14f, 20f, 14f, paint); c.drawLine(11f, 18f, 20f, 18f, paint);
                break;
            case HALL:
                stroke(w); lines(c, false, 3f, 9f, 12f, 3.5f, 21f, 9f); c.drawLine(3f, 20f, 21f, 20f, paint);
                c.drawLine(6f, 10.5f, 6f, 17f, paint); c.drawLine(10f, 10.5f, 10f, 17f, paint); c.drawLine(14f, 10.5f, 14f, 17f, paint); c.drawLine(18f, 10.5f, 18f, 17f, paint);
                break;
            case WIFI:
                stroke(w); arc(c, 1.5f, 5f, 22.5f, 26f, 228f, 84f); arc(c, 5.5f, 10f, 18.5f, 23f, 228f, 84f);
                fill(); c.drawCircle(12f, 18.5f, 1.9f, paint);
                break;
            case CELL:
                stroke(2.6f); c.drawLine(5f, 19f, 5f, 16f, paint); c.drawLine(9.7f, 19f, 9.7f, 13f, paint); c.drawLine(14.3f, 19f, 14.3f, 9.5f, paint); c.drawLine(19f, 19f, 19f, 5f, paint);
                break;
            case HISTORY:
                stroke(w); arc(c, 4f, 4f, 20f, 20f, -150f, 310f); lines(c, false, 2.5f, 6f, 5f, 9.5f, 8.5f, 7.5f);
                lines(c, false, 12f, 8f, 12f, 12.5f, 15f, 14.5f);
                break;
            case SEARCH:
                stroke(w); c.drawCircle(10.5f, 10.5f, 6.5f, paint); c.drawLine(15.5f, 15.5f, 20.5f, 20.5f, paint);
                break;
            case LIBRARY:
                stroke(w); c.drawLine(4.5f, 4f, 4.5f, 20f, paint); c.drawLine(9.5f, 4f, 9.5f, 20f, paint); lines(c, true, 14f, 5f, 20f, 8f, 20f, 20f, 14f, 20f);
                break;
            case CARDS:
                stroke(w); round(c, 4f, 3.5f, 20f, 9.5f, 2f); round(c, 4f, 12f, 20f, 20.5f, 2f); c.drawLine(7.5f, 16.3f, 13f, 16.3f, paint);
                break;
            case COPY:
                stroke(w); round(c, 8f, 8f, 20f, 21f, 2f); lines(c, false, 5f, 16f, 4f, 16f, 4f, 3.5f, 15f, 3.5f, 15f, 4.5f);
                break;
            case PASTE:
                stroke(w); round(c, 5f, 5f, 19f, 21f, 2f); round(c, 9f, 3f, 15f, 7f, 1.2f); c.drawLine(8.5f, 12f, 15.5f, 12f, paint); c.drawLine(8.5f, 16f, 13f, 16f, paint);
                break;
            case VIDEO:
                stroke(w); round(c, 3f, 5f, 21f, 19f, 2.5f);
                fill(); lines(c, true, 10f, 8.8f, 15.5f, 12f, 10f, 15.2f);
                break;
            case TAP:
                stroke(w); c.drawCircle(12f, 12f, 3.5f, paint); stroke(1.6f); arc(c, 4f, 4f, 20f, 20f, 200f, 50f); arc(c, 4f, 4f, 20f, 20f, 290f, 50f); arc(c, 4f, 4f, 20f, 20f, 20f, 50f); arc(c, 4f, 4f, 20f, 20f, 110f, 50f);
                break;
            case HOLD:
                stroke(w); c.drawCircle(12f, 12f, 8.5f, paint);
                fill(); c.drawCircle(12f, 12f, 4f, paint);
                break;
            case GEAR:
                stroke(w); c.drawCircle(12f, 12f, 3.2f, paint); c.drawCircle(12f, 12f, 7f, paint);
                for (int i = 0; i < 8; i++) { double a = i * Math.PI / 4; c.drawLine(12f + (float) Math.cos(a) * 7f, 12f + (float) Math.sin(a) * 7f, 12f + (float) Math.cos(a) * 9.6f, 12f + (float) Math.sin(a) * 9.6f, paint); }
                break;
            case MIC:
                stroke(w); round(c, 9f, 3f, 15f, 14f, 3f); arc(c, 5.5f, 5f, 18.5f, 17.5f, 0f, 180f); c.drawLine(12f, 17.5f, 12f, 21f, paint); c.drawLine(8.5f, 21f, 15.5f, 21f, paint);
                break;
            case CLOSE:
                stroke(w); c.drawLine(6f, 6f, 18f, 18f, paint); c.drawLine(18f, 6f, 6f, 18f, paint);
                break;
            case STAR:
                stroke(w); lines(c, true, 12f, 3f, 14.7f, 9f, 21f, 9.6f, 16.2f, 13.9f, 17.7f, 20.3f, 12f, 16.9f, 6.3f, 20.3f, 7.8f, 13.9f, 3f, 9.6f, 9.3f, 9f);
                break;
            case WAVE:
                stroke(w); c.drawLine(3.5f, 10f, 3.5f, 14f, paint); c.drawLine(7.7f, 6.5f, 7.7f, 17.5f, paint); c.drawLine(12f, 3.5f, 12f, 20.5f, paint); c.drawLine(16.3f, 7.5f, 16.3f, 16.5f, paint); c.drawLine(20.5f, 10.5f, 20.5f, 13.5f, paint);
                break;
            case LEFT:
                stroke(w); c.drawLine(20f, 12f, 4.5f, 12f, paint); lines(c, false, 10f, 6f, 4f, 12f, 10f, 18f);
                break;
            case RIGHT:
                stroke(w); c.drawLine(4f, 12f, 19.5f, 12f, paint); lines(c, false, 14f, 6f, 20f, 12f, 14f, 18f);
                break;
            case REWIND:
                stroke(w); arc(c, 4f, 5f, 20f, 21f, -80f, -280f); lines(c, false, 13.5f, 2f, 10f, 5.2f, 13.5f, 8.2f);
                break;
            case FORWARD:
                stroke(w); arc(c, 4f, 5f, 20f, 21f, -100f, 280f); lines(c, false, 10.5f, 2f, 14f, 5.2f, 10.5f, 8.2f);
                break;
            case SHARE:
                stroke(w); c.drawLine(8.6f, 10.8f, 15.4f, 7.2f, paint); c.drawLine(8.6f, 13.2f, 15.4f, 16.8f, paint);
                fill(); c.drawCircle(6.5f, 12f, 2.6f, paint); c.drawCircle(17.5f, 6f, 2.6f, paint); c.drawCircle(17.5f, 18f, 2.6f, paint);
                break;
            case PIN:
                stroke(w); lines(c, true, 9f, 3.5f, 15f, 3.5f, 14.2f, 10f, 17.5f, 14f, 6.5f, 14f, 9.8f, 10f); c.drawLine(12f, 14f, 12f, 21f, paint);
                break;
            case RADIO:
                stroke(w); round(c, 3f, 8f, 21f, 20f, 2.5f); c.drawLine(6f, 8f, 17f, 3.5f, paint); c.drawCircle(8.5f, 14f, 2.6f, paint); c.drawLine(14f, 12f, 18f, 12f, paint); c.drawLine(14f, 16f, 18f, 16f, paint);
                break;
            case WATER:
                stroke(w);
                path.reset(); path.moveTo(12f, 3f); path.cubicTo(8f, 8.5f, 5.5f, 11.5f, 5.5f, 15f); path.cubicTo(5.5f, 23f, 18.5f, 23f, 18.5f, 15f); path.cubicTo(18.5f, 11.5f, 16f, 8.5f, 12f, 3f); path.close(); c.drawPath(path, paint);
                break;
            case ROCKET:
                stroke(w); lines(c, false, 4f, 7f, 10f, 12f, 4f, 17f); lines(c, false, 11f, 7f, 17f, 12f, 11f, 17f); c.drawLine(20f, 6f, 20f, 18f, paint);
                break;
            case SNAIL:
                stroke(w); lines(c, false, 20f, 7f, 14f, 12f, 20f, 17f); lines(c, false, 13f, 7f, 7f, 12f, 13f, 17f); c.drawLine(4f, 6f, 4f, 18f, paint);
                break;
            case SPIN:
                stroke(w); arc(c, 3f, 7f, 21f, 17f, 20f, 300f); lines(c, false, 16.5f, 4.5f, 19.8f, 8.3f, 15.5f, 10.2f);
                fill(); c.drawCircle(12f, 12f, 2.2f, paint);
                break;
            case FLAG:
                stroke(w); c.drawLine(6f, 3.5f, 6f, 21f, paint); lines(c, true, 6f, 4.5f, 19f, 4.5f, 15.5f, 9f, 19f, 13.5f, 6f, 13.5f);
                break;
            default:
                break;
        }
        c.restoreToCount(save);
    }

    static final class Curve extends Drawable {
        private final int mode, color, accent;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Curve(int mode, int color, int accent) { this.mode = mode; this.color = color; this.accent = accent; paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND); }
        public void draw(Canvas c) {
            Rect b = getBounds();
            float pad = b.height() * 0.12f, left = b.left + pad, right = b.right - pad, top = b.top + pad, bottom = b.bottom - pad;
            paint.setStrokeWidth(Math.max(2f, b.height() / 22f));
            for (int pass = 0; pass < 2; pass++) {
                Path p = new Path();
                for (int i = 0; i <= 40; i++) {
                    float t = i / 40f, v = SoundFx.curve(mode, t, pass == 1);
                    float x = left + (right - left) * t, y = bottom - (bottom - top) * v;
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                paint.setColor(pass == 1 ? accent : color);
                c.drawPath(p, paint);
            }
        }
        public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
        public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
