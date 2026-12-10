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
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import androidx.compose.foundation.CanvasKt;
import androidx.compose.foundation.layout.SizeKt;
import androidx.compose.runtime.Composer;
import androidx.compose.runtime.MutableFloatState;
import androidx.compose.runtime.PrimitiveSnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.compose.ui.graphics.AndroidCanvas_androidKt;
import androidx.compose.ui.graphics.drawscope.DrawScope;
import androidx.compose.ui.unit.LayoutDirection;
import java.lang.reflect.Method;
import kotlin.Unit;
import kotlin.jvm.functions.Function3;
import org.json.JSONObject;

/** Framework component for seek style. */
public final class SeekStyle {
    static final int MODE = 0, HEIGHT = 1, DENSITY = 2, OPACITY = 3, HANDLE = 4, SIZE = 5, COLOR = 6, END_COLOR = 7, END_DOT = 8;
    static final int LINE = 0, DOTS = 1, WIDE_DOTS = 2, SEGMENTS = 3, WAVE = 4;
    static final int DOT = 0, PILL = 1, RING = 2, DIAMOND = 3, NONE = 4;
    static final String[] MODES = {"Line", "Dots", "Wide dots", "Segments", "Waveform"};
    static final String[] HANDLES = {"Circle", "Pill", "Ring", "Diamond", "None"};
    static final String[] COLORS = {"Theme accent", "White", "Pink", "Mint", "Blue", "Gold", "Lilac"};
    static final int[] PALETTE = {0, 0xffffffff, 0xffff9ecb, 0xff78f2c1, 0xff80c4ff, 0xffffcf79, 0xffc5aaff};
    private static final String[] KEYS = {"mode", "height", "density", "opacity", "handle", "size", "color", "end", "dot"};
    private static final int[] LOW = {0, 2, 10, 15, 0, 6, 0, 0, 0};
    private static final int[] HIGH = {4, 22, 64, 85, 4, 24, COLORS.length - 1, COLORS.length, 1};
    static final Style DEFAULT = preset("Fine line", LINE, 3, 30, 35, DOT, 9, 1, 0, 0);
    static final Style WAVEFORM = preset("Waveform", WAVE, 20, 42, 36, PILL, 19, 4, 7, 0);
    static final Style[] PRESETS = {
        DEFAULT,
        preset("Capsule", LINE, 14, 30, 34, PILL, 20, 0, 0, 0),
        preset("Dots", DOTS, 7, 28, 38, RING, 13, 0, 0, 0),
        preset("Wide dots", WIDE_DOTS, 11, 15, 38, DOT, 14, 2, 0, 0),
        preset("Segments", SEGMENTS, 8, 16, 40, DIAMOND, 12, 3, 0, 0),
        WAVEFORM,
        preset("Prism", LINE, 7, 30, 32, RING, 13, 2, 5, 1),
        preset("Minimal", LINE, 2, 30, 30, NONE, 8, 1, 0, 0),
        preset("Peaks", WAVE, 15, 26, 30, DIAMOND, 13, 5, 0, 0)
    };
    private static Style active = DEFAULT;
    private static MutableFloatState revision;
    private static Method height, width, fraction, dragging;
    private static Painter live;

    private SeekStyle() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_seek_style", 0); }

    static void init(Context c) {
        if (revision == null) revision = PrimitiveSnapshotStateKt.mutableFloatStateOf(0);
        try {
            String value = prefs(c).getString("active", "");
            active = value.isEmpty() ? DEFAULT : parse(new JSONObject(value));
        } catch (Exception invalid) { active = DEFAULT; }
    }

    static Style current() {
        if (revision != null) revision.getFloatValue();
        return active;
    }

    static boolean apply(Context c, Style value) {
        Style saved = value.copy(value.name);
        if (!prefs(c).edit().putString("active", saved.json().toString()).commit()) return false;
        active = saved;
        if (revision != null) revision.setFloatValue(revision.getFloatValue() + 1);
        return true;
    }

    public static boolean custom() {
        return !com.music.spotui.desk.Desk.isActive();
    }

