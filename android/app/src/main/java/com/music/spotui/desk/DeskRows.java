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

package com.music.spotui.desk;

import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Framework component for desk rows. */
public final class DeskRows {
    private static final int KEY_INDEX = 0x5d35a001;
    private static final int KEY_TAIL = 0x5d35a002;
    private static final int KEY_HEAD = 0x5d35a003;
    private static Method text;
    private static Method weight;
    private static Method width;
    private static Method padding;
    private static Method alignBox;
    private static Method start;
    private static Method end;
    private static Object companion;
    private static Object rowScope;
    private static boolean broken;

    private DeskRows() {
    }

    public static void index(Object lambda, Object scope, Object composer) {
        group(composer, KEY_INDEX, true);
        try {
            if (Desk.isActive() && !broken && prepare()) {
                int index = intField(lambda, "$index");
                boolean current = boolField(lambda, "$isCurrent");
                Object mod = width.invoke(null, companion, Float.valueOf(36f));
                emit(String.valueOf(index + 1), mod, current ? DeskKit.brand : DeskKit.sub, 14f, 3, composer);
            }
        } catch (Throwable error) {
            fail(error);
        }
        group(composer, KEY_INDEX, false);
    }

    public static void tail(Object lambda, Object scope, Object composer) {
        group(composer, KEY_TAIL, true);
        try {
            if (Desk.isActive() && !broken && prepare() && wide()) {
                Object song = field(lambda, "$song");
                String album = DeskKit.str(DeskKit.call(song, "getAlbum"));
                int ms = DeskKit.num(DeskKit.call(song, "getDurationMs"));
                Object pad = padding.invoke(null, companion, Float.valueOf(16f), Float.valueOf(0f), Float.valueOf(12f), Float.valueOf(0f));
                Object albumMod = weight.invoke(scope != null ? scope : rowScope, pad, Float.valueOf(0.8f), Boolean.TRUE);
                emit(album, albumMod, DeskKit.sub, 13f, 5, composer);
                Object timeMod = width.invoke(null, companion, Float.valueOf(52f));
                emit(ms > 0 ? DeskKit.time(ms) : "", timeMod, DeskKit.sub, 13f, 6, composer);
            }
        } catch (Throwable error) {
            fail(error);
        }
        group(composer, KEY_TAIL, false);
    }

    private static Method row;
    private static Method box;
    private static Method background;
    private static Method fillWidth;
    private static Method height;
    private static Object rectangle;

    public static void header(Object composer) {
        header(composer, false);
    }

    public static void playlistHeader(Object composer) {
        header(composer, true);
    }

    private static void header(Object composer, final boolean playlist) {
        group(composer, KEY_HEAD, true);
        try {
            if (Desk.isActive() && !broken && prepare() && wide()) {
                if (row == null) {
                    Class<?> mod = Class.forName("androidx.compose.ui.Modifier");
                    Class<?> f3 = Class.forName("kotlin.jvm.functions.Function3");
                    Class<?> comp = Class.forName("androidx.compose.runtime.Composer");
                    row = Class.forName("androidx.compose.foundation.layout.RowKt").getMethod("Row", mod,
                            Class.forName("androidx.compose.foundation.layout.Arrangement$Horizontal"),
                            Class.forName("androidx.compose.ui.Alignment$Vertical"), f3, comp, int.class, int.class);
                    box = Class.forName("androidx.compose.foundation.layout.BoxKt").getMethod("Box", mod, comp, int.class);
                    Class<?> shape = Class.forName("androidx.compose.ui.graphics.Shape");
                    background = Class.forName("androidx.compose.foundation.BackgroundKt").getMethod("background-bw27NRU", mod, long.class, shape);
                    rectangle = Class.forName("androidx.compose.ui.graphics.RectangleShapeKt").getMethod("getRectangleShape").invoke(null);
                    Class<?> size = Class.forName("androidx.compose.foundation.layout.SizeKt");
                    fillWidth = DeskKit.method(size, "fillMaxWidth$default", 4);
                    height = size.getMethod("height-3ABfNKs", mod, float.class);
                }
                Object full = fillWidth.invoke(null, companion, Float.valueOf(0f), Integer.valueOf(1), null);
                Object padded = padding.invoke(null, full, Float.valueOf(16f), Float.valueOf(14f), Float.valueOf(16f), Float.valueOf(6f));
                kotlin.jvm.functions.Function3<Object, Object, Object, Object> content = new kotlin.jvm.functions.Function3<Object, Object, Object, Object>() {
                    public Object invoke(Object scope, Object c, Object changed) {
                        try {
                            emit("#", width.invoke(null, companion, Float.valueOf(36f)), DeskKit.sub, 13f, 3, c);
                            Object titleMod = weight.invoke(scope, padding.invoke(null, companion, Float.valueOf(playlist ? 69f : 49f), Float.valueOf(0f), Float.valueOf(0f), Float.valueOf(0f)), Float.valueOf(1f), Boolean.TRUE);
                            emit("Title", titleMod, DeskKit.sub, 13f, 5, c);
                            Object albumMod = weight.invoke(scope, padding.invoke(null, companion, Float.valueOf(playlist ? 16f : 38f), Float.valueOf(0f), Float.valueOf(12f), Float.valueOf(0f)), Float.valueOf(0.8f), Boolean.TRUE);
                            emit("Album", albumMod, DeskKit.sub, 13f, 5, c);
                            emit(playlist ? "" : "Time", width.invoke(null, companion, Float.valueOf(52f)), DeskKit.sub, 13f, 6, c);
                            emit("", width.invoke(null, companion, Float.valueOf(playlist ? 84f : 40f)), DeskKit.sub, 13f, 6, c);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw DeskHost.unchecked(e.getCause());
                        } catch (Exception e) {
                            throw DeskHost.unchecked(e);
                        }
                        return DeskKit.unit();
                    }
                };
                row.invoke(null, padded, null, null, content, composer, Integer.valueOf(0), Integer.valueOf(6));
                Object line = height.invoke(null, padding.invoke(null, fillWidth.invoke(null, companion, Float.valueOf(0f), Integer.valueOf(1), null), Float.valueOf(16f), Float.valueOf(0f), Float.valueOf(16f), Float.valueOf(8f)), Float.valueOf(1f));
                long lineColor = ((long) DeskKit.alpha(DeskKit.text, 0.10f) & 0xffffffffL) << 32;
                box.invoke(null, background.invoke(null, line, Long.valueOf(lineColor), rectangle), composer, Integer.valueOf(0));
            }
        } catch (Throwable error) {
            fail(error);
        }
        group(composer, KEY_HEAD, false);
    }

