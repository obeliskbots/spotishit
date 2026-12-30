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

/**
 * The line icons of the sound pages, the player cards and the rows of Settings. Every icon is drawn
 * on a square of 24 units with rounded line ends, in one colour. {@link SettingsGlyphs} has newer
 * drawings for many of the kinds and uses these for the rest.
 */
final class SoundIcons extends Drawable {
    static final int EQ = 0;
    static final int LEVEL = 1;
    static final int SPEED = 2;
    static final int BALANCE = 3;
    static final int MONO = 4;
    static final int CROSSFADE = 5;
    static final int SILENCE = 6;
    static final int HEADPHONES = 7;
    static final int SPEAKER = 8;
    static final int BLUETOOTH = 9;
    static final int CAR = 10;
    static final int USB = 11;
    static final int HOME = 12;
    static final int MOON = 13;
    static final int RESET = 14;
    static final int CHEVRON = 15;
    static final int UP = 16;
    static final int DOWN = 17;
    static final int EYE = 18;
    static final int EYE_OFF = 19;
    static final int INFO = 20;
    static final int BASS = 21;
    static final int PITCH = 22;
    static final int SHUFFLE = 23;
    static final int ALBUM = 24;
    static final int TRASH = 25;
    static final int CHECK = 26;
    static final int PLAYLIST = 27;
    static final int SONG = 28;
    static final int ALL = 29;
    static final int PLUS = 30;
    static final int MINUS = 31;
    static final int SAVE = 32;
    static final int GRID = 33;
    static final int SOUND = 34;
    static final int DEVICE = 35;
    static final int PREAMP = 36;
    static final int SPARK = 37;
    static final int TIMER = 38;
    static final int BLOCK = 39;
    static final int NEXT = 40;
    static final int PREVIOUS = 41;
    static final int PLAY = 42;
    static final int HEART = 43;
    static final int CUT = 44;
    static final int CLOUD = 45;
    static final int BACKUP = 46;
    static final int SWIPE = 47;
    static final int BELL = 48;
    static final int TABS = 49;
    static final int LYRICS = 50;
    static final int TEXT_SIZE = 51;
    static final int HALL = 55;
    static final int WIFI = 56;
    static final int CELL = 57;
    static final int DOWNLOAD = 58;
    static final int HISTORY = 59;
    static final int SEARCH = 60;
    static final int LIBRARY = 61;
    static final int CARDS = 62;
    static final int COPY = 63;
    static final int PASTE = 64;
    static final int VIDEO = 65;
    static final int TAP = 66;
    static final int HOLD = 67;
    static final int GEAR = 68;
    static final int MIC = 69;
    static final int CLOSE = 70;
    static final int STAR = 71;
    static final int WAVE = 72;
    static final int UPLOAD = 73;
    static final int LEFT = 74;
    static final int RIGHT = 75;
    static final int REWIND = 76;
    static final int FORWARD = 77;
    static final int SHARE = 78;
    static final int RADIO = 80;
    static final int WATER = 81;
    static final int ROCKET = 82;
    static final int SNAIL = 83;
    static final int SPIN = 84;
    static final int FLAG = 85;
    static final int GLOW = 86;
    static final int FOLDER = 87;
    static final int VIBRATE = 88;

    /** Units across the square that every icon is drawn on. */
    private static final float GRID_UNITS = 24f;

    private final int kind;
    private final int color;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int alpha = 255;
    private final Path path = new Path();
    private final RectF bounds = new RectF();

    /** Where the drawing in progress goes; set only while {@link #draw} runs. */
    private Canvas canvas;

