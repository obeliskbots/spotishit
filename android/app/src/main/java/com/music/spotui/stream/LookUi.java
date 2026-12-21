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
import android.graphics.RectF;
import android.graphics.RenderNode;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Choreographer;
import androidx.compose.foundation.layout.RowScope;
import androidx.compose.foundation.shape.RoundedCornerShape;
import androidx.compose.foundation.shape.RoundedCornerShapeKt;
import androidx.compose.material3.Typography;
import androidx.compose.runtime.MutableFloatState;
import androidx.compose.runtime.PrimitiveSnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.draw.DrawModifierKt;
import androidx.compose.ui.graphics.AndroidCanvas_androidKt;
import androidx.compose.ui.graphics.RectangleShapeKt;
import androidx.compose.ui.graphics.Shape;
import androidx.compose.ui.graphics.drawscope.ContentDrawScope;
import androidx.compose.ui.graphics.drawscope.DrawContext;
import androidx.compose.ui.graphics.drawscope.DrawScope;
import androidx.compose.ui.layout.LayoutCoordinates;
import androidx.compose.ui.layout.LayoutCoordinatesKt;
import androidx.compose.ui.layout.OnGloballyPositionedModifierKt;
import androidx.compose.ui.text.TextStyle;
import androidx.compose.ui.text.font.AndroidTypeface_androidKt;
import androidx.compose.ui.text.font.FontFamily;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Applies appearance settings to playback and navigation UI. */
public final class LookUi {
    static Looks.Look look = new Looks.Look("Classic");
    static boolean classic = true;
    static float density = 3f;
    static Context app;
    static final LookGlass.Scene scene = new LookGlass.Scene();
    static final LookGlass.Slot NAV = new LookGlass.Slot(), ORB = new LookGlass.Slot(), MINI = new LookGlass.Slot();
    static final LookGlass.Bar bar = new LookGlass.Bar();
    static final LookGlass.Motion motion = new LookGlass.Motion();
    static RenderNode backdrop, blurSource, blurredBand;
    static float backX, backY, navX, navY, miniX, miniY;
    static int backdropW, backdropH, bandTop;
    static float bandScale = 1f;
    static long backdropGen, blurredBandGen = -1L;
    static String blurredBandEffectKey;
    static boolean backdropLive;
    static volatile boolean chromeVisible = true;
    static final RectF edgeBox = new RectF();
    static android.graphics.Shader edgeShader;
    static float edgeShaderW, edgeShaderH;
    static int count, selected = -1;
    static int cover;
    static MutableFloatState tick;
    static boolean running;
    static long last;
    static final Map<Float, Object> shapes = new HashMap<>();
    static final Map<Object, Float> radii = new WeakHashMap<>();
    static Object typography, typographyFor;
    static int typographyFont = -1;

    private LookUi() { }

    public static void init(Context c) {
        try {
            app = c.getApplicationContext() == null ? c : c.getApplicationContext();
            density = c.getResources().getDisplayMetrics().density;
            // A new install keeps the default colours (Midnight Iris, ThemeStore.DEFAULT_PALETTE)
            // with the default style; the style no longer brings colours of its own.
            look = Looks.sane(Looks.active(c));
            classic = look.classic();
        } catch (Throwable e) { look = new Looks.Look("Classic"); classic = true; }
        SeekStyle.init(c);
        motion.mode = look.i(Looks.MOTION);
        synchronized (shapes) { shapes.clear(); }
        NAV.key = null; ORB.key = null; MINI.key = null;
        trimMemory();
        scene.look = look; scene.density = density;
    }

    /** Releases cached RenderNodes, shaders and filters when hidden, theme-changed or trimmed. */
    public static void trimMemory() {
        releaseBackdropNodes();
        edgeShader = null;
        LookGlass.clearCache();
    }

    /** Reports whether the bottom bar chrome is shown; hides release glass RenderNodes at once. */
    public static void chromeVisible(boolean visible) {
        if (chromeVisible == visible) return;
        chromeVisible = visible;
        if (!visible) releaseBackdropNodes();
    }

    static void releaseBackdropNodes() {
        backdropLive = false;
        blurredBandGen = -1L;
        blurredBandEffectKey = null;
        if (backdrop != null) { backdrop.discardDisplayList(); backdrop = null; }
        if (blurSource != null) {
            if (Build.VERSION.SDK_INT >= 31) blurSource.setRenderEffect(null);
            blurSource.discardDisplayList();
            blurSource = null;
        }
        if (blurredBand != null) {
            blurredBand.setUseCompositingLayer(false, null);
            blurredBand.discardDisplayList();
            blurredBand = null;
        }
        NAV.release();
        ORB.release();
        MINI.release();
        scene.backdrop = null;
        scene.blurred = null;
    }

    static int role(int i) { return ThemeStore.map(ThemeStore.DEFAULT[i]); }
    static int[] palette() { int[] p = new int[ThemeStore.DEFAULT.length]; for (int i = 0; i < p.length; i++) p[i] = role(i); return p; }
    static float dp(float v) { return v * density; }
    static long packed(int argb) { return ((long) argb & 0xffffffffL) << 32; }
    static int argb(long color) { return (color & 0x3fL) == 0 ? (int) (color >>> 32) : 0; }