    static Style preset(String name, int... values) { return new Style(name, values); }

    static Style parse(JSONObject json) {
        Style style = DEFAULT.copy(json.optString("name", "Custom"));
        for (int i = 0; i < KEYS.length; i++) style.set(i, json.optInt(KEYS[i], style.v[i]));
        style.skin = SeekSkin.restore(json.optString("skin", ""));
        return style;
    }

    static final class Style {
        final String name;
        final int[] v;
        SeekSkin skin;

        Style(String name, int[] values) {
            String trimmed = name.trim();
            this.name = trimmed.isEmpty() ? "Custom" : trimmed.substring(0, Math.min(32, trimmed.length()));
            v = values.clone();
        }

        Style copy(String name) { Style next = new Style(name, v); next.skin = skin; return next; }
        void set(int key, int value) { v[key] = Math.max(LOW[key], Math.min(HIGH[key], value)); }
        JSONObject json() {
            try {
                JSONObject data = new JSONObject().put("name", name);
                for (int i = 0; i < KEYS.length; i++) data.put(KEYS[i], v[i]);
                if (skin != null) data.put("skin", skin.encoded);
                return data;
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
    }

    public static final Function3<Object, Composer, Integer, Unit> TRACK = (state, composer, changed) -> draw(false, state, composer);
    public static final Function3<Object, Composer, Integer, Unit> THUMB = (state, composer, changed) -> draw(true, state, composer);

    private static Unit draw(boolean thumb, Object state, Composer composer) {
        try {
            Style style = current();
            if (height == null) height = SizeKt.class.getMethod("height-3ABfNKs", Modifier.class, float.class);
            if (width == null) width = SizeKt.class.getMethod("width-3ABfNKs", Modifier.class, float.class);
            if (fraction == null) fraction = state.getClass().getMethod("getCoercedValueAsFraction$material3_release");
            if (style.skin != null && dragging == null) dragging = state.getClass().getMethod("isDragging$material3_release");
            if (live == null) live = new Painter();
            Modifier m = (Modifier) height.invoke(null, Modifier.Companion, 26f);
            m = thumb ? (Modifier) width.invoke(null, m, style.skin == null ? 26f : 30f) : SizeKt.fillMaxWidth(m, 1f);
            CanvasKt.Canvas(m, scope -> {
                try {
                    long size = LookUi.size(scope);
                    float w = LookUi.width(size), h = LookUi.height(size);
                    Canvas canvas = AndroidCanvas_androidKt.getNativeCanvas(scope.getDrawContext().getCanvas());
                    if (thumb) live.thumb(canvas, style, w / 2, h / 2, LookUi.density,
                            style.skin != null && (Boolean) dragging.invoke(state));
                    else live.track(canvas, style, w, h / 2, (Float) fraction.invoke(state), LookUi.density,
                            scope.getDrawContext().getLayoutDirection() == LayoutDirection.Rtl);
                } catch (Exception ignored) { }
                return Unit.INSTANCE;
            }, composer, 0);
        } catch (Exception failure) {
            android.util.Log.w("SeekStyle", "Drawing unavailable", failure);
        }
        return Unit.INSTANCE;
    }

    static int color(int choice) { return choice == 0 ? ThemeStore.map(ThemeStore.DEFAULT[6]) : PALETTE[choice]; }

    static final class Painter {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path diamond = new Path();
        private final Paint pixels = new Paint();
        private final Rect source = new Rect();
        private final RectF target = new RectF();

        private void sprite(Canvas canvas, SeekSkin skin, int start, int span, float left, float right, float y, float density) {
            source.set(start, 0, start + span, SeekSkin.HEIGHT);
            float half = SeekSkin.HEIGHT * density / 2;
            target.set(left, y - half, right, y + half);
            canvas.drawBitmap(skin.bitmap, source, target, pixels);
        }

        void track(Canvas canvas, Style style, float width, float center, float progress, float density, boolean rtl) {
            if (width <= 0) return;
            int saved = canvas.save();
            if (rtl) { canvas.translate(width, 0); canvas.scale(-1, 1); }
            if (style.skin != null) {
                sprite(canvas, style.skin, 0, SeekSkin.TRACK_WIDTH, 0, width, center, density);
                canvas.restoreToCount(saved);
                return;
            }
            int mode = style.v[MODE];
            float cut = width * Math.max(0, Math.min(1, progress));
            float height = style.v[HEIGHT] * density;
            paint.setColor(Math.round(255 * style.v[OPACITY] / 100f) << 24 | 0x00ffffff);
            shapes(canvas, mode, style.v[DENSITY], width, center, height);
            int from = color(style.v[COLOR]);
            int to = style.v[END_COLOR] == 0 ? from : color(style.v[END_COLOR] - 1);
            paint.setColor(from);
            if (from != to) paint.setShader(new LinearGradient(0, 0, width, 0, from, to, Shader.TileMode.CLAMP));
            int clipping = canvas.save();
            canvas.clipRect(0, center - height, cut, center + height);
            shapes(canvas, mode, style.v[DENSITY], width, center, height);
            canvas.restoreToCount(clipping);
            paint.setShader(null);
            if (style.v[END_DOT] != 0) canvas.drawCircle(width - 2 * density, center, 1.7f * density, paint);
            canvas.restoreToCount(saved);
        }

        private void shapes(Canvas canvas, int mode, int count, float width, float center, float height) {
            if (mode == LINE) {
                canvas.drawRoundRect(0, center - height / 2, width, center + height / 2, height / 2, height / 2, paint);
                return;
            }
            float stride = width / count;
            for (int i = 0; i < count; i++) {
                float x = (i + .5f) * stride;
                if (mode == DOTS) {
                    canvas.drawCircle(x, center, Math.min(height * .5f, stride * .31f), paint);
                    continue;
                }
                float barWidth = stride * (mode == WIDE_DOTS ? .72f : mode == SEGMENTS ? .88f : .48f);
                float h = mode == WAVE ? height * wave(i, count) : height;
                float radius = mode == SEGMENTS ? Math.min(2, barWidth / 2) : Math.min(barWidth, h) / 2;
                canvas.drawRoundRect(x - barWidth / 2, center - h / 2, x + barWidth / 2, center + h / 2, radius, radius, paint);
            }
        }

        void thumb(Canvas canvas, Style style, float x, float y, float density, boolean pressed) {
            if (style.skin != null) {
                int start = pressed && style.skin.bitmap.getWidth() == SeekSkin.FULL_WIDTH ? SeekSkin.PRESSED : SeekSkin.HANDLE;
                float half = SeekSkin.HANDLE_WIDTH * density / 2;
                sprite(canvas, style.skin, start, SeekSkin.HANDLE_WIDTH, x - half, x + half, y, density);
                return;
            }
            int handle = style.v[HANDLE];
            if (handle == NONE) return;
            float r = style.v[SIZE] * density / 2;
            paint.setColor(color(style.v[COLOR]));
            if (handle == RING) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.min(2 * density, r / 2));
                canvas.drawCircle(x, y, r - paint.getStrokeWidth() / 2, paint);
                paint.setStyle(Paint.Style.FILL);
            } else if (handle == PILL) {
                canvas.drawRoundRect(x - r * .58f, y - r, x + r * .58f, y + r, r, r, paint);
            } else if (handle == DIAMOND) {
                diamond.rewind();
                diamond.moveTo(x, y - r); diamond.lineTo(x + r, y); diamond.lineTo(x, y + r); diamond.lineTo(x - r, y); diamond.close();
                canvas.drawPath(diamond, paint);
            } else canvas.drawCircle(x, y, r, paint);
        }
    }

    static float wave(int i, int count) {
        double position = (i + .5) / count;
        double pulse = Math.abs(Math.sin(i * 1.73) * Math.cos(i * .39));
        double envelope = .3 + .7 * Math.sin(Math.PI * position);
        return (float) (.16 + .84 * pulse * envelope);
    }
}
