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
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/** Framework component for look preview. */
public final class LookPreview extends View {
    static final float W = 360f;
    static final int[][] ART = {
        {0xffff3d6e, 0xff7b2ff7}, {0xff00d2ff, 0xff3a47d5}, {0xfff7971e, 0xffffd200}, {0xff11998e, 0xff38ef7d},
        {0xfffc466b, 0xff3f5efb}, {0xffee0979, 0xffff6a00}, {0xff8e2de2, 0xff4a00e0}, {0xff00b09b, 0xff96c93d},
        {0xffff5f6d, 0xffffc371}, {0xff4776e6, 0xff8e54e9}
    };
    static final String[] TILES = {"Liked Songs", "Night Drive", "Daily Mix 1", "Chill Vibes", "Lo-fi Beats", "On Repeat"};
    static final String[] CARDS = {"Daily Mix", "Discover Weekly", "Release Radar"};
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final LookGlass.Scene scene = new LookGlass.Scene();
    private final LookGlass.Slot nav = new LookGlass.Slot(), orb = new LookGlass.Slot(), mini = new LookGlass.Slot();
    private final LookGlass.Bar bar = new LookGlass.Bar();
    private final LookGlass.Motion motion = new LookGlass.Motion();
    private RenderNode content;
    private Looks.Look look;
    private int[] colors;
    private final boolean animated;
    private final Typeface baseRegular, baseBold;
    private Typeface regular, bold;
    private int fontFor = -1;
    private final float aspect;
    private long started = SystemClock.uptimeMillis(), lastFrame;
    private int shown = 0;
    private float frozenScroll = 0;

    public LookPreview(Context context, Looks.Look look, int[] colors, boolean animated, float aspect, Typeface regular, Typeface bold) {
        super(context);
        this.look = Looks.sane(look); this.colors = colors; this.animated = animated; this.aspect = aspect;
        this.baseRegular = regular; this.baseBold = bold;
        line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        motion.mode = this.look.i(Looks.MOTION); motion.to(0);
    }

    public void setLook(Looks.Look look, int[] colors) {
        this.look = Looks.sane(look); this.colors = colors;
        motion.mode = look.i(Looks.MOTION);
        nav.key = null; orb.key = null; mini.key = null;
        invalidate();
    }