    static Method sizeMethod, shapeMethod, backgroundMethod, paddingMethod, gradientMethod, boxMethod;
    static Constructor<?> solidConstructor, styleConstructor;

    static long size(DrawScope s) throws Exception {
        if (sizeMethod == null) { sizeMethod = Class.forName("androidx.compose.ui.graphics.drawscope.DrawScope").getMethod("getSize-NH-jbRc"); }
        return (Long) sizeMethod.invoke(s);
    }
    static float width(long size) { return Float.intBitsToFloat((int) (size >>> 32)); }
    static float height(long size) { return Float.intBitsToFloat((int) size); }

    static Object rounded(float dpValue) throws Exception {
        if (shapeMethod == null) { shapeMethod = RoundedCornerShapeKt.class.getMethod("RoundedCornerShape-0680j_4", float.class); }
        return shapeMethod.invoke(null, dpValue);
    }

    static Modifier background(Modifier m, long color, Shape shape) {
        try {
            if (backgroundMethod == null) { backgroundMethod = Class.forName("androidx.compose.foundation.BackgroundKt").getMethod("background-bw27NRU", Modifier.class, long.class, Shape.class); }
            return (Modifier) backgroundMethod.invoke(null, m, color, shape);
        } catch (Throwable e) { throw new IllegalStateException(e); }
    }

    static Modifier padding(Modifier m, float l, float t, float r, float b) {
        try {
            if (paddingMethod == null) { paddingMethod = Class.forName("androidx.compose.foundation.layout.PaddingKt").getMethod("padding-qDBjuR0", Modifier.class, float.class, float.class, float.class, float.class); }
            return (Modifier) paddingMethod.invoke(null, m, l, t, r, b);
        } catch (Throwable e) { return m; }
    }

    static Object box(long color) throws Exception {
        if (boxMethod == null) { boxMethod = Class.forName("androidx.compose.ui.graphics.Color").getMethod("box-impl", long.class); }
        return boxMethod.invoke(null, color);
    }

    static Object gradient(int top, int bottom) throws Exception {
        return gradient(new int[]{top, bottom});
    }

    /** A vertical Compose gradient through [stops], evenly spaced from top to bottom. */
    static Object gradient(int[] stops) throws Exception {
        Class<?> companion = Class.forName("androidx.compose.ui.graphics.Brush$Companion");
        if (gradientMethod == null) { gradientMethod = companion.getMethod("verticalGradient-8A-3gB4", List.class, float.class, float.class, int.class); }
        Object owner = Class.forName("androidx.compose.ui.graphics.Brush").getField("Companion").get(null);
        List<Object> colors = new ArrayList<>();
        for (int stop : stops) colors.add(box(packed(stop)));
        return gradientMethod.invoke(owner, colors, 0f, Float.POSITIVE_INFINITY, 0);
    }

    static Object solid(int argb) throws Exception {
        if (solidConstructor == null) {
            Class<?> type = Class.forName("androidx.compose.ui.graphics.SolidColor");
            for (Constructor<?> k : type.getDeclaredConstructors()) { Class<?>[] p = k.getParameterTypes(); if (p.length == 2 && p[0] == long.class) { k.setAccessible(true); solidConstructor = k; } }
        }
        return solidConstructor.newInstance(packed(argb), null);
    }

    static Object unit() { return kotlin.Unit.INSTANCE; }

    static void tickle() {
        try { if (tick != null) tick.setFloatValue(tick.getFloatValue() + 1f); } catch (Throwable ignored) { }
    }

    static void ensureTick() {
        if (tick == null) { try { tick = PrimitiveSnapshotStateKt.mutableFloatStateOf(0f); } catch (Throwable ignored) { } }
    }

