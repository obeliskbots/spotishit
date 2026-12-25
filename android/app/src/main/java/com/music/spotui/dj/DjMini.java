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
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import androidx.compose.runtime.MutableIntState;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotIntStateKt;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.draw.DrawModifierKt;
import androidx.compose.ui.graphics.drawscope.ContentDrawScope;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.ui.components.ComposeDraw;
import kotlin.Unit;

final class DjMini {
    /** Whether the DJ plays, read by the mini player's drawing and colours. */
    private static final MutableState<Boolean> liveState =
            SnapshotStateKt.mutableStateOf(false, SnapshotStateKt.structuralEqualityPolicy());
    /** Raised for every frame of the live border, so its drawing runs again. */
    private static final MutableIntState tickState = SnapshotIntStateKt.mutableIntStateOf(0);
    private static volatile boolean live;
    private static volatile long lastDraw;
    private static boolean looping;
    private static long lastFrame;
    /**
     * The colours of the current vibe (see com.music.spotui.vibes.VibeAccent), or null when no
     * vibe effect is on. With colours set, the live border, tint and badge use them instead of
     * the AI DJ's own red, so the DJ matches the rest of the decorated player.
     */
    static volatile int[] vibe;
    private static final android.graphics.Matrix MATRIX = new android.graphics.Matrix();
    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RectF RECT = new RectF();

    private DjMini() {
    }

    static void setLive(boolean value) {
        live = value;
        liveState.setValue(value);
        if (value) {
            loop();
        }
    }

    static boolean readLive() {
        return liveState.getValue();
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
                    tickState.setIntValue(tickState.getIntValue() + 1);
                }
                Choreographer.getInstance().postFrameCallback(this);
            }
        });
    }

    static boolean playing() {
        try {
            return SongPlayer.INSTANCE.isPlaying();
        } catch (RuntimeException error) {
            return false;
        }
    }

    interface Painter {
        void paint(Canvas canvas, float w, float h, float density);
    }

    /** The live border around the content of [modifier]. It moves only in the colours of a vibe. */
    static Modifier border(Modifier modifier, Context context) {
        int[] colors = vibe;
        return wrap(modifier, DjMini::outer, context, colors != null && colors.length > 0);
    }

    /** Draws [painter] over the content of [modifier] while the DJ plays, again for every frame when it is [moving]. */
    static Modifier wrap(Modifier modifier, Painter painter, Context context, boolean moving) {
        final float density = context.getResources().getDisplayMetrics().density;
        return DrawModifierKt.drawWithContent(modifier, scope -> {
            scope.drawContent();
            if (liveState.getValue()) {
                if (moving) {
                    tickState.getIntValue();
                }
                draw(scope, painter, density);
            }
            return Unit.INSTANCE;
        });
    }

    private static void draw(ContentDrawScope scope, Painter painter, float density) {
        lastDraw = SystemClock.uptimeMillis();
        loop();
        try {
            painter.paint(ComposeDraw.canvas(scope), ComposeDraw.width(scope), ComposeDraw.height(scope), density);
        } catch (RuntimeException error) {
            Log.w(DjSource.TAG, "mini DJ draw failed " + error);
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
        PAINT.setShader(new LinearGradient(
                0, 0, 0, h,
                new int[] {0xff6e0e1a, 0xff2a0508, 0xff4c0a12},
                new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        PAINT.setAlpha(255);
        PAINT.setStrokeWidth(rim);
        canvas.drawRoundRect(RECT, corner, corner, PAINT);
        float inset = 1.5f * density;
        RECT.set(inset, inset, w - inset, h - inset);
        PAINT.setShader(new LinearGradient(
                0, 0, w, 0,
                new int[] {0xff7a0f1c, 0xffff3b4a, 0xffff7a80, 0xffff3b4a, 0xff7a0f1c},
                null,
                Shader.TileMode.CLAMP));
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
        DjArt.ring(canvas, PAINT, cx, cy, r * 0.58f, SystemClock.uptimeMillis() / 1000f, 0.35f, tone);
        PAINT.setAlpha(255);
    }
}
