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

package com.music.spotui.dj;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

final class DjMini {
    private static final ConcurrentHashMap<String, Method> METHODS = new ConcurrentHashMap<String, Method>();
    private static Object liveState;
    private static Object tickState;
    private static Method drawWithContent;
    private static Method nativeCanvas;
    private static boolean failed;
    private static volatile boolean live;
    private static volatile long lastDraw;
    private static boolean looping;
    private static int tick;
    private static long lastFrame;
    static volatile float level = 0.35f;
    /**
     * The colours of the current vibe (see com.music.spotui.vibes.VibeAccent), or null when no
     * vibe effect is on. With colours set, the live border, tint and badge use them instead of
     * the AI DJ's own red, so the DJ matches the rest of the decorated player.
     */
    static volatile int[] vibe;
    private static final android.graphics.Matrix MATRIX = new android.graphics.Matrix();
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final RectF RECT = new RectF();

    private DjMini() {
    }

    private static synchronized boolean ready() {
        if (failed) {
            return false;
        }
        if (drawWithContent != null) {
            return true;
        }
        try {
            Class<?> kt = Class.forName("androidx.compose.runtime.SnapshotStateKt");
            Method make = kt.getMethod("mutableStateOf$default", Object.class, Class.forName("androidx.compose.runtime.SnapshotMutationPolicy"), int.class, Object.class);
            liveState = make.invoke(null, Boolean.FALSE, null, 2, null);
            tickState = make.invoke(null, Integer.valueOf(0), null, 2, null);
            Class<?> modifier = Class.forName("androidx.compose.ui.Modifier");
            drawWithContent = Class.forName("androidx.compose.ui.draw.DrawModifierKt").getMethod("drawWithContent", modifier, Class.forName("kotlin.jvm.functions.Function1"));
            nativeCanvas = Class.forName("androidx.compose.ui.graphics.AndroidCanvas_androidKt").getMethod("getNativeCanvas", Class.forName("androidx.compose.ui.graphics.Canvas"));
            return true;
        } catch (Throwable error) {
            failed = true;
            Log.w(DjSource.TAG, "mini DJ visuals unavailable " + error);
            return false;
        }
    }

    static void setLive(boolean value) {
        if (!ready()) {
            return;
        }
        live = value;
        try {
            Object current = DjReflect.call(liveState, "getValue");
            if (!Boolean.valueOf(value).equals(current)) {
                DjReflect.call(liveState, "setValue", Boolean.valueOf(value));
            }
        } catch (Throwable ignored) {
        }
        if (value) {
            loop();
        }
    }

    static boolean readLive() {
        if (!ready()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(DjReflect.call(liveState, "getValue"));
        } catch (Throwable error) {
            return false;
        }
    }

    private static void readTick() {
        try {
            DjReflect.call(tickState, "getValue");
        } catch (Throwable ignored) {
        }
    }