    public void select(int index) { motion.mode = look.i(Looks.MOTION); motion.to(index); shown = index; lastFrame = 0; invalidate(); }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        setMeasuredDimension(width, Math.round(width * aspect));
    }

    private void fonts() {
        int f = look.i(Looks.FONT);
        if (f == fontFor) return;
        fontFor = f;
        Typeface t = f == 0 ? null : LookUi.typeface(getContext(), f);
        if (t == null) { regular = baseRegular; bold = baseBold; }
        else if (Build.VERSION.SDK_INT >= 28) { regular = Typeface.create(t, 400, false); bold = Typeface.create(t, 700, false); }
        else { regular = t; bold = Typeface.create(t, Typeface.BOLD); }
    }

    private float corner(float v) { return v * look.f(Looks.CORNERS); }
    private int c(int role) { return colors[role]; }

    @Override protected void onDraw(Canvas canvas) {
        fonts();
        float s = getWidth() / W;
        float H = getHeight() / s;
        long now = SystemClock.uptimeMillis();
        float t = (now - started) / 1000f;
        float scroll = animated ? (float) ((1 - Math.cos(t * 0.55)) * 0.5 * 150) : frozenScroll;
        if (animated) {
            int want = ((int) (t / 2.4f)) % 3;
            if (want != shown) { shown = want; motion.mode = look.i(Looks.MOTION); motion.to(want); }
        }
        float dt = lastFrame == 0 ? 0.016f : (now - lastFrame) / 1000f; lastFrame = now;
        boolean moving = motion.step(dt);
        float radius = 22 * s;
        canvas.save();
        path.reset(); r.set(0, 0, getWidth(), getHeight()); path.addRoundRect(r, radius, radius, Path.Direction.CW);
        canvas.clipPath(path);
        boolean hw = canvas.isHardwareAccelerated() && Build.VERSION.SDK_INT >= 29;
        if (hw) {
            if (content == null) content = new RenderNode("spotishit-preview");
            content.setPosition(0, 0, getWidth(), getHeight());
            Canvas rc = content.beginRecording(getWidth(), getHeight());
            drawContent(rc, s, H, scroll);
            content.endRecording();
            canvas.drawRenderNode(content);
        } else drawContent(canvas, s, H, scroll);
        drawChrome(canvas, s, H, hw ? content : null);
        canvas.restore();
        line.setStrokeWidth(Math.max(1, s * 0.8f)); line.setColor(0x26ffffff); line.setShader(null);
        r.set(line.getStrokeWidth() / 2, line.getStrokeWidth() / 2, getWidth() - line.getStrokeWidth() / 2, getHeight() - line.getStrokeWidth() / 2);
        canvas.drawRoundRect(r, radius, radius, line);
        if ((animated || moving) && isShown()) postInvalidateOnAnimation();
    }

    private void drawContent(Canvas c, float s, float H, float scroll) {
        c.save();
        c.scale(s, s);
        c.drawColor(c(0));
        paint.setShader(new RadialGradient(W * 0.15f, -40, 320, LookGlass.alpha(c(6), 0.16f), 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, 360, paint); paint.setShader(null);
        c.translate(0, -scroll);
        text.setTypeface(bold); text.setColor(c(4)); text.setTextSize(23);
        c.drawText("Good evening", 18, 66, text);
        paint.setColor(c(8)); c.drawCircle(W - 34, 58, 17, paint);
        paint.setColor(c(0)); c.drawCircle(W - 34, 58, 3.2f, paint);
        String[] chips = {"All", "Music", "Podcasts", "Audiobooks"};
        float x = 18;
        text.setTextSize(13);
        for (int i = 0; i < chips.length; i++) {
            text.setTypeface(i == 0 ? bold : regular);
            float w = text.measureText(chips[i]) + 30;
            r.set(x, 86, x + w, 118);
            surface(c, r, corner(16), i == 0 ? c(4) : c(3), i == 0);
            text.setColor(i == 0 ? c(0) : c(4));
            c.drawText(chips[i], x + 15, 107, text);
            x += w + 8;
        }
        for (int i = 0; i < 6; i++) {
            float tx = 18 + (i % 2) * 166, ty = 130 + (i / 2) * 60;
            r.set(tx, ty, tx + 158, ty + 52);
            surface(c, r, corner(6), c(2), false);
            c.save(); path.reset(); RectF a = new RectF(tx, ty, tx + 52, ty + 52);
            path.addRoundRect(a, new float[]{corner(6), corner(6), 0, 0, 0, 0, corner(6), corner(6)}, Path.Direction.CW); c.clipPath(path);
            art(c, a, i == 0 ? -1 : i + 2, false); c.restore();
            text.setTypeface(bold); text.setTextSize(12.5f); text.setColor(c(4));
            c.drawText(TILES[i], tx + 62, ty + 31, text);
        }
        text.setTypeface(bold); text.setTextSize(20); text.setColor(c(4));
        c.drawText("Made for you", 18, 340, text);
        for (int i = 0; i < 3; i++) {
            float cx = 18 + i * 186;
            r.set(cx, 356, cx + 174, 530);
            c.save(); path.reset(); path.addRoundRect(r, corner(8), corner(8), Path.Direction.CW); c.clipPath(path);
            art(c, r, i, true); c.restore();
            text.setTypeface(bold); text.setTextSize(13); text.setColor(c(4));
            c.drawText(CARDS[i], cx, 552, text);
            text.setTypeface(regular); text.setTextSize(11.5f); text.setColor(c(5));
            c.drawText("Made for you · Playlist", cx, 570, text);
        }
        text.setTypeface(bold); text.setTextSize(20); text.setColor(c(4));
        c.drawText("Recently played", 18, 620, text);
        for (int i = 0; i < 4; i++) {
            float cx = 18 + i * 120;
            RectF a = new RectF(cx, 636, cx + 108, 744);
            c.save(); path.reset(); path.addOval(a, Path.Direction.CW); c.clipPath(path); art(c, a, i + 5, false); c.restore();
            text.setTypeface(regular); text.setTextSize(12); text.setColor(c(4));
            c.drawText(i % 2 == 0 ? "Artist" : "Mix", cx + 34, 764, text);
        }
        for (int i = 0; i < 3; i++) {
            float cy = 790 + i * 66;
            RectF a = new RectF(18, cy, 70, cy + 52);
            c.save(); path.reset(); path.addRoundRect(a, corner(4), corner(4), Path.Direction.CW); c.clipPath(path); art(c, a, i + 1, false); c.restore();
            text.setTypeface(bold); text.setTextSize(13.5f); text.setColor(c(4)); c.drawText(new String[]{"Midnight City", "Blinding Lights", "Levitating"}[i], 82, cy + 22, text);
            text.setTypeface(regular); text.setTextSize(12); text.setColor(c(5)); c.drawText(new String[]{"M83", "The Weeknd", "Dua Lipa"}[i], 82, cy + 41, text);
        }
        c.restore();
    }

    private void surface(Canvas c, RectF box, float radius, int base, boolean strong) {
        int kind = look.i(Looks.SURFACES);
        paint.setShader(null);
        if (strong || kind == 0) { paint.setColor(base); c.drawRoundRect(box, radius, radius, paint); return; }
        if (kind == 1) {
            paint.setColor(LookGlass.alpha(LookGlass.mix(base, 0xffffffff, 0.06f), 0.62f)); c.drawRoundRect(box, radius, radius, paint);
            line.setStrokeWidth(0.8f);
            line.setShader(new LinearGradient(box.left, box.top, box.left + box.width() * 0.35f, box.bottom, new int[]{0x40ffffff, 0x0cffffff, 0x18ffffff}, null, Shader.TileMode.CLAMP));
            RectF in = new RectF(box.left + 0.4f, box.top + 0.4f, box.right - 0.4f, box.bottom - 0.4f);
            c.drawRoundRect(in, radius, radius, line); line.setShader(null);
            return;
        }
        line.setStrokeWidth(1f); line.setShader(null); line.setColor(c(7));
        RectF in = new RectF(box.left + 0.5f, box.top + 0.5f, box.right - 0.5f, box.bottom - 0.5f);
        c.drawRoundRect(in, radius, radius, line);
    }

    private void art(Canvas c, RectF a, int index, boolean big) {
        if (index < 0) {
            paint.setShader(new LinearGradient(a.left, a.top, a.right, a.bottom, 0xff4b2bff, 0xff9fe6ff, Shader.TileMode.CLAMP));
            c.drawRect(a, paint); paint.setShader(null);
            heart(c, a.centerX(), a.centerY(), a.width() * 0.22f, 0xffffffff);
            return;
        }
        int[] g = ART[index % ART.length];
        paint.setShader(new LinearGradient(a.left, a.top, a.right, a.bottom, g[0], g[1], Shader.TileMode.CLAMP));
        c.drawRect(a, paint); paint.setShader(null);
        float w = a.width();
        paint.setColor(0x33ffffff);
        c.drawCircle(a.left + w * (0.25f + 0.1f * (index % 3)), a.top + a.height() * 0.3f, w * 0.32f, paint);
        paint.setColor(0x22000000);
        c.drawCircle(a.right - w * 0.15f, a.bottom - a.height() * 0.1f, w * 0.42f, paint);
        if (big) {
            paint.setColor(0xccffffff);
            for (int k = 0; k < 5; k++) { RectF bar = new RectF(a.left + 16 + k * 22, a.bottom - 40 - (k * 13 % 50), a.left + 30 + k * 22, a.bottom - 18); c.drawRoundRect(bar, 4, 4, paint); }
            text.setTypeface(bold); text.setTextSize(22); text.setColor(0xffffffff);
            c.drawText(CARDS[index % CARDS.length].toUpperCase(java.util.Locale.ROOT).split(" ")[0], a.left + 14, a.top + 36, text);
        }
    }

    private void heart(Canvas c, float x, float y, float size, int color) {
        path.reset();
        path.moveTo(x, y + size * 0.9f);
        path.cubicTo(x - size * 1.6f, y - size * 0.1f, x - size * 0.7f, y - size * 1.2f, x, y - size * 0.35f);
        path.cubicTo(x + size * 0.7f, y - size * 1.2f, x + size * 1.6f, y - size * 0.1f, x, y + size * 0.9f);
        paint.setColor(color); c.drawPath(path, paint);
    }

    private void drawChrome(Canvas c, float s, float H, RenderNode backdrop) {
        scene.look = look; scene.colors = colors; scene.density = s; scene.backdrop = backdrop; scene.cover = 0xffc2346b; scene.preview = true;
        boolean classic = look.classic();
        float inset = 16;
        float navH = classic ? 56 : look.f(Looks.NAV_HEIGHT), lift = classic ? 0 : look.f(Looks.NAV_LIFT);
        float margin = classic ? 18 : look.f(Looks.NAV_MARGIN);
        float navTop = H - inset - navH - lift;
        int miniShape = look.i(Looks.MINI_SHAPE);
        boolean miniDock = !classic && miniShape == Looks.DOCK;
        float miniH = classic ? 56 : look.f(Looks.MINI_HEIGHT);
        float miniGap = classic ? 8 : LookUi.miniBottomFor(look, 8);
        float miniMargin = classic ? 13 : miniDock ? 0 : look.f(Looks.MINI_MARGIN);
        float miniTop = navTop - miniGap - miniH;
        float k = classic ? 1 : look.f(Looks.STRIP);
        int material = classic ? Looks.CLEAR : look.i(Looks.NAV_MATERIAL);
        boolean dockedNav = !classic && look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
        if (dockedNav && (material == Looks.SOLID || material == Looks.OUTLINE || material == Looks.TINTED)) {
            paint.setShader(null); paint.setColor(material == Looks.OUTLINE ? c(0) : material == Looks.SOLID ? c(1) : LookGlass.mix(c(2), c(6), 0.2f));
            c.drawRect(0, miniTop * s, getWidth(), getHeight(), paint);
        } else if (k > 0.001f) {
            paint.setShader(new LinearGradient(0, miniTop * s, 0, getHeight(), LookGlass.alpha(c(0), 0.55f * k), LookGlass.alpha(c(0), 0.88f * k), Shader.TileMode.CLAMP));
            c.drawRect(0, miniTop * s, getWidth(), getHeight(), paint); paint.setShader(null);
        }
        drawMini(c, s, new RectF(miniMargin * s, miniTop * s, (W - miniMargin) * s, (miniTop + miniH) * s), classic, backdrop);
        RectF navBox = new RectF(margin * s, navTop * s, (W - margin) * s, (navTop + navH + lift) * s);
        drawNav(c, s, navBox, classic, backdrop);
        paint.setColor(LookGlass.alpha(c(4), 0.55f));
        r.set((W / 2 - 54) * s, (H - 8) * s, (W / 2 + 54) * s, (H - 4.5f) * s);
        c.drawRoundRect(r, 2 * s, 2 * s, paint);
    }

    private void drawMini(Canvas c, float s, RectF box, boolean classic, RenderNode backdrop) {
        int material = classic ? Looks.CLEAR : look.i(Looks.MINI_MATERIAL);
        int shape = classic ? Looks.CARD : look.i(Looks.MINI_SHAPE);
        float radius = shape == Looks.PILL ? box.height() / 2 : shape == Looks.DOCK ? 0 : Math.min(box.height() / 2, 10 * look.f(Looks.CORNERS) * s);
        if (classic) radius = 10 * s;
        c.save();
        c.translate(box.left, box.top);
        RectF local = new RectF(0, 0, box.width(), box.height());
        scene.bx = box.left; scene.by = box.top;
        if (material != Looks.CLEAR) LookGlass.material(c, scene, mini, local, radius, material, false, shape == Looks.DOCK);
        path.reset(); path.addRoundRect(local, radius, radius, Path.Direction.CW);
        c.save(); c.clipPath(path);
        if (material == Looks.CLEAR) { paint.setShader(null); paint.setColor(c(2)); c.drawRect(local, paint); }
        float art = classic ? 0.3f : look.f(Looks.MINI_ART);
        if (art > 0.01f) {
            paint.setShader(new LinearGradient(0, 0, local.width(), local.height(), LookGlass.alpha(0xffc2346b, art), LookGlass.alpha(0xff3a6bd6, art * 0.8f), Shader.TileMode.CLAMP));
            c.drawRect(local, paint); paint.setShader(null);
        }
        if (material == Looks.CLEAR) {
            paint.setShader(new LinearGradient(0, 0, local.width(), 0, new int[]{LookGlass.alpha(c(0), 0.88f), LookGlass.alpha(0xff7a2a4a, 0.62f), LookGlass.alpha(c(0), 0.82f)}, null, Shader.TileMode.CLAMP));
            c.drawRect(local, paint); paint.setShader(null);
        }
        boolean sweep = classic || look.i(Looks.MINI_SWEEP) == 1;
        if (sweep) {
            line.setShader(null); line.setStrokeWidth(1.4f * s); line.setColor(LookGlass.alpha(c(8), 0.8f));
            float per = 2 * (local.width() + local.height());
            line.setPathEffect(new DashPathEffect(new float[]{per * 0.06f, per * 0.94f}, -((SystemClock.uptimeMillis() % 4000) / 4000f) * per));
            RectF in = new RectF(1.5f * s, 1.5f * s, local.width() - 1.5f * s, local.height() - 1.5f * s);
            c.drawRoundRect(in, Math.max(0, radius - 1.5f * s), Math.max(0, radius - 1.5f * s), line);
            line.setPathEffect(null);
        }
        c.restore();
        float pad = classic ? 9 : LookUi.miniInsetFor(look, 9);
        float cs = 40 * s, cy = local.height() / 2f - 1 * s;
        RectF cover = new RectF(pad * s, cy - cs / 2, pad * s + cs, cy + cs / 2);
        float cr = shape == Looks.PILL ? cs / 2 : (classic ? 6 : corner(6)) * s;
        c.save(); path.reset(); path.addRoundRect(cover, cr, cr, Path.Direction.CW); c.clipPath(path); art(c, cover, 4, false); c.restore();
        text.setTypeface(bold); text.setTextSize(13.5f * s); text.setColor(c(4));
        float tx = cover.right + 11 * s;
        c.drawText(fit("Solo (feat. Demi Lovato)", local.width() - tx - 82 * s), tx, cy - 1 * s, text);
        text.setTypeface(regular); text.setTextSize(12 * s); text.setColor(c(5));
        c.drawText(fit("Clean Bandit, Demi Lovato", local.width() - tx - 82 * s), tx, cy + 15 * s, text);
        float px = local.width() - (pad + 52) * s;
        paint.setColor(c(4));
        path.reset(); path.moveTo(px, cy - 9 * s); path.lineTo(px + 15 * s, cy); path.lineTo(px, cy + 9 * s); path.close(); c.drawPath(path, paint);
        float nx = local.width() - (pad + 18) * s;
        path.reset(); path.moveTo(nx - 8 * s, cy - 8 * s); path.lineTo(nx + 3 * s, cy); path.lineTo(nx - 8 * s, cy + 8 * s); path.close(); c.drawPath(path, paint);
        c.drawRect(nx + 4 * s, cy - 8 * s, nx + 6.5f * s, cy + 8 * s, paint);
        paint.setColor(LookGlass.alpha(c(4), 0.18f));
        float py = local.height() - 3 * s;
        c.drawRect(pad * s + 4 * s, py, local.width() - pad * s - 4 * s, py + 2 * s, paint);
        paint.setColor(c(6));
        c.drawRect(pad * s + 4 * s, py, pad * s + 4 * s + (local.width() - 2 * pad * s - 8 * s) * 0.38f, py + 2 * s, paint);
        c.restore();
    }

    private String fit(String value, float max) {
        if (text.measureText(value) <= max) return value;
        String v = value;
        while (v.length() > 1 && text.measureText(v + "…") > max) v = v.substring(0, v.length() - 1);
        return v + "…";
    }

    private void drawNav(Canvas c, float s, RectF box, boolean classic, RenderNode backdrop) {
        int n = 3;
        boolean split = !classic && look.i(Looks.NAV_LAYOUT) == Looks.SPLIT;
        String[] names = split ? new String[]{"Home", "Your Library", "Search"} : new String[]{"Home", "Search", "Your Library"};
        int[] icons = split ? new int[]{0, 2, 1} : new int[]{0, 1, 2};
        c.save();
        c.translate(box.left, box.top);
        scene.bx = box.left; scene.by = box.top;
        LookGlass.layout(bar, classic ? new Looks.Look("") : look, s, box.width(), box.height(), n);
        int material = classic ? Looks.CLEAR : look.i(Looks.NAV_MATERIAL);
        boolean docked = classic || look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
        if (!classic) {
            LookGlass.material(c, scene, nav, bar.pill, bar.radius, material, true, docked);
            if (bar.split) LookGlass.material(c, scene, orb, bar.orb, bar.orbRadius, material, true, false);
            int labelsMode = look.i(Looks.NAV_LABELS);
            LookGlass.indicator(c, scene, bar, motion, n, labelsMode != Looks.HIDDEN, accent());
        }
        int on = selected(classic), off = c(5);
        int labels = classic ? Looks.ALWAYS : look.i(Looks.NAV_LABELS);
        float barH = bar.area.height();
        for (int i = 0; i < n; i++) {
            float cx = (bar.left[i] + bar.right[i]) / 2f;
            if (bar.split && i == n - 1) cx = bar.orb.centerX();
            float near = 1f - Math.min(1f, Math.abs(((motion.a + motion.b) / 2f) - i));
            boolean sel = Math.round((motion.a + motion.b) / 2f) == i;
            int col = LookGlass.mix(off, on, Math.max(0, near));
            boolean showLabel = !(bar.split && i == n - 1) && (labels == Looks.ALWAYS || (labels == Looks.SELECTED && sel));
            float iconY = showLabel ? barH * 0.5f - 8 * s : barH * 0.5f;
            icon(c, icons[i], cx, iconY, 12 * s, col, sel);
            if (showLabel) {
                text.setTypeface(sel ? bold : regular); text.setTextSize(11 * s); text.setColor(col);
                float w = text.measureText(names[i]);
                c.drawText(names[i], cx - w / 2, iconY + 25 * s, text);
            }
        }
        c.restore();
    }

    private int accent() {
        switch (look.i(Looks.NAV_COLOR)) {
            case 2: return c(8);
            default: return c(6);
        }
    }

    private int selected(boolean classic) {
        if (classic) return c(4);
        switch (look.i(Looks.NAV_COLOR)) {
            case 1: return c(6);
            case 2: return c(8);
            case 3: return look.i(Looks.NAV_INDICATOR) == Looks.CAPSULE && look.i(Looks.NAV_MATERIAL) != Looks.GLASSY && look.i(Looks.NAV_MATERIAL) != Looks.OUTLINE ? c(0) : c(6);
            default: return c(4);
        }
    }

    private void icon(Canvas c, int kind, float x, float y, float u, int color, boolean filled) {
        line.setShader(null); line.setColor(color); line.setStrokeWidth(u * 0.17f);
        paint.setShader(null); paint.setColor(color);
        path.reset();
        if (kind == 0) {
            path.moveTo(x - u * 0.82f, y - u * 0.05f); path.lineTo(x, y - u * 0.82f); path.lineTo(x + u * 0.82f, y - u * 0.05f);
            path.lineTo(x + u * 0.62f, y - u * 0.05f); path.lineTo(x + u * 0.62f, y + u * 0.78f); path.lineTo(x + u * 0.18f, y + u * 0.78f);
            path.lineTo(x + u * 0.18f, y + u * 0.25f); path.lineTo(x - u * 0.18f, y + u * 0.25f); path.lineTo(x - u * 0.18f, y + u * 0.78f);
            path.lineTo(x - u * 0.62f, y + u * 0.78f); path.lineTo(x - u * 0.62f, y - u * 0.05f); path.close();
            if (filled) c.drawPath(path, paint); else c.drawPath(path, line);
        } else if (kind == 1) {
            line.setStrokeWidth(u * (filled ? 0.24f : 0.18f));
            c.drawCircle(x - u * 0.12f, y - u * 0.12f, u * 0.55f, line);
            c.drawLine(x + u * 0.28f, y + u * 0.28f, x + u * 0.78f, y + u * 0.78f, line);
        } else {
            line.setStrokeWidth(u * (filled ? 0.22f : 0.17f));
            c.drawLine(x - u * 0.7f, y - u * 0.75f, x - u * 0.7f, y + u * 0.75f, line);
            c.drawLine(x - u * 0.25f, y - u * 0.75f, x - u * 0.25f, y + u * 0.75f, line);
            c.drawLine(x + u * 0.15f, y - u * 0.68f, x + u * 0.72f, y + u * 0.72f, line);
        }
    }
}
