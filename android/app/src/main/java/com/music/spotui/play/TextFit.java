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

package com.music.spotui.play;

import android.content.res.Resources;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import com.music.spotui.LookupLog;
import com.music.spotui.stream.LookUi;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Framework component for text fit. */
public final class TextFit {
    static final float TILE_SP = 12f;
    static final float TILE_MAX_SCALE = 1.15f;
    static final float TILE_MIN_RATIO = 0.8f;
    static final float TILE_STEP_SP = 0.25f;
    static final int TILE_LINES = 2;
    static final int TILE_OVERFLOW = 2;
    static final int MERGE_KEEP = 0xfffff8;
    static final int TILE_MASK = MERGE_KEEP & ~(1 << 17);
    static final float TILE_LINE_HEIGHT = 1.18f;
    private static final long UNIT_SP = 0x100000000L;
    private static Method localStyle;
    private static Method consume;
    private static Method merge;
    private static Method basicText;
    private static Method stepBased;
    private static Object companion;
    private static Object autoSize;
    private static long autoMax;

    private TextFit() {
    }

    public static long homeTile() {
        return sp(capped(TILE_SP, TILE_MAX_SCALE));
    }

    static long sp(float value) {
        return UNIT_SP | (Float.floatToRawIntBits(value) & 0xFFFFFFFFL);
    }

    static float value(long packed) {
        return Float.intBitsToFloat((int) packed);
    }

    static boolean isSp(long packed) {
        return (packed & 0xFF00000000L) == UNIT_SP && value(packed) > 0f;
    }

    static float minimum(float max) {
        float min = max * TILE_MIN_RATIO;
        return Math.round(min / TILE_STEP_SP) * TILE_STEP_SP;
    }

    static float capped(float base, float maxScale) {
        try {
            DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
            float scale = Resources.getSystem().getConfiguration().fontScale;
            if (!(scale > maxScale)) {
                return base;
            }
            float targetPx = base * maxScale * metrics.density;
            float sp;
            if (Build.VERSION.SDK_INT >= 34) {
                sp = TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, targetPx, metrics);
            } else {
                sp = base * maxScale / scale;
            }
            return sp > 0f && sp < base ? sp : base;
        } catch (Throwable e) {
            return base;
        }
    }

    private static Method find(String type, String name, int count, Class<?> first) throws ClassNotFoundException, NoSuchMethodException {
        Class<?> owner = Class.forName(type);
        for (Method method : owner.getMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getName().equals(name) && (count < 0 || parameters.length == count)
                    && (first == null || (parameters.length > 0 && parameters[0] == first))) {
                return method;
            }
        }
        LookupLog.missingMethod(owner, name, count);
        throw new NoSuchMethodException(type + "." + name);
    }

    private static boolean ready() {
        if (basicText != null) {
            return true;
        }
        try {
            localStyle = find("androidx.compose.material3.TextKt", "getLocalTextStyle", 0, null);
            consume = find("androidx.compose.runtime.Composer", "consume", 1, null);
            merge = find("androidx.compose.ui.text.TextStyle", "merge-dA7vx0o$default", 27, null);
            stepBased = find("androidx.compose.foundation.text.TextAutoSize$Companion", "StepBased-vU-0ePk", 3, null);
            Class<?> autoSizeType;
            try { autoSizeType = Class.forName("androidx.compose.foundation.text.TextAutoSize"); }
            catch (ClassNotFoundException error) { LookupLog.missingClass("androidx.compose.foundation.text.TextAutoSize"); throw error; }
            try { companion = autoSizeType.getField("Companion").get(null); }
            catch (NoSuchFieldException error) { LookupLog.missingField(autoSizeType, "Companion"); throw error; }
            basicText = find("androidx.compose.foundation.text.BasicTextKt", "BasicText-RWo7tUw", 13, String.class);
            return true;
        } catch (Throwable e) {
            basicText = null;
            return false;
        }
    }

    private static Object autoSize(long max) throws Exception {
        if (autoSize == null || autoMax != max) {
            float top = value(max);
            autoSize = stepBased.invoke(companion, sp(libraryMinimum(top)), max, sp(TILE_STEP_SP));
            autoMax = max;
        }
        return autoSize;
    }

    static float libraryMinimum(float max) { return Math.min(max, max < 20f ? 11f : 14f); }

    private static Object call(Method method, Object target, Object... args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        }
    }

    public static void tile(String text, Object modifier, long color, long fontSize, Object fontStyle, Object fontWeight, Object fontFamily,
                            long letterSpacing, Object decoration, Object align, long lineHeight, int overflow, boolean softWrap, int maxLines,
                            int minLines, Object onLayout, Object style, Object composer, int changed, int changed1, int defaults) throws Throwable {
        long max = isSp(fontSize) ? fontSize : homeTile();
        if (!ready()) {
            Method text4 = find("androidx.compose.material3.TextKt", "Text--4IGK_g", 21, String.class);
            call(text4, null, text, modifier, color, fontSize, fontStyle, fontWeight, fontFamily, letterSpacing, decoration, align, lineHeight,
                    overflow, softWrap, maxLines, minLines, onLayout, style, composer, changed, changed1, defaults);
            return;
        }
        Object base = call(consume, composer, call(localStyle, null));
        Object merged = call(merge, null, base, color, max, fontWeight, null, null, null, null, 0L, null, null, null, 0L, null, null, null,
                0, 0, sp(value(max) * TILE_LINE_HEIGHT), null, null, 0, 0, null, null, TILE_MASK, null);
        call(basicText, null, text, modifier, merged, null, TILE_OVERFLOW, true, TILE_LINES, 1, null, null, composer, 0, 0);
    }

    public static void library(String text, Object modifier, long color, long fontSize, Object fontStyle, Object fontWeight, Object fontFamily,
                               long letterSpacing, Object decoration, Object align, long lineHeight, int overflow, boolean softWrap, int maxLines,
                               int minLines, Object onLayout, Object style, Object composer, int changed, int changed1, int defaults) throws Throwable {
        if (!ready()) {
            Method text4 = find("androidx.compose.material3.TextKt", "Text--4IGK_g", 21, String.class);
            call(text4, null, text, modifier, color, fontSize, fontStyle, fontWeight, fontFamily, letterSpacing, decoration, align, lineHeight,
                    overflow, softWrap, maxLines, minLines, onLayout, style, composer, changed, changed1, defaults);
            return;
        }
        Object base = call(consume, composer, call(localStyle, null));
        Object merged = call(merge, null, base, color, fontSize, fontWeight, null, null, null, null, 0L, null, null, null, 0L, null, null, null,
                0, 0, lineHeight, null, null, 0, 0, null, null, TILE_MASK, null);
        call(basicText, null, text, modifier, LookUi.textStyle(merged), null, overflow, false, 1, 1, null, autoSize(fontSize), composer, 0, 0);
    }
}
