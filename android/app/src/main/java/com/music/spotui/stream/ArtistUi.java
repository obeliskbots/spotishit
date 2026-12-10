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
import android.graphics.Paint;
import android.graphics.Path;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function3;

/** Framework component for artist ui. */
public final class ArtistUi {
    static final int COLLAPSED = 5;
    static final int EXPANDED = 10;
    static final int BADGE = 0xff1ed760;
    static final int LOBES = 10;
    private static final Map<String, Object> STATES = new LinkedHashMap<>();
    private static final class Ink {
        static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
        static final Path PATH = new Path();
    }
    private static Object badgeDraw;

    private ArtistUi() { }

    public static int first(int size) { return Math.min(size, COLLAPSED); }

    static int extra(int size, boolean open) { return open ? Math.max(0, Math.min(size, EXPANDED) - COLLAPSED) : 0; }

    static String label(boolean open) { return open ? "Show less" : "See more"; }

    static float radius(float base, double angle) { return (float) (base * (0.92 + 0.08 * Math.cos(LOBES * angle))); }

    private static final java.util.Map<String, Method> METHODS = new java.util.concurrent.ConcurrentHashMap<>();
    private static Object modifierCompanion;

    /**
     * Invokes a static Compose builder, remembering the method once it has accepted the arguments.
     * The artist list asks for the same handful of builders while it composes its rows, so the
     * class and method scan only runs for a signature the process has not used yet.
     */
    private static Object stat(String type, String name, Object... args) throws Exception {
        String key = type + "#" + name + "/" + args.length;
        Method cached = METHODS.get(key);
        if (cached != null) {
            try { return cached.invoke(null, args); } catch (IllegalArgumentException ignored) { METHODS.remove(key); }
        }
        for (Method method : Class.forName(type).getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == args.length) {
                try { Object result = method.invoke(null, args); METHODS.putIfAbsent(key, method); return result; } catch (IllegalArgumentException ignored) { }
            }
        }
        throw new NoSuchMethodException(type + "." + name);
    }

    private static Object companion() throws Exception {
        if (modifierCompanion == null) modifierCompanion = Class.forName("androidx.compose.ui.Modifier").getField("Companion").get(null);
        return modifierCompanion;
    }

    private static Object unit() {
        return kotlin.Unit.INSTANCE;
    }

    public static Object badge(Object original) {
        try {
            if (badgeDraw == null) {
                badgeDraw = new Function1<Object, Object>() {
                    @Override public Object invoke(Object scope) { drawBadge(scope); return unit(); }
                };
            }
            Object sized = stat("androidx.compose.foundation.layout.SizeKt", "size-3ABfNKs", companion(), 18f);
            return stat("androidx.compose.ui.draw.DrawModifierKt", "drawBehind", sized, badgeDraw);
        } catch (Throwable error) {
            return original;
        }
    }

    static void drawBadge(Object scope) {
        try {
            Canvas canvas = PlaybackPlaylistBar.canvas(scope);
            float[] size = PlaybackPlaylistBar.size(scope);
            float w = size[0], h = size[1], cx = w / 2f, cy = h / 2f, base = Math.min(w, h) / 2f;
            synchronized (Ink.PATH) {
                Ink.PATH.reset();
                int steps = 120;
                for (int i = 0; i <= steps; i++) {
                    double angle = 2 * Math.PI * i / steps;
                    float r = radius(base, angle);
                    float x = cx + (float) (r * Math.sin(angle)), y = cy - (float) (r * Math.cos(angle));
                    if (i == 0) Ink.PATH.moveTo(x, y); else Ink.PATH.lineTo(x, y);
                }
                Ink.PATH.close();
                Ink.PAINT.setStyle(Paint.Style.FILL);
                Ink.PAINT.setColor(BADGE);
                canvas.drawPath(Ink.PATH, Ink.PAINT);
                float s = Math.min(w, h);
                Ink.PATH.reset();
                Ink.PATH.moveTo(cx - 0.21f * s, cy + 0.02f * s);
                Ink.PATH.lineTo(cx - 0.06f * s, cy + 0.16f * s);
                Ink.PATH.lineTo(cx + 0.22f * s, cy - 0.13f * s);
                Ink.PAINT.setStyle(Paint.Style.STROKE);
                Ink.PAINT.setStrokeWidth(0.11f * s);
                Ink.PAINT.setStrokeCap(Paint.Cap.ROUND);
                Ink.PAINT.setStrokeJoin(Paint.Join.ROUND);
                Ink.PAINT.setColor(0xffffffff);
                canvas.drawPath(Ink.PATH, Ink.PAINT);
            }
        } catch (Throwable ignored) { }
    }

    static String key(List<?> list) {
        Object head = list.isEmpty() ? null : list.get(0);
        if (head == null) return "none";
        for (String name : new String[] {"getId", "getUri", "getUrl"}) {
            try { return name + ":" + head.getClass().getMethod(name).invoke(head); } catch (Throwable ignored) { }
        }
        return "identity:" + System.identityHashCode(head);
    }

    private static Object state(String key) throws Exception {
        synchronized (STATES) {
            Object state = STATES.get(key);
            if (state == null) {
                state = stat("androidx.compose.runtime.SnapshotStateKt", "mutableStateOf", Boolean.FALSE,
                        stat("androidx.compose.runtime.SnapshotStateKt", "structuralEqualityPolicy"));
                STATES.put(key, state);
                while (STATES.size() > 16) STATES.remove(STATES.keySet().iterator().next());
            }
            return state;
        }
    }

    public static void more(Object scope, List<?> list, Object rows) {
        if (scope == null || list == null || rows == null || list.size() <= COLLAPSED) return;
        try {
            final Object state = state(key(list));
            final int size = list.size();
            Function3<Object, Object, Object, Object> content = new Function3<Object, Object, Object, Object>() {
                @Override public Object invoke(Object itemScope, Object composer, Object changed) {
                    try { item(itemScope, composer, state, size, rows); } catch (Throwable error) { throw new RuntimeException(error); }
                    return unit();
                }
            };
            Method item = Class.forName("androidx.compose.foundation.lazy.LazyListScope")
                    .getMethod("item", Object.class, Object.class, Class.forName("kotlin.jvm.functions.Function3"));
            item.invoke(scope, "artist-popular-more", null, content);
        } catch (Throwable ignored) { }
    }

    private static void item(Object itemScope, Object composer, Object state, int size, Object rows) throws Exception {
        final boolean open = Boolean.TRUE.equals(PlaybackReflect.value(state));
        Object fill = stat("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", companion(), 0f, 1, null);
        Object animated = stat("androidx.compose.animation.AnimationModifierKt", "animateContentSize$default", fill, null, null, 3, null);
        Object arrangement = Class.forName("androidx.compose.foundation.layout.Arrangement").getField("INSTANCE").get(null);
        Object top = arrangement.getClass().getMethod("getTop").invoke(arrangement);
        Object alignment = alignment("getStart");
        Function3<Object, Object, Object, Object> column = new Function3<Object, Object, Object, Object>() {
            @Override public Object invoke(Object columnScope, Object inner, Object changed) {
                try {
                    PlaybackReflect.call(inner, "startReplaceGroup", open ? 0x6a710001 : 0x6a710002);
                    int count = extra(size, open);
                    Method invoke = rows.getClass().getMethod("invoke", Object.class, Object.class, Object.class, Object.class);
                    for (int i = 0; i < count; i++) invoke.invoke(rows, itemScope, COLLAPSED + i, inner, 0);
                    PlaybackReflect.call(inner, "endReplaceGroup");
                    button(inner, state, open);
                } catch (Throwable error) { throw new RuntimeException(error); }
                return unit();
            }
        };
        stat("androidx.compose.foundation.layout.ColumnKt", "Column", animated, top, alignment, column, composer, 0, 0);
    }

    private static Object alignment(String name) throws Exception {
        Object companion = Class.forName("androidx.compose.ui.Alignment").getField("Companion").get(null);
        return companion.getClass().getMethod(name).invoke(companion);
    }

    private static long sp(float value) { return 0x100000000L | (Float.floatToRawIntBits(value) & 0xFFFFFFFFL); }

    static float nameSp(String name) {
        int n = name == null ? 0 : name.codePointCount(0, name.length());
        return n <= 20 ? 42f : n <= 30 ? 36f : 30f;
    }

    public static long nameSize(String name) { return sp(nameSp(name)); }

    public static long nameLine(long size) { return sp(Float.intBitsToFloat((int) size) * 1.08f); }

    private static long themed(String name) {
        try { return ((Number) stat("com.music.spotui.ui.theme.ColorKt", name)).longValue(); }
        catch (Throwable ignored) { return 0xffffffff00000000L; }
    }

    private static void button(Object composer, Object state, boolean open) throws Exception {
        Object fill = stat("androidx.compose.foundation.layout.SizeKt", "fillMaxWidth$default", companion(), 0f, 1, null);
        Object outer = stat("androidx.compose.foundation.layout.PaddingKt", "padding-VpY3zN4", fill, 0f, 12f);
        Object shape = stat("androidx.compose.foundation.shape.RoundedCornerShapeKt", "RoundedCornerShape", 50);
        Function0<Object> toggle = new Function0<Object>() {
            @Override public Object invoke() {
                try { PlaybackReflect.call(state, "setValue", !Boolean.TRUE.equals(PlaybackReflect.value(state))); } catch (Throwable ignored) { }
                return unit();
            }
        };
        Object pill = stat("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", companion(), 34f);
        pill = stat("androidx.compose.foundation.BorderKt", "border-xT4_qwU", pill, 1f, themed("getZiroTextSecondary"), shape);
        pill = stat("androidx.compose.ui.draw.ClipKt", "clip", pill, shape);
        pill = stat("androidx.compose.foundation.ClickableKt", "clickable-XHw0xAI$default", pill, true, null, null, toggle, 6, null);
        final Object pillModifier = stat("androidx.compose.foundation.layout.PaddingKt", "padding-VpY3zN4", pill, 18f, 0f);
        final Object center = alignment("getCenter");
        Function3<Object, Object, Object, Object> inside = new Function3<Object, Object, Object, Object>() {
            @Override public Object invoke(Object boxScope, Object inner, Object changed) {
                try {
                    Function3<Object, Object, Object, Object> label = new Function3<Object, Object, Object, Object>() {
                        @Override public Object invoke(Object scope, Object deepest, Object flags) {
                            try {
                                Object companion = Class.forName("androidx.compose.ui.text.font.FontWeight").getField("Companion").get(null);
                                Object bold = companion.getClass().getMethod("getBold").invoke(companion);
                                stat("androidx.compose.material3.TextKt", "Text--4IGK_g", label(open), companion(), themed("getZiroTextPrimary"), sp(13f),
                                        null, bold, null, 0L, null, null, 0L, 0, false, 0, 0, null, null, deepest, 0, 0, 0x1ffd0);
                            } catch (Throwable error) { throw new RuntimeException(error); }
                            return unit();
                        }
                    };
                    stat("androidx.compose.foundation.layout.BoxKt", "Box", pillModifier, center, false, label, inner, 0, 0);
                } catch (Throwable error) { throw new RuntimeException(error); }
                return unit();
            }
        };
        stat("androidx.compose.foundation.layout.BoxKt", "Box", outer, center, false, inside, composer, 0, 0);
    }
}