    static void animate() {
        if (running || !com.music.spotui.lyrics.SpicyPerformance.analyze()) return;
        running = true; last = System.nanoTime();
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long now) {
                if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) { running = false; return; }
                float dt = (now - last) / 1e9f; last = now;
                boolean more = motion.step(dt <= 0 ? 0.016f : dt);
                tickle();
                if (more) Choreographer.getInstance().postFrameCallback(this); else running = false;
            }
        });
    }

    public static void route(Object list, String route) {
        try {
            if (classic) return;
            List<?> items = (List<?>) list;
            count = items.size();
            int found = -1;
            for (int i = 0; i < items.size(); i++) { Object r = PlaybackReflect.call(items.get(i), "getRoute"); if (r != null && r.equals(route)) found = i; }
            ensureTick();
            if (found != selected) {
                selected = found;
                if (found >= 0) { motion.mode = look.i(Looks.MOTION); motion.to(found); animate(); }
            }
        } catch (Throwable ignored) { }
    }

    public static List<?> tabs(List<?> list) {
        try {
            if (list == null || list.isEmpty()) return remember(list);
            List<?> source = list;
            List<String> navOrder = com.music.spotui.extensions.ExtensionOverlays.navTabOrder();
            if (navOrder != null && navOrder.size() == 3) {
                List<Object> reordered = new ArrayList<>();
                List<Object> remaining = new ArrayList<>(source);
                for (String key : navOrder) {
                    for (int i = 0; i < remaining.size(); i++) {
                        Object route = PlaybackReflect.call(remaining.get(i), "getRoute");
                        if (key.equals(route)) {
                            reordered.add(remaining.remove(i));
                            break;
                        }
                    }
                }
                reordered.addAll(remaining);
                source = reordered;
            }
            if (classic || look.i(Looks.NAV_LAYOUT) != Looks.SPLIT || source.size() < 2) return remember(source);
            int at = -1;
            for (int i = 0; i < source.size(); i++) if ("search".equals(PlaybackReflect.call(source.get(i), "getRoute"))) at = i;
            if (at < 0 || at == source.size() - 1) return remember(source);
            List<Object> out = new ArrayList<>(source);
            Object search = out.remove(at); out.add(search);
            return remember(out);
        } catch (Throwable e) { return remember(list); }
    }

    public static Object item(Object routes, Object scope) {
        Modifier none = Modifier.Companion;
        try {
            if (classic || look.i(Looks.NAV_LAYOUT) != Looks.SPLIT || count < 2) return none;
            return isLast(routes) ? ((RowScope) scope).weight(none, LookGlass.orbWeight(), true) : none;
        } catch (Throwable e) { return none; }
    }

    static Object lastItem;
    static boolean isLast(Object routes) {
        return routes != null && routes == lastItem;
    }

    public static List<?> remember(List<?> list) {
        lastItem = list == null || list.isEmpty() ? null : list.get(list.size() - 1);
        return list;
    }

    public static Object label(Object routes, Object lambda, boolean selectedNow) {
        if (classic) return lambda;
        int mode = look.i(Looks.NAV_LABELS);
        if (mode == Looks.HIDDEN) return null;
        if (look.i(Looks.NAV_LAYOUT) == Looks.SPLIT && isLast(routes)) return null;
        return lambda;
    }

    public static boolean labels(boolean always) {
        if (classic) return always;
        return look.i(Looks.NAV_LABELS) == Looks.ALWAYS && always;
    }

    static int selectedColor() {
        switch (look.i(Looks.NAV_COLOR)) {
            case 1: return role(6);
            case 2: return role(8);
            case 3: return look.i(Looks.NAV_INDICATOR) == Looks.CAPSULE && look.i(Looks.NAV_MATERIAL) != Looks.GLASSY && look.i(Looks.NAV_MATERIAL) != Looks.OUTLINE ? role(0) : role(6);
            default: return 0;
        }
    }

    public static long navOn(long color) {
        if (classic) return color;
        int c = selectedColor();
        return c == 0 ? color : packed(c);
    }

    public static long navOff(long color) { return color; }

    public static float navHeight(float h) {
        if (classic) return h;
        return look.f(Looks.NAV_HEIGHT) + look.f(Looks.NAV_LIFT);
    }

    public static float navSide(float s) {
        if (classic) return s;
        return look.f(Looks.NAV_MARGIN);
    }

    static int accent() {
        int c = selectedColor();
        if (look.i(Looks.NAV_COLOR) == 3) return role(6);
        return c == 0 ? role(6) : c;
    }

    public static Object nav(Object modifier) {
        if (classic) return modifier;
        try {
            ensureTick();
            Modifier m = (Modifier) modifier;
            m = m.then(OnGloballyPositionedModifierKt.onGloballyPositioned(Modifier.Companion, (LayoutCoordinates c) -> {
                long p = LayoutCoordinatesKt.positionInRoot(c); navX = Float.intBitsToFloat((int) (p >>> 32)); navY = Float.intBitsToFloat((int) p); return kotlin.Unit.INSTANCE;
            }));
            m = m.then(DrawModifierKt.drawBehind(Modifier.Companion, (DrawScope s) -> { drawNav(s); return kotlin.Unit.INSTANCE; }));
            float lift = look.f(Looks.NAV_LIFT);
            if (lift > 0) m = padding(m, 0, 0, 0, lift);
            return m;
        } catch (Throwable e) { return modifier; }
    }

    static void prepare(float x, float y, int material) {
        scene.look = look; scene.density = density; scene.colors = palette(); scene.cover = cover;
        scene.backdrop = backdropLive ? backdrop : null;
        scene.backdropGen = backdropGen;
        scene.bx = x - backX; scene.by = y - backY;
        if (liveGlass(material)) {
            ensureBlurredBand(scene.by);
            boolean ready = blurredBand != null && blurredBand.hasDisplayList();
            scene.blurred = ready ? blurredBand : null;
            scene.blurScale = ready ? bandScale : 1f;
            scene.blurTop = ready ? bandTop : 0f;
        } else {
            scene.blurred = null;
            scene.blurScale = 1f;
            scene.blurTop = 0f;
        }
    }

    static boolean liveGlass(int material) {
        return Build.VERSION.SDK_INT >= 31 && material == Looks.GLASSY && backdropLive && backdrop != null;
    }

    /**
     * Records and blurs the bottom chrome region of [backdrop] once per frame at reduced scale,
     * shared by MINI, NAV and ORB so only one small blurred RenderNode is allocated.
     */
    static void ensureBlurredBand(float surfaceTopLocal) {
        if (Build.VERSION.SDK_INT < 31 || backdrop == null || backdropW <= 0 || backdropH <= 0) return;
        float blurDp = look.f(Looks.GLASS_BLUR);
        float blurPx = blurDp * density;
        float scale = LookGlass.glassScale(blurDp);
        float blurScaled = blurPx * scale;
        if (blurScaled < 0.5f) {
            // Clear glass needs no shared blur band; release any previous band nodes so the
            // slots sample the backdrop directly within their own clipped bounds.
            if (blurSource != null) {
                blurSource.setRenderEffect(null);
                blurSource.discardDisplayList();
                blurSource = null;
            }
            if (blurredBand != null) {
                blurredBand.setUseCompositingLayer(false, null);
                blurredBand.discardDisplayList();
                blurredBand = null;
            }
            blurredBandGen = -1L;
            blurredBandEffectKey = null;
            return;
        }
        float margin = Math.max(blurPx * 2f, 16f * density) + 8f * density;
        float minTop = surfaceTopLocal > 0f ? surfaceTopLocal : Float.MAX_VALUE;
        if (miniY > 0f) minTop = Math.min(minTop, miniY - backY);
        else if (navY > 0f) minTop = Math.min(minTop, navY - backY - dp(look.f(Looks.MINI_HEIGHT) + 28f));
        if (navY > 0f) minTop = Math.min(minTop, navY - backY);
        if (minTop == Float.MAX_VALUE) {
            minTop = Math.max(0f, backdropH - dp(look.f(Looks.NAV_HEIGHT) + look.f(Looks.NAV_LIFT) + look.f(Looks.MINI_HEIGHT) + 48f));
        }
        int wantTop = Math.max(0, Math.min(backdropH - 1, ((int) Math.floor(minTop - margin)) & ~31));
        int bgColor = scene.colors[0];
        String effectKey = blurPx + ":" + scale + ":" + bgColor;
        if (blurredBand != null && blurredBand.hasDisplayList() && blurredBandGen == backdropGen
            && bandTop == wantTop && effectKey.equals(blurredBandEffectKey)) {
            return;
        }
        if (wantTop != bandTop) {
            MINI.drawnKey = null;
            NAV.drawnKey = null;
            ORB.drawnKey = null;
        }
        int bandH = Math.max(1, backdropH - wantTop);
        int bw = Math.max(1, (int) Math.ceil(backdropW * scale));
        int bh = Math.max(1, (int) Math.ceil(bandH * scale));
        if (blurSource == null) blurSource = new RenderNode("spotishit-glass-blur");
        if (blurredBand == null) blurredBand = new RenderNode("spotishit-glass-band");
        blurSource.setPosition(0, 0, bw, bh);
        if (!effectKey.equals(blurredBandEffectKey)) {
            blurSource.setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(blurScaled, blurScaled, android.graphics.Shader.TileMode.CLAMP)
            );
            blurredBandEffectKey = effectKey;
        }
        android.graphics.RecordingCanvas sc = blurSource.beginRecording(bw, bh);
        sc.drawColor(bgColor);
        // Clip strictly to the band bounds so Skia's blur filter never expands to full backdrop size.
        sc.clipRect(0, 0, bw, bh);
        sc.scale(scale, scale);
        sc.translate(0f, -wantTop);
        sc.drawRenderNode(backdrop);
        blurSource.endRecording();
        // Bake the blurred reduced-resolution node into a compositing layer once at 1:1 scale so
        // MINI, NAV and ORB sample the cached blurred texture instead of re-blurring when upscaled.
        blurredBand.setPosition(0, 0, bw, bh);
        blurredBand.setUseCompositingLayer(true, LookGlass.LAYER_PAINT);
        android.graphics.RecordingCanvas bc = blurredBand.beginRecording(bw, bh);
        bc.drawRenderNode(blurSource);
        blurredBand.endRecording();
        bandTop = wantTop;
        bandScale = scale;
        blurredBandGen = backdropGen;
    }

    static void drawNav(DrawScope s) {
        try {
            if (tick != null) tick.getFloatValue();
            android.graphics.Canvas c = AndroidCanvas_androidKt.getNativeCanvas(s.getDrawContext().getCanvas());
            long size = size(s);
            float w = width(size), h = height(size);
            int n = Math.max(count, 1);
            int material = look.i(Looks.NAV_MATERIAL);
            boolean docked = look.i(Looks.NAV_LAYOUT) == Looks.DOCKED;
            if (!motion.live && selected >= 0) motion.to(selected);
            LookGlass.layout(bar, look, density, w, h, n);
            prepare(navX, navY, material);
            // The bar's shadow stays below its top edge, so it does not darken the gap under the mini player.
            LookGlass.material(c, scene, NAV, bar.pill, bar.radius, material, true, docked, LookGlass.SHADOW_BELOW);
            if (bar.split) LookGlass.material(c, scene, ORB, bar.orb, bar.orbRadius, material, true, false, LookGlass.SHADOW_BELOW);
            LookGlass.indicator(c, scene, bar, motion, n, look.i(Looks.NAV_LABELS) != Looks.HIDDEN, accent());
        } catch (Throwable ignored) { }
    }

    public static Object strip(Object brush) {
        if (classic) return brush;
        try {
            float k = look.f(Looks.STRIP);
            int material = look.i(Looks.NAV_MATERIAL);
            int bg = role(0);
            if (look.i(Looks.NAV_LAYOUT) == Looks.DOCKED && (material == Looks.SOLID || material == Looks.OUTLINE || material == Looks.TINTED)) {
                int fill = material == Looks.OUTLINE ? bg : material == Looks.SOLID ? role(1) : LookGlass.mix(role(2), role(6), 0.2f);
                return solid(fill);
            }
            // At full strength the bottom bar's own brush is used; it has the same stops.
            if (k >= 0.999f) return brush;
            if (k <= 0.001f) return solid(0);
            float[] alphas = LookGlass.stripAlphas(k);
            int[] stops = new int[alphas.length];
            for (int i = 0; i < alphas.length; i++) stops[i] = LookGlass.alpha(bg, alphas[i]);
            return gradient(stops);
        } catch (Throwable e) { return brush; }
    }

    /**
     * True while the mini player sits directly above the tab bar. Its drop shadow is left out
     * then, because the bar is only a few dp below and the shadow would show as a dark band
     * between the two that the bar's glass cuts off at its top edge.
     */
    static volatile boolean miniOverTabs = true;

    /** Called by the bottom bar with whether tabs are shown under the mini player. */
    public static void miniOverTabs(boolean tabs) {
        if (miniOverTabs == tabs) return;
        miniOverTabs = tabs;
        tickle();
    }

    /** The shadow mode for the mini player: none above the tab bar, all round otherwise. */
    static int miniShadow(boolean overTabs) { return overTabs ? LookGlass.SHADOW_NONE : LookGlass.SHADOW_ALL; }

    public static float miniSide(float v) { return classic ? v : look.i(Looks.MINI_SHAPE) == Looks.DOCK ? 0 : look.f(Looks.MINI_MARGIN); }
    public static float miniBottom(float v) { return classic ? v : miniBottomFor(look, v); }
    static float miniBottomFor(Looks.Look l, float v) {
        if (l.i(Looks.MINI_SHAPE) == Looks.DOCK) return 0;
        return l.i(Looks.NAV_LAYOUT) == Looks.DOCKED ? v : Math.max(v, 10);
    }
    public static float miniHeight(float v) { return classic ? v : look.f(Looks.MINI_HEIGHT); }
    public static float miniRow(float v) { return classic ? v : look.f(Looks.MINI_HEIGHT) - 4; }
    public static float miniInset(float v) { return classic ? v : miniInsetFor(look, v); }
    static float miniInsetFor(Looks.Look l, float v) {
        if (l.i(Looks.MINI_SHAPE) == Looks.PILL) return Math.max(v, l.f(Looks.MINI_HEIGHT) * 0.2f);
        return l.i(Looks.MINI_SHAPE) == Looks.DOCK ? Math.max(v, 12) : v;
    }

    public static Object miniShape(Object shape) {
        if (classic) return shape;
        try {
            switch (look.i(Looks.MINI_SHAPE)) {
                case Looks.PILL: return RoundedCornerShapeKt.RoundedCornerShape(50);
                case Looks.DOCK: return RectangleShapeKt.getRectangleShape();
                default: return shape;
            }
        } catch (Throwable e) { return shape; }
    }

    static float miniRadius(float w, float h) {
        switch (look.i(Looks.MINI_SHAPE)) {
            case Looks.PILL: return h / 2f;
            case Looks.DOCK: return 0;
            default: return Math.min(h / 2f, dp(10 * look.f(Looks.CORNERS)));
        }
    }

    /**
     * The mini player's corner radius in pixels for a card [w] by [h] pixels, so drawings such
     * as the Vibes snow can follow its outline. [density] converts dp to pixels.
     */
    public static float miniCornerPx(float w, float h, float density) {
        try {
            if (classic) return Math.min(h / 2f, 10f * density);
            switch (look.i(Looks.MINI_SHAPE)) {
                case Looks.PILL: return h / 2f;
                case Looks.DOCK: return 0;
                default: return Math.min(h / 2f, 10f * look.f(Looks.CORNERS) * density);
            }
        } catch (Throwable e) { return Math.min(h / 2f, 10f * density); }
    }

    static volatile java.lang.ref.WeakReference<LayoutCoordinates> miniCoords;

    public static Object mini(Object modifier) {
        Modifier m = (Modifier) modifier;
        try {
            m = m.then(OnGloballyPositionedModifierKt.onGloballyPositioned(Modifier.Companion, (LayoutCoordinates c) -> {
                miniCoords = new java.lang.ref.WeakReference<>(c);
                long p = LayoutCoordinatesKt.positionInRoot(c); float y = Float.intBitsToFloat((int) p); boolean moved = y != miniY; miniX = Float.intBitsToFloat((int) (p >>> 32)); miniY = y;
                // The focused search overlay sits above the mini-player, so it refits when the mini-player appears or moves.
                if (moved) com.music.spotui.play.SearchOverlay.miniMoved();
                return kotlin.Unit.INSTANCE;
            }));
        } catch (Throwable e) { return modifier; }
        if (classic || look.i(Looks.MINI_MATERIAL) == Looks.CLEAR) return m;
        try {
            ensureTick();
            return m.then(DrawModifierKt.drawBehind(Modifier.Companion, (DrawScope s) -> { drawMini(s); return kotlin.Unit.INSTANCE; }));
        } catch (Throwable e) { return m; }
    }

    static int miniTop() {
        try {
            java.lang.ref.WeakReference<LayoutCoordinates> ref = miniCoords;
            LayoutCoordinates c = ref == null ? null : ref.get();
            if (c == null || !c.isAttached()) return -1;
            return Math.round(Float.intBitsToFloat((int) LayoutCoordinatesKt.positionInRoot(c)));
        } catch (Throwable e) { return -1; }
    }

    static int searchGap(int height, int top, int bottom, int nav) {
        if (bottom > nav || top <= 0 || height <= 0 || top >= height) return -1;
        return height - top;
    }

    public static int searchBottom(android.view.View root, int bottom, int nav) {
        try {
            android.view.ViewGroup parent = (android.view.ViewGroup) root.getParent();
            int gap = parent == null ? -1 : searchGap(parent.getHeight(), miniTop(), bottom, nav);
            android.view.ViewGroup.MarginLayoutParams params = (android.view.ViewGroup.MarginLayoutParams) root.getLayoutParams();
            int margin = Math.max(0, gap);
            if (params != null && params.bottomMargin != margin) { params.bottomMargin = margin; root.setLayoutParams(params); }
            return gap >= 0 ? 0 : bottom;
        } catch (Throwable e) { return bottom; }
    }

    static void drawMini(DrawScope s) {
        try {
            if (tick != null) tick.getFloatValue();
            android.graphics.Canvas c = AndroidCanvas_androidKt.getNativeCanvas(s.getDrawContext().getCanvas());
            long size = size(s);
            float w = width(size), h = height(size);
            int material = look.i(Looks.MINI_MATERIAL);
            boolean docked = look.i(Looks.MINI_SHAPE) == Looks.DOCK;
            int shadowMode = miniShadow(miniOverTabs);
            prepare(miniX, miniY, material);
            edgeBox.set(0, 0, w, h);
            LookGlass.material(c, scene, MINI, edgeBox, miniRadius(w, h), material, false, docked, shadowMode);
        } catch (Throwable ignored) { }
    }

    public static long miniFill(long color) {
        if (classic || look.i(Looks.MINI_MATERIAL) == Looks.CLEAR) return color;
        return 0L;
    }

    public static float miniArt(float alpha) {
        if (classic) return alpha;
        return look.f(Looks.MINI_ART);
    }

    public static long cover(long color) {
        int c = argb(color);
        if (c != 0 && c != cover) { cover = c | 0xff000000; if (!classic && look.f(Looks.GLASS_COVER) > 0) tickle(); }
        return color;
    }

    public static Object miniOverlay(Object brush) {
        if (classic || look.i(Looks.MINI_MATERIAL) == Looks.CLEAR) return brush;
        try { return solid(0); } catch (Throwable e) { return brush; }
    }

    public static Object backdrop() {
        Modifier none = Modifier.Companion;
        if (classic || !look.glass() || Build.VERSION.SDK_INT < 31) {
            backdropLive = false;
            return none;
        }
        try {
            Modifier m = OnGloballyPositionedModifierKt.onGloballyPositioned(none, (LayoutCoordinates c) -> {
                long p = LayoutCoordinatesKt.positionInRoot(c); backX = Float.intBitsToFloat((int) (p >>> 32)); backY = Float.intBitsToFloat((int) p); return kotlin.Unit.INSTANCE;
            });
            return m.then(DrawModifierKt.drawWithContent(Modifier.Companion, (ContentDrawScope s) -> { record(s); return kotlin.Unit.INSTANCE; }));
        } catch (Throwable e) { return none; }
    }

    static void record(ContentDrawScope s) {
        if (!chromeVisible) {
            backdropLive = false;
            s.drawContent();
            return;
        }
        android.graphics.Canvas native_;
        DrawContext context;
        try {
            context = s.getDrawContext();
            native_ = AndroidCanvas_androidKt.getNativeCanvas(context.getCanvas());
        } catch (Throwable e) { s.drawContent(); return; }
        if (!native_.isHardwareAccelerated()) { backdropLive = false; s.drawContent(); return; }
        int w, h;
        try { long size = size(s); w = Math.max(1, (int) Math.ceil(width(size))); h = Math.max(1, (int) Math.ceil(height(size))); }
        catch (Throwable e) { s.drawContent(); return; }
        if (backdrop == null) backdrop = new RenderNode("spotishit-backdrop");
        RenderNode node = backdrop;
        node.setPosition(0, 0, w, h);
        android.graphics.RecordingCanvas rc = node.beginRecording(w, h);
        androidx.compose.ui.graphics.Canvas old = context.getCanvas();
        boolean ok = false;
        try {
            context.setCanvas(AndroidCanvas_androidKt.Canvas(rc));
            s.drawContent();
            ok = true;
        } finally {
            context.setCanvas(old);
            node.endRecording();
        }
        if (ok) {
            native_.drawRenderNode(node);
            backdropW = w;
            backdropH = h;
            backdropGen++;
            backdropLive = true;
        }
    }

    public static RoundedCornerShape round(float radius) {
        try {
            float scale = classic ? 1f : look.f(Looks.CORNERS);
            float value = Math.round(radius * scale * 4f) / 4f;
            Object shape;
            synchronized (shapes) {
                shape = shapes.get(value);
                if (shape == null) { shape = rounded(value); shapes.put(value, shape); radii.put(shape, value); }
            }
            return (RoundedCornerShape) shape;
        } catch (Throwable e) {
            try { return (RoundedCornerShape) rounded(radius); } catch (Throwable ignored) { return null; }
        }
    }

    static int surfaceRole(long color) {
        int c = argb(color);
        if (c == 0) return -1;
        if (c == role(2)) return 2;
        if (c == role(3)) return 3;
        return -1;
    }

    public static Modifier bg(Modifier m, long color, Shape shape) {
        if (classic || look.i(Looks.SURFACES) == 0 || surfaceRole(color) < 0) return background(m, color, shape);
        try { return surface(m, color, shape); } catch (Throwable e) { return background(m, color, shape); }
    }

    public static Modifier bgd(Modifier m, long color, Shape shape, int mask, Object marker) {
        if ((mask & 2) != 0) shape = RectangleShapeKt.getRectangleShape();
        return bg(m, color, shape);
    }

    static Modifier surface(Modifier m, long color, Shape shape) {
        int kind = look.i(Looks.SURFACES);
        int base = argb(color);
        Float known = shape == null ? null : radii.get(shape);
        boolean circle = shape != null && shape == circleShape();
        boolean rect = shape == RectangleShapeKt.getRectangleShape();
        final float radiusDp = known != null ? known : rect ? 0 : -1;
        final boolean round = circle;
        if (kind == 1) {
            int fill = LookGlass.alpha(LookGlass.mix(base, 0xffffffff, 0.06f), 0.62f);
            Modifier out = background(m, packed(fill), shape);
            if (radiusDp < 0 && !round) return out;
            return out.then(DrawModifierKt.drawBehind(Modifier.Companion, (DrawScope s) -> { edge(s, radiusDp, round, true); return kotlin.Unit.INSTANCE; }));
        }
        if (radiusDp < 0 && !round) return background(m, color, shape);
        Modifier out = background(m, packed(LookGlass.alpha(base, 0.0f)), shape);
        return out.then(DrawModifierKt.drawBehind(Modifier.Companion, (DrawScope s) -> { edge(s, radiusDp, round, false); return kotlin.Unit.INSTANCE; }));
    }

    static Object circle;
    static Object circleShape() {
        if (circle == null) { try { circle = Class.forName("androidx.compose.foundation.shape.RoundedCornerShapeKt").getMethod("getCircleShape").invoke(null); } catch (Throwable ignored) { } }
        return circle;
    }

    static final android.graphics.Paint edgePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    static { edgePaint.setStyle(android.graphics.Paint.Style.STROKE); }

    static void edge(DrawScope s, float radiusDp, boolean circle, boolean glass) {
        try {
            android.graphics.Canvas c = AndroidCanvas_androidKt.getNativeCanvas(s.getDrawContext().getCanvas());
            long size = size(s); float w = width(size), h = height(size);
            float stroke = Math.max(1f, dp(glass ? 0.8f : 1f));
            float r = circle ? Math.min(w, h) / 2f : Math.min(Math.min(w, h) / 2f, dp(radiusDp));
            edgeBox.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2);
            if (glass) {
                if (edgeShader == null || edgeShaderW != w || edgeShaderH != h) {
                    edgeShaderW = w;
                    edgeShaderH = h;
                    edgeShader = new android.graphics.LinearGradient(0, 0, w * 0.35f, h, new int[]{0x40ffffff, 0x0cffffff, 0x18ffffff}, null, android.graphics.Shader.TileMode.CLAMP);
                }
                edgePaint.setShader(edgeShader);
            } else { edgePaint.setShader(null); edgePaint.setColor(role(7)); }
            edgePaint.setStrokeWidth(stroke);
            c.drawRoundRect(edgeBox, Math.max(0, r - stroke / 2), Math.max(0, r - stroke / 2), edgePaint);
            edgePaint.setShader(null);
        } catch (Throwable ignored) { }
    }

    public static Object typography(Object original) {
        try {
            int font = classic ? 0 : look.i(Looks.FONT);
            if (font == 0) return original;
            if (typography != null && typographyFont == font && typographyFor == original) return typography;
            FontFamily family = family(font);
            if (family == null) { android.util.Log.w("SpotishitLook", "no family for font " + font); return original; }
            TextStyle only = familyStyle(family);
            Typography t = (Typography) original;
            Typography out = new Typography(t.getDisplayLarge().merge(only), t.getDisplayMedium().merge(only), t.getDisplaySmall().merge(only),
                t.getHeadlineLarge().merge(only), t.getHeadlineMedium().merge(only), t.getHeadlineSmall().merge(only),
                t.getTitleLarge().merge(only), t.getTitleMedium().merge(only), t.getTitleSmall().merge(only),
                t.getBodyLarge().merge(only), t.getBodyMedium().merge(only), t.getBodySmall().merge(only),
                t.getLabelLarge().merge(only), t.getLabelMedium().merge(only), t.getLabelSmall().merge(only));
            typography = out; typographyFont = font; typographyFor = original;
            android.util.Log.w("SpotishitLook", "typography font " + font);
            return out;
        } catch (Throwable e) { android.util.Log.w("SpotishitLook", "typography", e); return original; }
    }

    static FontFamily onlyFamily;
    static TextStyle onlyStyle, boldStyle;
    static int onlyFont = -1;
    static Object mixFamily, mixTitleFamily;
    static boolean mixLoaded;

    public static Object textStyle(Object style) {
        if (classic || style == null) return style;
        int font = look.i(Looks.FONT);
        if (font == 0) return style;
        try {
            if (onlyFont != font) {
                onlyFamily = family(font);
                onlyStyle = onlyFamily == null ? null : familyStyle(onlyFamily);
                boldStyle = onlyFamily == null ? null : familyStyle(onlyFamily, androidx.compose.ui.text.font.FontWeight.Companion.getBold());
                onlyFont = font;
            }
            if (onlyStyle == null) return style;
            TextStyle s = (TextStyle) style;
            Object current = s.getFontFamily();
            if (current == onlyFamily) return style;
            if (current != null) {
                if (!mixLoaded) {
                    mixLoaded = true;
                    try { Class<?> type = Class.forName("com.music.spotui.ui.theme.TypeKt"); mixFamily = type.getMethod("getAppSans").invoke(null); mixTitleFamily = type.getMethod("getAppTitle").invoke(null); } catch (Throwable ignored) { }
                }
                if (current != mixFamily && current != mixTitleFamily) return style;
                if (current == mixTitleFamily && s.getFontWeight() == null && boldStyle != null) return s.merge(boldStyle);
            }
            return s.merge(onlyStyle);
        } catch (Throwable e) { return style; }
    }

    static TextStyle familyStyle(FontFamily family) throws Exception { return familyStyle(family, null); }

    static TextStyle familyStyle(FontFamily family, Object weight) throws Exception {
        if (styleConstructor == null) {
            for (Constructor<?> k : TextStyle.class.getDeclaredConstructors()) {
                Class<?>[] p = k.getParameterTypes();
                if (p.length == 26 && p[0] == long.class && p[5] == FontFamily.class) { k.setAccessible(true); styleConstructor = k; }
            }
        }
        Object[] args = new Object[26];
        Class<?>[] p = styleConstructor.getParameterTypes();
        for (int i = 0; i < p.length; i++) {
            if (p[i] == long.class) args[i] = 0L; else if (p[i] == int.class) args[i] = 0; else args[i] = null;
        }
        args[5] = family;
        args[24] = 16777183;
        if (weight != null) { args[2] = weight; args[24] = 16777179; }
        return (TextStyle) styleConstructor.newInstance(args);
    }

    public static Typeface typeface(Context c, int font) {
        switch (font) {
            case 1: return montserrat(c);
            case 2: return Typeface.DEFAULT;
            case 3: return Typeface.SERIF;
            case 4: return Typeface.MONOSPACE;
            case 5: return Typeface.create("sans-serif-condensed", Typeface.NORMAL);
            default: return null;
        }
    }

    static Typeface montserratFace;
    static Typeface montserrat(Context c) {
        if (montserratFace != null) return montserratFace;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                int[] weights = {400, 500, 600, 700, 800, 900};
                android.graphics.fonts.FontFamily.Builder builder = null;
                for (int weight : weights) {
                    android.graphics.fonts.Font f = new android.graphics.fonts.Font.Builder(
                            c.getResources(), com.music.spotui.R.font.montserrat_variable)
                        .setWeight(weight)
                        .setFontVariationSettings("'wght' " + weight)
                        .build();
                    if (builder == null) builder = new android.graphics.fonts.FontFamily.Builder(f); else builder.addFont(f);
                }
                montserratFace = new Typeface.CustomFallbackBuilder(builder.build()).build();
            } else {
                montserratFace = c.getResources().getFont(com.music.spotui.R.font.montserrat_regular);
            }
            return montserratFace;
        } catch (Throwable e) { android.util.Log.w("SpotishitLook", "montserrat", e); return null; }
    }

    static FontFamily family(int font) {
        try {
            switch (font) {
                case 2: return FontFamily.Companion.getDefault();
                case 3: return FontFamily.Companion.getSerif();
                case 4: return FontFamily.Companion.getMonospace();
                case 1: return com.music.spotui.ui.theme.TypeKt.getAppSans();
                default:
                    Typeface t = app == null ? null : typeface(app, font);
                    return t == null ? null : AndroidTypeface_androidKt.FontFamily(t);
            }
        } catch (Throwable e) { android.util.Log.w("SpotishitLook", "family", e); return null; }
    }
}
