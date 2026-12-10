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

import java.lang.reflect.Method;
import kotlin.jvm.functions.Function3;

/** Framework component for desk hover. */
public final class DeskHover {
    private static Method composed;
    private static Method hoverable;
    private static Method collect;
    private static Method animate;
    private static Method background;
    private static Object shape;
    private static Object tween;
    private static final Function3<Object, Object, Object, Object> BODY = new Function3<Object, Object, Object, Object>() {
        public Object invoke(Object modifier, Object composer, Object changed) {
            DeskKit.call(composer, "startReplaceGroup", Integer.valueOf(0x5d35a004));
            try {
                Object source = DeskKit.call(composer, "rememberedValue");
                Object companion = DeskKit.field(null, "androidx.compose.runtime.Composer", "Companion");
                if (source == DeskKit.call(companion, "getEmpty")) {
                    source = DeskKit.statik("androidx.compose.foundation.interaction.InteractionSourceKt", "MutableInteractionSource");
                    DeskKit.call(composer, "updateRememberedValue", source);
                }
                Object hovered = collect.invoke(null, source, composer, Integer.valueOf(0));
                float target = DeskKit.yes(DeskKit.value(hovered)) ? 1f : 0f;
                Object alpha = animate.invoke(null, Float.valueOf(target), tween, Float.valueOf(0.01f), "Track hover", null, composer, Integer.valueOf(0), Integer.valueOf(16));
                float amount = ((Number) DeskKit.value(alpha)).floatValue();
                Object result = hoverable.invoke(null, modifier, source, Boolean.TRUE);
                long color = ((long) DeskKit.alpha(DeskKit.text, amount * 0.045f) & 0xffffffffL) << 32;
                return background.invoke(null, result, Long.valueOf(color), shape);
            } catch (Throwable error) {
                throw DeskHost.unchecked(error instanceof java.lang.reflect.InvocationTargetException ? error.getCause() : error);
            } finally {
                DeskKit.call(composer, "endReplaceGroup");
            }
        }
    };

    private DeskHover() {
    }

    public static Object modifier(Object modifier) {
        if (!Desk.isActive()) {
            return modifier;
        }
        try {
            if (composed == null) {
                Class<?> mod = Class.forName("androidx.compose.ui.Modifier");
                Class<?> c = Class.forName("androidx.compose.runtime.Composer");
                Class<?> f1 = Class.forName("kotlin.jvm.functions.Function1");
                composed = Class.forName("androidx.compose.ui.ComposedModifierKt").getMethod("composed$default", mod, f1, Function3.class, int.class, Object.class);
                hoverable = DeskKit.method(Class.forName("androidx.compose.foundation.HoverableKt"), "hoverable", 3);
                collect = DeskKit.method(Class.forName("androidx.compose.foundation.interaction.HoverInteractionKt"), "collectIsHoveredAsState", 3);
                animate = Class.forName("androidx.compose.animation.core.AnimateAsStateKt").getMethod("animateFloatAsState", float.class, Class.forName("androidx.compose.animation.core.AnimationSpec"), float.class, String.class, f1, c, int.class, int.class);
                background = Class.forName("androidx.compose.foundation.BackgroundKt").getMethod("background-bw27NRU", mod, long.class, Class.forName("androidx.compose.ui.graphics.Shape"));
                shape = DeskKit.statik("androidx.compose.foundation.shape.RoundedCornerShapeKt", "RoundedCornerShape-0680j_4", Float.valueOf(6f));
                if (shape == null) {
                    shape = DeskKit.statik("androidx.compose.ui.graphics.RectangleShapeKt", "getRectangleShape");
                }
                tween = DeskKit.statik("androidx.compose.animation.core.AnimationSpecKt", "tween$default", Integer.valueOf(120), Integer.valueOf(0), null, Integer.valueOf(6), null);
            }
            return composed.invoke(null, modifier, null, BODY, Integer.valueOf(1), null);
        } catch (Throwable error) {
            android.util.Log.w(Desk.TAG, "hover modifier failed", error);
            return modifier;
        }
    }
}
