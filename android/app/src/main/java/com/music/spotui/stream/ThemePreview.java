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
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.function.IntConsumer;

/** Framework component for theme preview. */
public final class ThemePreview extends View {
    private static final String[] PAGES = {"Home", "Now playing", "Library"};
    private static final int[] ART = {0xff7c5cff, 0xffff8a5c, 0xff2fb6a3, 0xffe0b640, 0xffd14f8a, 0xff4f86e0, 0xff8fd16a, 0xffb46be0};
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint type = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path clip = new Path();
    private final Path icon = new Path();
    private final ArrayList<float[]> hits = new ArrayList<>();
    private final Typeface regular, bold;
    private final boolean captions;
    private final float density;
    private int[] colors;
    private int focus = -1;
    private int caption;
    private IntConsumer pick;
    private float ox, oy, s, downX, downY;
    private int page;
    private long focused;

    public ThemePreview(Context context, int[] colors, boolean captions, int caption, Typeface regular, Typeface bold) {
        super(context);
        this.colors = colors; this.captions = captions; this.caption = caption; this.regular = regular; this.bold = bold;
        density = context.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setColors(int[] colors) { this.colors = colors; invalidate(); }
    public void setFocus(int role) { focused = SystemClock.uptimeMillis(); focus = role; invalidate(); }
    public void setOnPick(IntConsumer pick) { this.pick = pick; setClickable(pick != null); }

    public static int dim(int c) {
        int red = (c >> 16) & 255, green = (c >> 8) & 255, blue = c & 255, gray = (red * 3 + green * 6 + blue) / 10;
        red = Math.round(((red + gray) / 2f) * 0.32f + 6); green = Math.round(((green + gray) / 2f) * 0.32f + 6); blue = Math.round(((blue + gray) / 2f) * 0.32f + 6);
        return 0xff000000 | red << 16 | green << 8 | blue;
    }

    private int c(int role) { int v = colors[role]; return focus < 0 || role == focus ? v : dim(v); }
    private int art(int i) { int v = ART[i % ART.length]; return focus < 0 ? v : dim(v); }

    private void hit(int role, float l, float t, float right, float b) { hits.add(new float[]{ox + Math.min(l, right) * s, oy + Math.min(t, b) * s, ox + Math.max(l, right) * s, oy + Math.max(t, b) * s, role, page}); }
    private void box(Canvas k, int role, float l, float t, float right, float b, float radius) { fill.setShader(null); fill.setColor(c(role)); r.set(l, t, right, b); k.drawRoundRect(r, radius, radius, fill); hit(role, l, t, right, b); }
    private void bar(Canvas k, int role, float l, float t, float w, float h) { box(k, role, l, t, l + w, t + h, h / 2); }
    private void dot(Canvas k, int role, float x, float y, float radius) { fill.setShader(null); fill.setColor(c(role)); k.drawCircle(x, y, radius, fill); hit(role, x - radius, y - radius, x + radius, y + radius); }
    private void cover(Canvas k, int i, float l, float t, float size, float radius) {
        fill.setShader(new LinearGradient(l, t, l + size, t + size, art(i), art(i + 3), Shader.TileMode.CLAMP));
        r.set(l, t, l + size, t + size); k.drawRoundRect(r, radius, radius, fill); fill.setShader(null);
    }
    private float label(Canvas k, int role, String text, float x, float y, float size, boolean heavy) {
        type.setTypeface(heavy ? bold : regular); type.setTextSize(size); type.setColor(c(role));
        float w = type.measureText(text); k.drawText(text, x, y, type); hit(role, x, y - size * 0.8f, x + w, y + size * 0.25f); return w;
    }
    private float measure(String text, float size, boolean heavy) { type.setTypeface(heavy ? bold : regular); type.setTextSize(size); return type.measureText(text); }
    private void stroke(Canvas k, int role, float width) { line.setPathEffect(null); line.setColor(c(role)); line.setStrokeWidth(width); k.drawPath(icon, line); }
    private void heart(Canvas k, int role, float x, float y, float size) {
        float h = size / 2; icon.reset(); icon.moveTo(x, y + h * 0.9f);
        icon.cubicTo(x - h * 1.6f, y - h * 0.2f, x - h * 0.7f, y - h * 1.4f, x, y - h * 0.45f);
        icon.cubicTo(x + h * 0.7f, y - h * 1.4f, x + h * 1.6f, y - h * 0.2f, x, y + h * 0.9f); icon.close();
        fill.setShader(null); fill.setColor(c(role)); k.drawPath(icon, fill); hit(role, x - h, y - h, x + h, y + h);
    }
    private void play(Canvas k, int role, float x, float y, float size) {
        float h = size / 2; icon.reset(); icon.moveTo(x - h * 0.7f, y - h); icon.lineTo(x + h, y); icon.lineTo(x - h * 0.7f, y + h); icon.close();
        fill.setShader(null); fill.setColor(c(role)); k.drawPath(icon, fill); hit(role, x - h, y - h, x + h, y + h);
    }
    private void chip(Canvas k, int back, int text, String label, float x, float y, boolean outlined) {
        float w = measure(label, 4.8f, false) + 8;
        box(k, back, x, y, x + w, y + 9, 4.5f);
        if (outlined) { line.setPathEffect(null); line.setColor(c(7)); line.setStrokeWidth(0.6f); r.set(x, y, x + w, y + 9); k.drawRoundRect(r, 4.5f, 4.5f, line); }
        label(k, text, label, x + 4, y + 6.3f, 4.8f, false);
    }
    private float chipWidth(String label) { return measure(label, 4.8f, false) + 8; }

    private void nav(Canvas k, int selected) {
        box(k, 7, 0, 187, 100, 187.5f, 0);
        String[] names = {"Home", "Search", "Library"};
        for (int i = 0; i < 3; i++) {
            float x = 17 + i * 33; int role = i == selected ? 4 : 5; icon.reset();
            if (i == 0) { icon.moveTo(x - 3.5f, 194.5f); icon.lineTo(x, 191.2f); icon.lineTo(x + 3.5f, 194.5f); icon.lineTo(x + 3.5f, 198.5f); icon.lineTo(x - 3.5f, 198.5f); icon.close(); }
            else if (i == 1) { icon.addCircle(x - 0.6f, 194.4f, 2.8f, Path.Direction.CW); icon.moveTo(x + 1.5f, 196.5f); icon.lineTo(x + 3.6f, 198.6f); }
            else { icon.moveTo(x - 3, 191.5f); icon.lineTo(x - 3, 198.5f); icon.moveTo(x, 191.5f); icon.lineTo(x, 198.5f); icon.moveTo(x + 2.2f, 191.8f); icon.lineTo(x + 3.8f, 198.4f); }
            stroke(k, role, 1.1f); hit(role, x - 4, 190.5f, x + 4, 199);
            float w = measure(names[i], 4, i == selected);
            label(k, role, names[i], x - w / 2, 205, 4, i == selected);
        }
    }

    private void home(Canvas k) {
        label(k, 4, "Good evening", 7, 25, 9, true);
        float x = 7; String[] chips = {"All", "Music", "Podcasts"};
        for (int i = 0; i < 3; i++) { chip(k, i == 0 ? 6 : 3, i == 0 ? 0 : 5, chips[i], x, 30, false); x += chipWidth(chips[i]) + 3; }
        for (int i = 0; i < 6; i++) {
            float l = 7 + (i % 2) * 44.5f, t = 45 + (i / 2) * 16f;
            box(k, 2, l, t, l + 41.5f, t + 13, 2.5f); cover(k, i, l, t, 13, 2.5f); bar(k, 4, l + 16, t + 5, i % 3 == 0 ? 19 : 14, 2.8f);
        }
        label(k, 4, "Made for you", 7, 103, 7.5f, true);
        cover(k, 6, 7, 108, 41.5f, 3); cover(k, 5, 51.5f, 108, 41.5f, 3);
        bar(k, 4, 7, 153, 30, 3); bar(k, 5, 7, 159, 22, 2.5f); bar(k, 4, 51.5f, 153, 27, 3); bar(k, 5, 51.5f, 159, 24, 2.5f);
        box(k, 1, 4, 165, 96, 183, 4); cover(k, 2, 6.5f, 167.5f, 12, 2);
        bar(k, 4, 22, 170, 30, 2.8f); bar(k, 5, 22, 175.5f, 20, 2.4f);
        heart(k, 8, 79, 174, 6); play(k, 4, 89.5f, 174, 6);
        box(k, 7, 6.5f, 181, 93.5f, 181.9f, 0.45f); box(k, 6, 6.5f, 181, 40, 181.9f, 0.45f);
        nav(k, 0);
    }

    private void player(Canvas k) {
        box(k, 1, 0, 0, 100, 210, 0);
        label(k, 4, "9:41", 7, 9.5f, 5, true);
        icon.reset(); icon.moveTo(7.5f, 17.5f); icon.lineTo(10.5f, 20.5f); icon.lineTo(13.5f, 17.5f); stroke(k, 4, 1.2f); hit(4, 6, 16, 15, 22);
        bar(k, 5, 32, 15.5f, 36, 2.3f); bar(k, 4, 37, 20.5f, 26, 2.6f);
        for (int i = 0; i < 3; i++) dot(k, 4, 86 + i * 3, 19, 0.9f);
        cover(k, 0, 12, 29, 76, 4);
        label(k, 4, "Midnight drive", 12, 117, 8, true); label(k, 5, "Night Signals", 12, 125, 6, false); heart(k, 8, 86, 115, 7);
        box(k, 7, 12, 132, 88, 133.6f, 0.8f); box(k, 6, 12, 132, 40, 133.6f, 0.8f); dot(k, 4, 40, 132.8f, 2.3f);
        label(k, 5, "1:24", 12, 140.5f, 4, false); label(k, 5, "3:51", 81, 140.5f, 4, false);
        icon.reset(); icon.moveTo(9, 151); icon.lineTo(12, 151); icon.lineTo(17, 157); icon.lineTo(20, 157); icon.moveTo(9, 157); icon.lineTo(12, 157); icon.lineTo(17, 151); icon.lineTo(20, 151); stroke(k, 6, 1.1f); hit(6, 8, 149, 21, 159);
        play(k, 4, 29.5f, 154, -7); box(k, 4, 25, 150.5f, 26.4f, 157.5f, 0.7f);
        dot(k, 4, 50, 154, 9); play(k, 1, 51, 154, 8);
        play(k, 4, 70.5f, 154, 7); box(k, 4, 74, 150.5f, 75.4f, 157.5f, 0.7f);
        icon.reset(); r.set(83, 150.5f, 93, 157.5f); icon.addRoundRect(r, 2.5f, 2.5f, Path.Direction.CW); stroke(k, 5, 1.1f); hit(5, 82, 149, 94, 159);
        box(k, 2, 8, 171, 92, 206, 5);
        label(k, 4, "Lyrics", 13, 180.5f, 5.5f, true);
        bar(k, 4, 13, 185.5f, 66, 3); bar(k, 4, 13, 191.5f, 57, 3); bar(k, 5, 13, 197.5f, 47, 3);
    }

    private void library(Canvas k) {
        dot(k, 6, 11.5f, 21.5f, 4.6f);
        float w = measure("S", 5, true); label(k, 0, "S", 11.5f - w / 2, 23.3f, 5, true);
        label(k, 4, "Your Library", 19.5f, 24.5f, 8, true);
        icon.reset(); icon.moveTo(86, 21); icon.lineTo(93, 21); icon.moveTo(89.5f, 17.5f); icon.lineTo(89.5f, 24.5f); stroke(k, 4, 1.2f); hit(4, 85, 16.5f, 94, 25.5f);
        float x = 7; String[] chips = {"Playlists", "Artists", "Albums"};
        for (String name : chips) { chip(k, 3, 4, name, x, 30, true); x += chipWidth(name) + 3; }
        box(k, 3, 7, 44, 93, 54, 5);
        icon.reset(); icon.addCircle(12.5f, 48.6f, 1.9f, Path.Direction.CW); icon.moveTo(13.9f, 50); icon.lineTo(15.4f, 51.5f); stroke(k, 9, 0.8f);
        label(k, 9, "Search in Your Library", 18, 50.8f, 4.6f, false);
        for (int i = 0; i < 5; i++) {
            float t = 60 + i * 18;
            if (i == 0) { box(k, 8, 7, t, 20, t + 13, 2); heart(k, 4, 13.5f, t + 6.8f, 5.5f); }
            else cover(k, i + 1, 7, t, 13, 2);
            if (i == 0) { label(k, 4, "Liked Songs", 24, t + 5.5f, 5.3f, true); label(k, 5, "Playlist · 248 songs", 24, t + 11.2f, 4.2f, false); }
            else if (i == 1) { label(k, 8, "Night Signals", 24, t + 5.5f, 5.3f, true); label(k, 5, "Artist", 24, t + 11.2f, 4.2f, false); for (int b = 0; b < 3; b++) box(k, 8, 85 + b * 2.6f, t + 7 - (b == 1 ? 4 : 2), 86.6f + b * 2.6f, t + 9, 0.6f); }
            else { bar(k, 4, 24, t + 3, 34 - i * 3, 2.8f); bar(k, 5, 24, t + 8.5f, 20, 2.3f); }
        }
        box(k, 7, 7, 151, 93, 151.5f, 0);
        box(k, 2, 7, 156, 93, 181, 5);
        label(k, 4, "Themes", 13, 166, 5.5f, true); label(k, 9, "Make Spotishit yours", 13, 174, 4.4f, false);
        box(k, 6, 73, 164, 87, 171.5f, 3.75f); dot(k, 0, 83.3f, 167.75f, 2.7f);
        nav(k, 2);
    }

    protected void onDraw(Canvas canvas) {
        if (colors == null) return;
        hits.clear();
        float d = density, gap = (captions ? 10 : 5) * d, capH = captions ? 18 * d : 0;
        float w = getWidth(), h = getHeight() - capH;
        float pw = Math.min((w - 2 * gap) / 3f, h / 2.1f); if (pw <= 0) return;
        float ph = pw * 2.1f, x0 = (w - (pw * 3 + gap * 2)) / 2f, y0 = (h - ph) / 2f;
        for (page = 0; page < 3; page++) {
            ox = x0 + page * (pw + gap); oy = y0; s = pw / 100f;
            canvas.save(); canvas.translate(ox, oy); canvas.scale(s, s);
            clip.reset(); r.set(0, 0, 100, 210); clip.addRoundRect(r, 11, 11, Path.Direction.CW); canvas.clipPath(clip);
            box(canvas, 0, 0, 0, 100, 210, 0);
            if (page == 0) { label(canvas, 4, "9:41", 7, 9.5f, 5, true); home(canvas); }
            else if (page == 1) player(canvas);
            else { label(canvas, 4, "9:41", 7, 9.5f, 5, true); library(canvas); }
            canvas.restore();
            line.setPathEffect(null); line.setStrokeWidth(Math.max(1, d * 0.8f)); line.setColor(0x33ffffff);
            canvas.drawRoundRect(ox, oy, ox + pw, oy + ph, 11 * s, 11 * s, line);
            if (captions) {
                type.setTypeface(regular); type.setTextSize(11 * d); type.setColor(caption);
                float cw = type.measureText(PAGES[page]); canvas.drawText(PAGES[page], ox + (pw - cw) / 2, y0 + ph + 14 * d, type);
            }
        }
        if (focus >= 0) {
            float phase = (SystemClock.uptimeMillis() / 25f) % (8 * d);
            for (float[] hit : hits) {
                if ((int) hit[4] != focus) continue;
                boolean whole = hit[2] - hit[0] >= pw * 0.98f && hit[3] - hit[1] >= ph * 0.9f;
                float inset = whole ? 1.5f * d : -1.5f * d, radius = whole ? 11 * s : 2.5f * d;
                line.setPathEffect(null); line.setStrokeWidth(3 * d); line.setColor(0x99000000);
                canvas.drawRoundRect(hit[0] + inset, hit[1] + inset, hit[2] - inset, hit[3] - inset, radius, radius, line);
                line.setPathEffect(new DashPathEffect(new float[]{4 * d, 4 * d}, phase)); line.setStrokeWidth(1.4f * d); line.setColor(0xffffffff);
                canvas.drawRoundRect(hit[0] + inset, hit[1] + inset, hit[2] - inset, hit[3] - inset, radius, radius, line);
            }
            line.setPathEffect(null);
            if (isAttachedToWindow() && SystemClock.uptimeMillis() - focused < 3000) postInvalidateDelayed(40);
        }
    }

    public boolean onTouchEvent(MotionEvent event) {
        if (pick == null) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) { downX = event.getX(); downY = event.getY(); return true; }
        if (action == MotionEvent.ACTION_UP) {
            float slop = 10 * density;
            if (Math.abs(event.getX() - downX) > slop || Math.abs(event.getY() - downY) > slop) return true;
            float pad = 3 * density, bestArea = Float.MAX_VALUE; int best = -1;
            for (int i = hits.size() - 1; i >= 0; i--) {
                float[] hit = hits.get(i);
                if (event.getX() < hit[0] - pad || event.getX() > hit[2] + pad || event.getY() < hit[1] - pad || event.getY() > hit[3] + pad) continue;
                float area = (hit[2] - hit[0]) * (hit[3] - hit[1]);
                if (area < bestArea) { bestArea = area; best = (int) hit[4]; }
            }
            if (best >= 0) { performClick(); pick.accept(best); }
            return true;
        }
        return true;
    }

    public boolean performClick() { super.performClick(); return true; }
}