    /** The icon [kind] in the colour [color], [size] pixels wide and high. */
    SoundIcons(int kind, int color, int size) {
        this.kind = kind;
        this.color = color;
        this.size = size;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** The icon for one of the output routes of {@link SoundFx}. */
    static int forRoute(int route) {
        return switch (route) {
            case SoundRoute.WIRED -> HEADPHONES;
            case SoundRoute.BLUETOOTH -> BLUETOOTH;
            case SoundRoute.USB -> USB;
            case SoundRoute.CAR -> CAR;
            case SoundRoute.SPEAKER -> SPEAKER;
            default -> DEVICE;
        };
    }

    @Override
    public int getIntrinsicWidth() {
        return size;
    }

    @Override
    public int getIntrinsicHeight() {
        return size;
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    @Override
    public void draw(Canvas target) {
        Rect area = getBounds();
        float scale = Math.min(area.width(), area.height()) / GRID_UNITS;
        if (scale <= 0) return;
        float drawn = GRID_UNITS * scale;
        int saved = target.save();
        target.translate(
                area.left + (area.width() - drawn) / 2f, area.top + (area.height() - drawn) / 2f);
        target.scale(scale, scale);
        canvas = target;
        drawKind();
        canvas = null;
        target.restoreToCount(saved);
    }

    private void drawKind() {
        switch (kind) {
            case EQ -> drawEq();
            case LEVEL -> drawLevel();
            case SPEED -> drawSpeed();
            case BALANCE -> drawBalance();
            case MONO -> drawMono();
            case CROSSFADE -> drawCrossfade();
            case SILENCE -> drawSilence();
            case HEADPHONES -> drawHeadphones();
            case SPEAKER -> drawSpeaker();
            case BLUETOOTH -> drawBluetooth();
            case CAR -> drawCar();
            case USB -> drawUsb();
            case HOME -> drawHome();
            case MOON -> drawMoon();
            case RESET -> drawReset();
            case CHEVRON -> drawChevron();
            case UP -> drawUp();
            case DOWN -> drawDown();
            case EYE -> drawEye();
            case EYE_OFF -> drawEyeOff();
            case INFO -> drawInfo();
            case BASS -> drawBass();
            case PITCH -> drawPitch();
            case SHUFFLE -> drawShuffle();
            case ALBUM -> drawAlbum();
            case TRASH -> drawTrash();
            case CHECK -> drawCheck();
            case PLAYLIST -> drawPlaylist();
            case SONG -> drawSong();
            case ALL -> drawAll();
            case PLUS -> drawPlus();
            case MINUS -> drawMinus();
            case SAVE -> drawSave();
            case GRID -> drawGrid();
            case SOUND -> drawSound();
            case DEVICE -> drawDevice();
            case VIBRATE -> drawVibrate();
            case PREAMP -> drawPreamp();
            case SPARK -> drawSpark();
            case TIMER -> drawTimer();
            case BLOCK -> drawBlock();
            case NEXT -> drawNext();
            case PREVIOUS -> drawPrevious();
            case PLAY -> drawPlay();
            case HEART -> drawHeart();
            case CUT -> drawCut();
            case CLOUD -> drawCloud();
            case BACKUP -> drawDownload();
            case SWIPE -> drawSwipe();
            case BELL -> drawBell();
            case TABS -> drawTabs();
            case LYRICS -> drawLyrics();
            case TEXT_SIZE -> drawTextSize();
            case HALL -> drawHall();
            case WIFI -> drawWifi();
            case CELL -> drawCell();
            case DOWNLOAD -> drawDownload();
            case HISTORY -> drawHistory();
            case SEARCH -> drawSearch();
            case LIBRARY -> drawLibrary();
            case CARDS -> drawCards();
            case COPY -> drawCopy();
            case PASTE -> drawPaste();
            case VIDEO -> drawVideo();
            case TAP -> drawTap();
            case HOLD -> drawHold();
            case GEAR -> drawGear();
            case MIC -> drawMic();
            case CLOSE -> drawClose();
            case STAR -> drawStar();
            case WAVE -> drawWave();
            case UPLOAD -> drawUpload();
            case LEFT -> drawLeft();
            case RIGHT -> drawRight();
            case REWIND -> drawRewind();
            case FORWARD -> drawForward();
            case SHARE -> drawShare();
            case RADIO -> drawRadio();
            case WATER -> drawWater();
            case ROCKET -> drawRocket();
            case SNAIL -> drawSnail();
            case SPIN -> drawSpin();
            case FLAG -> drawFlag();
            case GLOW -> drawGlow();
            default -> {}
        }
    }

    // ---- The pen ----

    /** The next lines are drawn [width] units wide. */
    private void stroke(float width) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setColor(color);
    }

    /** The next shapes are filled. */
    private void fill() {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
    }

    private void line(float fromX, float fromY, float toX, float toY) {
        canvas.drawLine(fromX, fromY, toX, toY, paint);
    }

    private void circle(float x, float y, float radius) {
        canvas.drawCircle(x, y, radius, paint);
    }

    /** A line through [points], which are pairs of x and y. */
    private void polyline(float... points) {
        through(points);
        canvas.drawPath(path, paint);
    }

    /** The closed shape with the corners [points], which are pairs of x and y. */
    private void polygon(float... points) {
        through(points);
        path.close();
        canvas.drawPath(path, paint);
    }

    private void through(float... points) {
        path.reset();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i + 1 < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
    }

    /** The part of an ellipse from the angle [start] on, [sweep] degrees long. */
    private void arc(float left, float top, float right, float bottom, float start, float sweep) {
        bounds.set(left, top, right, bottom);
        canvas.drawArc(bounds, start, sweep, false, paint);
    }

    /** A rectangle with round corners. */
    private void box(float left, float top, float right, float bottom, float radius) {
        bounds.set(left, top, right, bottom);
        canvas.drawRoundRect(bounds, radius, radius, paint);
    }

    // ---- Sound ----

    private void drawEq() {
        stroke(2f);
        line(6f, 4f, 6f, 20f);
        line(12f, 4f, 12f, 20f);
        line(18f, 4f, 18f, 20f);
        fill();
        circle(6f, 14f, 2.6f);
        circle(12f, 8f, 2.6f);
        circle(18f, 12.5f, 2.6f);
    }

    private void drawLevel() {
        stroke(2f);
        line(5f, 9f, 5f, 15f);
        line(9.5f, 6f, 9.5f, 18f);
        line(14.5f, 6f, 14.5f, 18f);
        line(19f, 9f, 19f, 15f);
        stroke(1.4f);
        line(2.5f, 4f, 21.5f, 4f);
        line(2.5f, 20f, 21.5f, 20f);
    }

    private void drawSpeed() {
        stroke(2f);
        arc(3f, 5f, 21f, 23f, 180f, 180f);
        line(12f, 14f, 16.5f, 8.5f);
        fill();
        circle(12f, 14f, 1.8f);
        stroke(1.6f);
        line(5.2f, 14f, 6.6f, 14f);
        line(17.4f, 14f, 18.8f, 14f);
        line(12f, 6.6f, 12f, 8f);
    }

    private void drawBalance() {
        stroke(2f);
        line(3f, 12f, 21f, 12f);
        line(3f, 8.5f, 3f, 15.5f);
        line(21f, 8.5f, 21f, 15.5f);
        fill();
        circle(14f, 12f, 3.2f);
    }

    /** Two ear cups with one dot between them. */
    private void drawMono() {
        stroke(2f);
        arc(4f, 4f, 20f, 20f, 200f, 140f);
        box(3.5f, 12f, 7.5f, 19f, 1.6f);
        box(16.5f, 12f, 20.5f, 19f, 1.6f);
        fill();
        circle(12f, 15.5f, 1.8f);
    }

    private void drawCrossfade() {
        stroke(2f);
        path.reset();
        path.moveTo(3f, 6f);
        path.cubicTo(10f, 6f, 14f, 18f, 21f, 18f);
        canvas.drawPath(path, paint);
        path.reset();
        path.moveTo(3f, 18f);
        path.cubicTo(10f, 18f, 14f, 6f, 21f, 6f);
        canvas.drawPath(path, paint);
    }

    /** A wave that is quiet at both ends, between two marks. */
    private void drawSilence() {
        stroke(2f);
        line(3f, 12f, 7f, 12f);
        line(17f, 12f, 21f, 12f);
        polyline(
                7f, 12f, 8.5f, 8f, 10f, 16f, 11.5f, 10f, 12.5f, 14f, 14f, 7f, 15.5f, 15f, 17f, 12f);
        stroke(1.4f);
        line(3f, 5f, 3f, 19f);
        line(21f, 5f, 21f, 19f);
    }

    /** The cone of a loudspeaker. */
    private void drawBass() {
        stroke(2f);
        circle(12f, 12f, 9f);
        circle(12f, 12f, 4.5f);
        fill();
        circle(12f, 12f, 1.6f);
    }

    private void drawPitch() {
        stroke(2f);
        line(9f, 17f, 9f, 5f);
        line(9f, 5f, 14f, 6.5f);
        fill();
        canvas.drawOval(4.5f, 14.5f, 10f, 19.5f, paint);
        stroke(1.8f);
        polyline(17f, 9f, 19f, 6.5f, 21f, 9f);
        polyline(17f, 15f, 19f, 17.5f, 21f, 15f);
    }

    /** An arrow that rises from a base line. */
    private void drawPreamp() {
        stroke(2f);
        line(4f, 18f, 20f, 18f);
        polyline(12f, 15f, 12f, 5f);
        polyline(8f, 9f, 12f, 5f, 16f, 9f);
    }

    /** A loudspeaker with two sound waves. */
    private void drawSound() {
        fill();
        polygon(3.5f, 9.5f, 7.5f, 9.5f, 12.5f, 5f, 12.5f, 19f, 7.5f, 14.5f, 3.5f, 14.5f);
        stroke(1.8f);
        arc(11f, 8f, 17f, 16f, -60f, 120f);
        arc(10f, 4.5f, 21f, 19.5f, -60f, 120f);
    }

    private void drawWave() {
        stroke(2f);
        line(3.5f, 10f, 3.5f, 14f);
        line(7.7f, 6.5f, 7.7f, 17.5f);
        line(12f, 3.5f, 12f, 20.5f);
        line(16.3f, 7.5f, 16.3f, 16.5f);
        line(20.5f, 10.5f, 20.5f, 13.5f);
    }

    /** A concert hall with columns. */
    private void drawHall() {
        stroke(2f);
        polyline(3f, 9f, 12f, 3.5f, 21f, 9f);
        line(3f, 20f, 21f, 20f);
        line(6f, 10.5f, 6f, 17f);
        line(10f, 10.5f, 10f, 17f);
        line(14f, 10.5f, 14f, 17f);
        line(18f, 10.5f, 18f, 17f);
    }

    private void drawRadio() {
        stroke(2f);
        box(3f, 8f, 21f, 20f, 2.5f);
        line(6f, 8f, 17f, 3.5f);
        circle(8.5f, 14f, 2.6f);
        line(14f, 12f, 18f, 12f);
        line(14f, 16f, 18f, 16f);
    }

    private void drawWater() {
        stroke(2f);
        path.reset();
        path.moveTo(12f, 3f);
        path.cubicTo(8f, 8.5f, 5.5f, 11.5f, 5.5f, 15f);
        path.cubicTo(5.5f, 23f, 18.5f, 23f, 18.5f, 15f);
        path.cubicTo(18.5f, 11.5f, 16f, 8.5f, 12f, 3f);
        path.close();
        canvas.drawPath(path, paint);
    }

    /** Two arrow heads that point at a line on the right. */
    private void drawRocket() {
        stroke(2f);
        polyline(4f, 7f, 10f, 12f, 4f, 17f);
        polyline(11f, 7f, 17f, 12f, 11f, 17f);
        line(20f, 6f, 20f, 18f);
    }

    /** Two arrow heads that point away from a line on the left. */
    private void drawSnail() {
        stroke(2f);
        polyline(20f, 7f, 14f, 12f, 20f, 17f);
        polyline(13f, 7f, 7f, 12f, 13f, 17f);
        line(4f, 6f, 4f, 18f);
    }

    /** An arrow that circles a dot. */
    private void drawSpin() {
        stroke(2f);
        arc(3f, 7f, 21f, 17f, 20f, 300f);
        polyline(16.5f, 4.5f, 19.8f, 8.3f, 15.5f, 10.2f);
        fill();
        circle(12f, 12f, 2.2f);
    }

    // ---- Playback and music ----

    private void drawPlay() {
        fill();
        polygon(7f, 4.5f, 19.5f, 12f, 7f, 19.5f);
    }

    private void drawNext() {
        fill();
        polygon(5f, 5f, 15f, 12f, 5f, 19f);
        stroke(2.4f);
        line(18.5f, 5.5f, 18.5f, 18.5f);
    }

    private void drawPrevious() {
        fill();
        polygon(19f, 5f, 9f, 12f, 19f, 19f);
        stroke(2.4f);
        line(5.5f, 5.5f, 5.5f, 18.5f);
    }

    private void drawShuffle() {
        stroke(2f);
        polyline(3f, 7f, 7f, 7f, 15f, 17f, 20f, 17f);
        polyline(3f, 17f, 7f, 17f, 15f, 7f, 20f, 7f);
        polyline(17.5f, 4.5f, 20f, 7f, 17.5f, 9.5f);
        polyline(17.5f, 14.5f, 20f, 17f, 17.5f, 19.5f);
    }

    private void drawRewind() {
        stroke(2f);
        arc(4f, 5f, 20f, 21f, -80f, -280f);
        polyline(13.5f, 2f, 10f, 5.2f, 13.5f, 8.2f);
    }

    private void drawForward() {
        stroke(2f);
        arc(4f, 5f, 20f, 21f, -100f, 280f);
        polyline(10.5f, 2f, 14f, 5.2f, 10.5f, 8.2f);
    }

    private void drawTimer() {
        stroke(2f);
        circle(12f, 13.5f, 7.5f);
        line(12f, 13.5f, 12f, 9.5f);
        line(12f, 13.5f, 15f, 15f);
        line(9.5f, 3f, 14.5f, 3f);
        line(12f, 3f, 12f, 6f);
    }

    private void drawAlbum() {
        stroke(2f);
        circle(12f, 12f, 9f);
        circle(12f, 12f, 2.5f);
        stroke(1.2f);
        arc(6f, 6f, 18f, 18f, 200f, 60f);
    }

    private void drawSong() {
        stroke(2f);
        line(15f, 17f, 15f, 4f);
        polyline(15f, 4f, 20f, 6f);
        fill();
        canvas.drawOval(8.5f, 14f, 15.5f, 20.5f, paint);
    }

    private void drawPlaylist() {
        stroke(2f);
        line(3f, 6f, 15f, 6f);
        line(3f, 11f, 15f, 11f);
        line(3f, 16f, 10f, 16f);
        line(18f, 8f, 18f, 18f);
        fill();
        circle(16f, 18f, 2.4f);
    }

    private void drawLyrics() {
        stroke(2f);
        line(4f, 6f, 16f, 6f);
        line(4f, 11f, 20f, 11f);
        line(4f, 16f, 12f, 16f);
        fill();
        circle(17.5f, 17f, 2.2f);
        stroke(1.8f);
        line(19.6f, 17f, 19.6f, 13f);
    }

    private void drawLibrary() {
        stroke(2f);
        line(4.5f, 4f, 4.5f, 20f);
        line(9.5f, 4f, 9.5f, 20f);
        polygon(14f, 5f, 20f, 8f, 20f, 20f, 14f, 20f);
    }

    private void drawHeart() {
        stroke(2f);
        path.reset();
        path.moveTo(12f, 20f);
        path.cubicTo(3f, 14f, 2.5f, 8f, 6.5f, 5.5f);
        path.cubicTo(9f, 4f, 11f, 5.5f, 12f, 7.5f);
        path.cubicTo(13f, 5.5f, 15f, 4f, 17.5f, 5.5f);
        path.cubicTo(21.5f, 8f, 21f, 14f, 12f, 20f);
        path.close();
        canvas.drawPath(path, paint);
    }

    private void drawVideo() {
        stroke(2f);
        box(3f, 5f, 21f, 19f, 2.5f);
        fill();
        polygon(10f, 8.8f, 15.5f, 12f, 10f, 15.2f);
    }

    private void drawMic() {
        stroke(2f);
        box(9f, 3f, 15f, 14f, 3f);
        arc(5.5f, 5f, 18.5f, 17.5f, 0f, 180f);
        line(12f, 17.5f, 12f, 21f);
        line(8.5f, 21f, 15.5f, 21f);
    }

    // ---- Devices and connections ----

    private void drawHeadphones() {
        stroke(2f);
        arc(4f, 4f, 20f, 20f, 180f, 180f);
        line(4f, 12f, 4f, 16f);
        line(20f, 12f, 20f, 16f);
        fill();
        box(3f, 13f, 8f, 20.5f, 2f);
        box(16f, 13f, 21f, 20.5f, 2f);
    }

    /** A loudspeaker box. */
    private void drawSpeaker() {
        stroke(2f);
        box(6f, 2.5f, 18f, 21.5f, 2.5f);
        circle(12f, 14.5f, 3.2f);
        fill();
        circle(12f, 7f, 1.2f);
    }

    private void drawBluetooth() {
        stroke(2f);
        polyline(7f, 7.5f, 16.5f, 16f, 12f, 20.5f, 12f, 3.5f, 16.5f, 8f, 7f, 16.5f);
    }

    private void drawCar() {
        stroke(2f);
        polyline(4f, 13f, 6f, 7.5f, 18f, 7.5f, 20f, 13f);
        box(3f, 12.5f, 21f, 18f, 2.5f);
        line(5.5f, 18f, 5.5f, 20.5f);
        line(18.5f, 18f, 18.5f, 20.5f);
        fill();
        circle(7.5f, 15.2f, 1.3f);
        circle(16.5f, 15.2f, 1.3f);
    }

    private void drawUsb() {
        stroke(2f);
        line(12f, 3f, 12f, 20f);
        polyline(9.5f, 5.5f, 12f, 3f, 14.5f, 5.5f);
        polyline(12f, 15f, 7f, 11.5f, 7f, 9f);
        polyline(12f, 12.5f, 17f, 9.5f, 17f, 7.5f);
        fill();
        circle(12f, 20f, 1.8f);
        circle(7f, 8.2f, 1.5f);
        canvas.drawRect(15.6f, 5.4f, 18.4f, 8.2f, paint);
    }

    private void drawDevice() {
        stroke(2f);
        box(3f, 6f, 21f, 18f, 2.5f);
        circle(8f, 12f, 2.5f);
        line(13f, 10f, 18f, 10f);
        line(13f, 14f, 18f, 14f);
    }

    private void drawVibrate() {
        stroke(2f);
        box(7.5f, 4f, 16.5f, 20f, 2f);
        line(4f, 8f, 4f, 16f);
        line(20f, 8f, 20f, 16f);
        line(1f, 10.5f, 1f, 13.5f);
        line(23f, 10.5f, 23f, 13.5f);
    }

    private void drawWifi() {
        stroke(2f);
        arc(1.5f, 5f, 22.5f, 26f, 228f, 84f);
        arc(5.5f, 10f, 18.5f, 23f, 228f, 84f);
        fill();
        circle(12f, 18.5f, 1.9f);
    }

    private void drawCell() {
        stroke(2.6f);
        line(5f, 19f, 5f, 16f);
        line(9.7f, 19f, 9.7f, 13f);
        line(14.3f, 19f, 14.3f, 9.5f);
        line(19f, 19f, 19f, 5f);
    }

    private void drawCloud() {
        stroke(2f);
        path.reset();
        path.moveTo(7f, 18.5f);
        path.cubicTo(1.5f, 18.5f, 1.5f, 11f, 7f, 11f);
        path.cubicTo(7.5f, 4.5f, 16.5f, 4.5f, 17.5f, 10.5f);
        path.cubicTo(23f, 10.5f, 23f, 18.5f, 17.5f, 18.5f);
        path.close();
        canvas.drawPath(path, paint);
    }

    private void drawDownload() {
        stroke(2f);
        line(12f, 3.5f, 12f, 15f);
        polyline(7.5f, 10.5f, 12f, 15f, 16.5f, 10.5f);
        polyline(4f, 16f, 4f, 20f, 20f, 20f, 20f, 16f);
    }

    private void drawUpload() {
        stroke(2f);
        line(12f, 15f, 12f, 3.5f);
        polyline(7.5f, 8f, 12f, 3.5f, 16.5f, 8f);
        polyline(4f, 16f, 4f, 20f, 20f, 20f, 20f, 16f);
    }

    // ---- Arrows and signs ----

    private void drawChevron() {
        stroke(2f);
        polyline(9f, 5f, 16f, 12f, 9f, 19f);
    }

    private void drawUp() {
        stroke(2f);
        polyline(5f, 15f, 12f, 8f, 19f, 15f);
    }

    private void drawDown() {
        stroke(2f);
        polyline(5f, 9f, 12f, 16f, 19f, 9f);
    }

    private void drawLeft() {
        stroke(2f);
        line(20f, 12f, 4.5f, 12f);
        polyline(10f, 6f, 4f, 12f, 10f, 18f);
    }

    private void drawRight() {
        stroke(2f);
        line(4f, 12f, 19.5f, 12f);
        polyline(14f, 6f, 20f, 12f, 14f, 18f);
    }

    private void drawSwipe() {
        stroke(2f);
        line(3f, 12f, 21f, 12f);
        polyline(7f, 8f, 3f, 12f, 7f, 16f);
        polyline(17f, 8f, 21f, 12f, 17f, 16f);
        fill();
        circle(12f, 12f, 2.6f);
    }

    private void drawPlus() {
        stroke(2f);
        line(12f, 5f, 12f, 19f);
        line(5f, 12f, 19f, 12f);
    }

    private void drawMinus() {
        stroke(2f);
        line(5f, 12f, 19f, 12f);
    }

    private void drawCheck() {
        stroke(2.4f);
        polyline(5f, 12.5f, 10f, 17.5f, 19.5f, 7f);
    }

    private void drawClose() {
        stroke(2f);
        line(6f, 6f, 18f, 18f);
        line(18f, 6f, 6f, 18f);
    }

    private void drawBlock() {
        stroke(2f);
        circle(12f, 12f, 9f);
        line(5.8f, 5.8f, 18.2f, 18.2f);
    }

    private void drawInfo() {
        stroke(2f);
        circle(12f, 12f, 9f);
        line(12f, 11f, 12f, 16.5f);
        fill();
        circle(12f, 7.6f, 1.3f);
    }

    private void drawTap() {
        stroke(2f);
        circle(12f, 12f, 3.5f);
        stroke(1.6f);
        arc(4f, 4f, 20f, 20f, 200f, 50f);
        arc(4f, 4f, 20f, 20f, 290f, 50f);
        arc(4f, 4f, 20f, 20f, 20f, 50f);
        arc(4f, 4f, 20f, 20f, 110f, 50f);
    }

    private void drawHold() {
        stroke(2f);
        circle(12f, 12f, 8.5f);
        fill();
        circle(12f, 12f, 4f);
    }

    // ---- Objects ----

    private void drawHome() {
        stroke(2f);
        box(3.5f, 3.5f, 10.5f, 10.5f, 1.6f);
        box(13.5f, 3.5f, 20.5f, 10.5f, 1.6f);
        line(3.5f, 14.5f, 20.5f, 14.5f);
        line(3.5f, 19.5f, 15f, 19.5f);
    }

    private void drawGrid() {
        stroke(2f);
        box(3.5f, 3.5f, 10.5f, 10.5f, 1.6f);
        box(13.5f, 3.5f, 20.5f, 10.5f, 1.6f);
        box(3.5f, 13.5f, 10.5f, 20.5f, 1.6f);
        box(13.5f, 13.5f, 20.5f, 20.5f, 1.6f);
    }

    private void drawTabs() {
        stroke(2f);
        box(3f, 4f, 21f, 20f, 2.5f);
        line(3f, 15f, 21f, 15f);
        fill();
        circle(7.5f, 17.5f, 1.2f);
        circle(12f, 17.5f, 1.2f);
        circle(16.5f, 17.5f, 1.2f);
    }

    /** Two cards of different height, one above the other. */
    private void drawCards() {
        stroke(2f);
        box(4f, 3.5f, 20f, 9.5f, 2f);
        box(4f, 12f, 20f, 20.5f, 2f);
        line(7.5f, 16.3f, 13f, 16.3f);
    }

    /**
     * A screen whose top edge glows: the outline of a phone screen, a soft band of light across its
     * top and a small sun above it.
     */
    private void drawGlow() {
        stroke(2f);
        box(4.5f, 6.5f, 19.5f, 21.5f, 2.6f);
        fill();
        paint.setAlpha(alpha * 110 / 255);
        box(6f, 8f, 18f, 13f, 1.4f);
        paint.setAlpha(alpha);
        circle(12f, 3.6f, 1.7f);
        stroke(1.4f);
        line(7.5f, 3.6f, 9f, 3.6f);
        line(15f, 3.6f, 16.5f, 3.6f);
    }

    /** A crescent with a small star. */
    private void drawMoon() {
        fill();
        path.reset();
        path.addCircle(12f, 12f, 8.5f, Path.Direction.CW);
        Path bite = new Path();
        bite.addCircle(16.5f, 8f, 7f, Path.Direction.CW);
        path.op(bite, Path.Op.DIFFERENCE);
        canvas.drawPath(path, paint);
        stroke(1.4f);
        line(19f, 15f, 19f, 18f);
        line(17.5f, 16.5f, 20.5f, 16.5f);
    }

    /** A star with four points. */
    private void drawSpark() {
        fill();
        polygon(
                12f, 2.5f, 14f, 10f, 21.5f, 12f, 14f, 14f, 12f, 21.5f, 10f, 14f, 2.5f, 12f, 10f,
                10f);
    }

    private void drawStar() {
        stroke(2f);
        polygon(
                12f, 3f, 14.7f, 9f, 21f, 9.6f, 16.2f, 13.9f, 17.7f, 20.3f, 12f, 16.9f, 6.3f, 20.3f,
                7.8f, 13.9f, 3f, 9.6f, 9.3f, 9f);
    }

    private void drawGear() {
        stroke(2f);
        circle(12f, 12f, 3.2f);
        circle(12f, 12f, 7f);
        for (int tooth = 0; tooth < 8; tooth++) {
            double angle = tooth * Math.PI / 4;
            float across = (float) Math.cos(angle);
            float down = (float) Math.sin(angle);
            line(12f + across * 7f, 12f + down * 7f, 12f + across * 9.6f, 12f + down * 9.6f);
        }
    }

    private void drawBell() {
        stroke(2f);
        path.reset();
        path.moveTo(5f, 17f);
        path.cubicTo(7f, 15f, 6f, 5f, 12f, 5f);
        path.cubicTo(18f, 5f, 17f, 15f, 19f, 17f);
        path.close();
        canvas.drawPath(path, paint);
        line(10.5f, 20.5f, 13.5f, 20.5f);
        line(12f, 3f, 12f, 5f);
    }

    private void drawEye() {
        stroke(2f);
        path.reset();
        path.moveTo(2.5f, 12f);
        path.quadTo(12f, 2f, 21.5f, 12f);
        path.quadTo(12f, 22f, 2.5f, 12f);
        canvas.drawPath(path, paint);
        circle(12f, 12f, 3f);
    }

    private void drawEyeOff() {
        drawEye();
        line(4f, 4f, 20f, 20f);
    }

    private void drawTrash() {
        stroke(2f);
        line(4f, 6.5f, 20f, 6.5f);
        polyline(9f, 6.5f, 9.5f, 3.5f, 14.5f, 3.5f, 15f, 6.5f);
        polyline(6f, 6.5f, 7f, 20.5f, 17f, 20.5f, 18f, 6.5f);
        line(10f, 10f, 10f, 17f);
        line(14f, 10f, 14f, 17f);
    }

    private void drawSave() {
        stroke(2f);
        polygon(5f, 4f, 16f, 4f, 20f, 8f, 20f, 20f, 5f, 20f);
        box(8f, 13f, 16f, 20f, 1f);
        line(8f, 4f, 8f, 8f);
        line(8f, 8f, 14f, 8f);
    }

    private void drawCopy() {
        stroke(2f);
        box(8f, 8f, 20f, 21f, 2f);
        polyline(5f, 16f, 4f, 16f, 4f, 3.5f, 15f, 3.5f, 15f, 4.5f);
    }

    private void drawPaste() {
        stroke(2f);
        box(5f, 5f, 19f, 21f, 2f);
        box(9f, 3f, 15f, 7f, 1.2f);
        line(8.5f, 12f, 15.5f, 12f);
        line(8.5f, 16f, 13f, 16f);
    }

    /** A pair of scissors. */
    private void drawCut() {
        stroke(2f);
        circle(6.5f, 7f, 2.8f);
        circle(6.5f, 17f, 2.8f);
        line(8.8f, 8.6f, 20f, 17.5f);
        line(8.8f, 15.4f, 20f, 6.5f);
    }

    private void drawShare() {
        stroke(2f);
        line(8.6f, 10.8f, 15.4f, 7.2f);
        line(8.6f, 13.2f, 15.4f, 16.8f);
        fill();
        circle(6.5f, 12f, 2.6f);
        circle(17.5f, 6f, 2.6f);
        circle(17.5f, 18f, 2.6f);
    }

    private void drawSearch() {
        stroke(2f);
        circle(10.5f, 10.5f, 6.5f);
        line(15.5f, 15.5f, 20.5f, 20.5f);
    }

    private void drawHistory() {
        stroke(2f);
        arc(4f, 4f, 20f, 20f, -150f, 310f);
        polyline(2.5f, 6f, 5f, 9.5f, 8.5f, 7.5f);
        polyline(12f, 8f, 12f, 12.5f, 15f, 14.5f);
    }

    private void drawReset() {
        stroke(2f);
        arc(4f, 4f, 20f, 20f, -60f, 300f);
        polyline(15.5f, 3.5f, 16.2f, 6.2f, 13.4f, 7.2f);
    }

    private void drawFlag() {
        stroke(2f);
        line(6f, 3.5f, 6f, 21f);
        polygon(6f, 4.5f, 19f, 4.5f, 15.5f, 9f, 19f, 13.5f, 6f, 13.5f);
    }

    private void drawTextSize() {
        stroke(2f);
        polyline(3f, 19f, 8.5f, 5f, 14f, 19f);
        line(5f, 14.5f, 12f, 14.5f);
        stroke(1.8f);
        polyline(15f, 19f, 18f, 11.5f, 21f, 19f);
        line(16.1f, 16.5f, 19.9f, 16.5f);
    }

    /** A globe. */
    private void drawAll() {
        stroke(2f);
        circle(12f, 12f, 9f);
        line(3f, 12f, 21f, 12f);
        canvas.drawOval(8f, 3f, 16f, 21f, paint);
    }

    /**
     * The shape of a fade: the loudness of the song that ends and, in the accent colour, of the one
     * that begins.
     */
    static final class Curve extends Drawable {
        private static final int STEPS = 40;

        private final int mode;
        private final int color;
        private final int accent;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Curve(int mode, int color, int accent) {
            this.mode = mode;
            this.color = color;
            this.accent = accent;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            paint.setStrokeWidth(Math.max(2f, getBounds().height() / 22f));
            paint.setColor(color);
            canvas.drawPath(fade(false), paint);
            paint.setColor(accent);
            canvas.drawPath(fade(true), paint);
        }

        /** The line of the song that begins ([rising]) or of the one that ends. */
        private Path fade(boolean rising) {
            Rect area = getBounds();
            float pad = area.height() * 0.12f;
            float left = area.left + pad;
            float right = area.right - pad;
            float top = area.top + pad;
            float bottom = area.bottom - pad;
            Path line = new Path();
            for (int i = 0; i <= STEPS; i++) {
                float part = i / (float) STEPS;
                float loudness = SoundFx.curve(mode, part, rising);
                float x = left + (right - left) * part;
                float y = bottom - (bottom - top) * loudness;
                if (i == 0) {
                    line.moveTo(x, y);
                } else {
                    line.lineTo(x, y);
                }
            }
            return line;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