    private static boolean wide() {
        float widthDp = Desk.centerWidthDp();
        return widthDp >= 620f;
    }

    private static void group(Object composer, int key, boolean open) {
        try {
            if (start == null) {
                start = DeskKit.method(composer.getClass(), "startReplaceGroup", 1);
                end = DeskKit.method(composer.getClass(), "endReplaceGroup", 0);
            }
            if (open) {
                start.invoke(composer, Integer.valueOf(key));
            } else {
                end.invoke(composer);
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw DeskHost.unchecked(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void fail(Throwable error) {
        if (error instanceof java.lang.reflect.InvocationTargetException) {
            throw DeskHost.unchecked(((java.lang.reflect.InvocationTargetException) error).getCause());
        }
        broken = true;
        Log.w(Desk.TAG, "track columns disabled", error);
    }

    private static boolean prepare() throws Exception {
        if (text != null) {
            return true;
        }
        Class<?> mod = Class.forName("androidx.compose.ui.Modifier");
        companion = DeskKit.field(null, "androidx.compose.ui.Modifier", "Companion");
        Class<?> scope = Class.forName("androidx.compose.foundation.layout.RowScope");
        weight = scope.getMethod("weight", mod, float.class, boolean.class);
        rowScope = DeskKit.field(null, "androidx.compose.foundation.layout.RowScopeInstance", "INSTANCE");
        Class<?> size = Class.forName("androidx.compose.foundation.layout.SizeKt");
        width = size.getMethod("width-3ABfNKs", mod, float.class);
        padding = Class.forName("androidx.compose.foundation.layout.PaddingKt").getMethod("padding-qDBjuR0", mod, float.class, float.class, float.class, float.class);
        alignBox = Class.forName("androidx.compose.ui.text.style.TextAlign").getMethod("box-impl", int.class);
        Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
        text = Class.forName("androidx.compose.material3.TextKt").getMethod("Text--4IGK_g", String.class, mod, long.class, long.class,
                Class.forName("androidx.compose.ui.text.font.FontStyle"), Class.forName("androidx.compose.ui.text.font.FontWeight"),
                Class.forName("androidx.compose.ui.text.font.FontFamily"), long.class, Class.forName("androidx.compose.ui.text.style.TextDecoration"),
                Class.forName("androidx.compose.ui.text.style.TextAlign"), long.class, int.class, boolean.class, int.class, int.class, f1,
                Class.forName("androidx.compose.ui.text.TextStyle"), Class.forName("androidx.compose.runtime.Composer"), int.class, int.class, int.class);
        return text != null;
    }

    private static void emit(String value, Object modifier, int color, float sp, int align, Object composer) throws Exception {
        long packedColor = ((long) color & 0xffffffffL) << 32;
        long size = (1L << 32) | (Float.floatToIntBits(sp) & 0xffffffffL);
        int mask = 0x10 | 0x20 | 0x40 | 0x80 | 0x100 | 0x400 | 0x1000 | 0x4000 | 0x8000 | 0x10000;
        text.invoke(null, value, modifier, Long.valueOf(packedColor), Long.valueOf(size), null, null, null, Long.valueOf(0L), null, alignBox.invoke(null, Integer.valueOf(align)), Long.valueOf(0L), Integer.valueOf(2), Boolean.TRUE, Integer.valueOf(1), Integer.valueOf(1), null, null, composer, Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(mask));
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static int intField(Object target, String name) throws Exception {
        Object v = field(target, name);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    private static boolean boolField(Object target, String name) {
        try {
            return Boolean.TRUE.equals(field(target, name));
        } catch (Throwable error) {
            return false;
        }
    }
}