    private static void loop() {
        if (looping || !com.music.spotui.lyrics.SpicyPerformance.analyze()) {
            return;
        }
        looping = true;
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            public void doFrame(long frameTimeNanos) {
                long now = SystemClock.uptimeMillis();
                if (!live || !com.music.spotui.lyrics.SpicyPerformance.analyze() || now - lastDraw > 800 || !playing()) {
                    looping = false;
                    return;
                }
                if (now - lastFrame >= 32) {
                    lastFrame = now;
                    try {
                        DjReflect.call(tickState, "setValue", Integer.valueOf(++tick));
                    } catch (Throwable ignored) {
                    }
                }
                Choreographer.getInstance().postFrameCallback(this);
            }
        });
    }

    private static Method isPlaying;

    static boolean playing() {
        try {
            Object player = DjReflect.owner("com.music.spotui.di.SongPlayer");
            if (player == null) {
                return false;
            }
            if (isPlaying == null) {
                isPlaying = player.getClass().getMethod("isPlaying");
            }
            return Boolean.TRUE.equals(isPlaying.invoke(player));
        } catch (Throwable error) {
            return false;
        }
    }

    private static Method method(Object target, String prefix, int params) {
        String key = target.getClass().getName() + "#" + prefix;
        Method cached = METHODS.get(key);
        if (cached != null) {
            return cached;
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                for (Method m : i.getMethods()) {
                    if (m.getName().startsWith(prefix) && m.getParameterTypes().length == params) {
                        METHODS.put(key, m);
                        return m;
                    }
                }
            }
        }
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().startsWith(prefix) && m.getParameterTypes().length == params) {
                m.setAccessible(true);
                METHODS.put(key, m);
                return m;
            }
        }
        return null;
    }

    interface Painter {
        void paint(Canvas canvas, float w, float h, float density);
    }

    static Object wrap(Object modifier, final boolean replace, final Painter painter, final Context context) {
        if (modifier == null || !ready()) {
            return modifier;
        }
        try {
            final float density = context.getResources().getDisplayMetrics().density;
            Object fn = DjReflect.function("Function1", args -> {
                Object scope = args[0];
                boolean on = false;
                try {
                    on = Boolean.TRUE.equals(DjReflect.call(liveState, "getValue"));
                    if (on) {
                        readTick();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (!on || !replace) {
                        method(scope, "drawContent", 0).invoke(scope);
                    }
                    if (on) {
                        lastDraw = SystemClock.uptimeMillis();
                        if (!looping) {
                            loop();
                        }
                        long size = ((Number) method(scope, "getSize", 0).invoke(scope)).longValue();
                        float w = Float.intBitsToFloat((int) (size >>> 32));
                        float h = Float.intBitsToFloat((int) size);
                        Object drawContext = method(scope, "getDrawContext", 0).invoke(scope);
                        Object composeCanvas = method(drawContext, "getCanvas", 0).invoke(drawContext);
                        Canvas canvas = (Canvas) nativeCanvas.invoke(null, composeCanvas);
                        painter.paint(canvas, w, h, density);
                    }
                } catch (Throwable error) {
                    Log.w(DjSource.TAG, "mini DJ draw failed " + error);
                }
                return DjReflect.unit();
            });
            return drawWithContent.invoke(null, modifier, fn);
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "mini DJ wrap failed " + error);
            return modifier;
        }
    }

    /** The mini player's own corner radius, so the border follows round, pill and square players. */
    private static float corner(float w, float h, float density) {
        try {
            return com.music.spotui.stream.LookUi.miniCornerPx(w, h, density);
        } catch (Throwable error) {
            return Math.min(h / 2f, 10 * density);
        }
    }

    /**
     * The border while a vibe is on: a soft glow and a thin line in the vibe's colours that drift
     * slowly along the edge, without the dark rim of the plain DJ border.
     */
    private static void vibeLines(Canvas canvas, float w, float h, float density, float corner, int[] colors) {
        int count = colors.length;
        int[] loop = new int[count + 1];
        System.arraycopy(colors, 0, loop, 0, count);
        loop[count] = colors[0];
        LinearGradient shader = new LinearGradient(0, 0, w, 0, loop, null, Shader.TileMode.MIRROR);
        float shift = (SystemClock.uptimeMillis() % 12000L) / 12000f * w * 2f;
        MATRIX.setTranslate(shift, 0);
        shader.setLocalMatrix(MATRIX);
        PAINT.setPathEffect(null);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeJoin(Paint.Join.ROUND);
        PAINT.setShader(shader);
        float[] widths = {4.6f, 2.6f, 1.3f};
        int[] alphas = {46, 92, 235};
        for (int pass = 0; pass < widths.length; pass++) {
            float width = widths[pass] * density;
            float inset = Math.max(width / 2f, 0.9f * density);
            RECT.set(inset, inset, w - inset, h - inset);
            PAINT.setStrokeWidth(width);
            PAINT.setAlpha(alphas[pass]);
            float r = Math.max(0, corner - inset * 0.5f);
            canvas.drawRoundRect(RECT, r, r, PAINT);
        }
        PAINT.setShader(null);
        PAINT.setAlpha(255);
    }

    private static void frameLines(Canvas canvas, float w, float h, float density, float corner, float glow) {
        int[] colors = vibe;
        if (colors != null && colors.length > 0) {
            vibeLines(canvas, w, h, density, corner, colors);
            return;
        }
        float rim = 3.2f * density;
        RECT.set(rim / 2, rim / 2, w - rim / 2, h - rim / 2);
        PAINT.setPathEffect(null);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setShader(new LinearGradient(0, 0, 0, h, new int[] {0xff6e0e1a, 0xff2a0508, 0xff4c0a12}, new float[] {0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        PAINT.setAlpha(255);
        PAINT.setStrokeWidth(rim);
        canvas.drawRoundRect(RECT, corner, corner, PAINT);
        float inset = 1.5f * density;
        RECT.set(inset, inset, w - inset, h - inset);
        PAINT.setShader(new LinearGradient(0, 0, w, 0, new int[] {0xff7a0f1c, 0xffff3b4a, 0xffff7a80, 0xffff3b4a, 0xff7a0f1c}, null, Shader.TileMode.CLAMP));
        PAINT.setAlpha((int) (170 + 85 * glow));
        PAINT.setStrokeWidth(1.2f * density);
        canvas.drawRoundRect(RECT, corner - inset * 0.5f, corner - inset * 0.5f, PAINT);
        float shade = 3.4f * density;
        RECT.set(shade, shade, w - shade, h - shade);
        PAINT.setShader(null);
        PAINT.setColor(0xff12040a);
        PAINT.setAlpha(170);
        PAINT.setStrokeWidth(density);
        canvas.drawRoundRect(RECT, Math.max(0, corner - shade * 0.6f), Math.max(0, corner - shade * 0.6f), PAINT);
        float glint = 30 * density;
        PAINT.setStrokeCap(Paint.Cap.ROUND);
        PAINT.setStrokeWidth(1.4f * density);
        int a = (int) (150 + 80 * glow);
        PAINT.setShader(new LinearGradient(corner, inset, corner + glint, inset, 0xfffff0f1, 0x00ff3b4a, Shader.TileMode.CLAMP));
        PAINT.setAlpha(a);
        canvas.drawLine(corner * 0.8f, inset, corner + glint, inset, PAINT);
        PAINT.setShader(new LinearGradient(w - corner, inset, w - corner - glint, inset, 0xfffff0f1, 0x00ff3b4a, Shader.TileMode.CLAMP));
        canvas.drawLine(w - corner * 0.8f, inset, w - corner - glint, inset, PAINT);
        PAINT.setShader(null);
        PAINT.setAlpha(255);
    }

    static void outer(Canvas canvas, float w, float h, float density) {
        PAINT.setStrokeJoin(Paint.Join.ROUND);
        frameLines(canvas, w, h, density, corner(w, h, density), 0f);
        PAINT.setAlpha(255);
    }

    static void edge(Canvas canvas, float w, float h, float density) {
        float lv = Math.max(0, Math.min(1, level));
        float corner = Math.min(h / 2f, 16 * density);
        float t = SystemClock.uptimeMillis() / 1000f;
        PAINT.setShader(null);
        PAINT.setPathEffect(null);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeCap(Paint.Cap.ROUND);
        for (int pass = 3; pass >= 1; pass--) {
            float width = density * pass * (2.2f + 4.5f * lv);
            RECT.set(width / 2, width / 2, w - width / 2, h - width / 2);
            PAINT.setStrokeWidth(width);
            PAINT.setColor(DjArt.RED);
            PAINT.setAlpha((int) ((pass == 1 ? 150 : pass == 2 ? 60 : 26) * (0.45f + 0.55f * lv)));
            canvas.drawRoundRect(RECT, corner, corner, PAINT);
        }
        float stroke = density * (1.6f + 2.4f * lv);
        RECT.set(stroke / 2, stroke / 2, w - stroke / 2, h - stroke / 2);
        PATH.reset();
        PATH.addRoundRect(RECT, corner, corner, Path.Direction.CW);
        float perimeter = 2 * (w + h);
        float dash = perimeter * (0.10f + 0.22f * lv);
        float speed = density * (90 + 420 * lv);
        PAINT.setPathEffect(new DashPathEffect(new float[] {dash, perimeter / 2 - dash}, -(t * speed) % perimeter));
        PAINT.setShader(new LinearGradient(0, 0, w, 0, new int[] {0xffff3b4a, 0xffff8a5c, 0xffff3b4a}, null, Shader.TileMode.MIRROR));
        PAINT.setStrokeWidth(stroke);
        PAINT.setAlpha(255);
        canvas.drawPath(PATH, PAINT);
        PAINT.setShader(null);
        PAINT.setPathEffect(null);
        PAINT.setAlpha(255);
    }

    static void badge(Canvas canvas, float w, float h, float density) {
        float r = Math.max(7 * density, Math.min(w, h) * 0.22f);
        float cx = w - r * 1.02f;
        float cy = h - r * 1.02f;
        PAINT.setShader(null);
        PAINT.setPathEffect(null);
        PAINT.setStyle(Paint.Style.FILL);
        PAINT.setColor(0xff14080a);
        canvas.drawCircle(cx, cy, r, PAINT);
        int[] colors = vibe;
        int tone = colors != null && colors.length > 0 ? colors[0] : DjArt.RED;
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeWidth(density);
        PAINT.setColor((tone & 0x00ffffff) | 0xaa000000);
        canvas.drawCircle(cx, cy, r - density / 2, PAINT);
        DjArt.ring(canvas, PAINT, cx, cy, r * 0.58f, SystemClock.uptimeMillis() / 1000f, Math.max(0.3f, level), tone);
        PAINT.setAlpha(255);
    }
}
