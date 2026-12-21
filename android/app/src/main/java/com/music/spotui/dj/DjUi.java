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

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.Log;
import com.music.spotui.data.entity.LibraryEntry;
import java.lang.reflect.Method;

/** Framework component for dj ui. */
public final class DjUi {
    static final String LIBRARY_ID = "spotishit-dj";
    private static final int KEY_ART = 0x5d1a0002;
    private static boolean failed;
    private static Method androidView;
    private static Method startGroup;
    private static Method endGroup;
    private static Method remembered;
    private static Method remember;
    private static Object noUpdate;
    private static Object centered;
    private static Object bottom;

    private DjUi() {
    }

    private static final class Factories {
        final Object talk;
        final Object pill;

        Factories() throws Exception {
            talk = DjReflect.function("Function1", args -> {
                Context context = (Context) args[0];
                DjEngine.get(context);
                return new DjTalkView(context);
            });
            pill = DjReflect.function("Function1", args -> {
                Context context = (Context) args[0];
                DjEngine.get(context);
                return new DjPillView(context, false);
            });
        }
    }

    private static synchronized boolean ready() {
        if (failed) {
            return false;
        }
        if (androidView != null) {
            return true;
        }
        try {
            Class<?> composer = Class.forName("androidx.compose.runtime.Composer");
            startGroup = composer.getMethod("startReplaceGroup", int.class);
            endGroup = composer.getMethod("endReplaceGroup");
            remembered = composer.getMethod("rememberedValue");
            remember = composer.getMethod("updateRememberedValue", Object.class);
            java.lang.reflect.Field companion = Class.forName("androidx.compose.ui.Modifier").getDeclaredField("Companion");
            companion.setAccessible(true);
            Object modifier = companion.get(null);
            Class<?> interop = Class.forName("androidx.compose.ui.viewinterop.AndroidView_androidKt");
            noUpdate = interop.getMethod("getNoOpUpdate").invoke(null);
            Method view = null;
            for (Method candidate : interop.getMethods()) {
                if (candidate.getName().equals("AndroidView") && candidate.getParameterCount() == 6) {
                    view = candidate;
                }
            }
            if (view == null) {
                throw new NoSuchMethodException("AndroidView");
            }
            centered = modifier;
            bottom = modifier;
            try {
                Class<?> alignment = Class.forName("androidx.compose.ui.Alignment");
                java.lang.reflect.Field ac = alignment.getDeclaredField("Companion");
                ac.setAccessible(true);
                Object alignCompanion = ac.get(null);
                Object bottomCenter = alignCompanion.getClass().getMethod("getBottomCenter").invoke(alignCompanion);
                Object center = alignCompanion.getClass().getMethod("getCenter").invoke(alignCompanion);
                Class<?> scopeType = Class.forName("androidx.compose.foundation.layout.BoxScopeInstance");
                Object scope = scopeType.getField("INSTANCE").get(null);
                Method align = scopeType.getMethod("align", Class.forName("androidx.compose.ui.Modifier"), alignment);
                bottom = align.invoke(scope, modifier, bottomCenter);
                centered = align.invoke(scope, modifier, center);
            } catch (Throwable alignError) {
                Log.w(DjSource.TAG, "box align unavailable " + alignError);
            }
            androidView = view;
            return true;
        } catch (Throwable error) {
            failed = true;
            Log.w(DjSource.TAG, "DJ player views unavailable " + error);
            return false;
        }
    }

    public static void art(Object composer) {
        if (composer == null || !ready()) {
            return;
        }
        try {
            startGroup.invoke(composer, KEY_ART);
            try {
                Object value = remembered.invoke(composer);
                Factories factories;
                if (value instanceof Factories) {
                    factories = (Factories) value;
                } else {
                    factories = new Factories();
                    remember.invoke(composer, factories);
                }
                androidView.invoke(null, factories.talk, centered, noUpdate, composer, 0, 0);
                androidView.invoke(null, factories.pill, bottom, noUpdate, composer, 0, 0);
            } finally {
                endGroup.invoke(composer);
            }
        } catch (Throwable error) {
            failed = true;
            Log.w(DjSource.TAG, "DJ player views failed " + error);
        }
    }

    /** Returns the DJ entry for Library surfaces when the application is ready. */
    public static LibraryEntry libraryEntry() {
        try {
            Context context = DjReflect.app();
            if (context == null) {
                return null;
            }
            DjEngine engine = DjEngine.peek();
            String subtitle = engine != null && engine.active ? "Live • " + engine.liveLabel() : "Pinned • Your AI DJ, built from your listening";
            return new LibraryEntry(LIBRARY_ID, "DJ", subtitle, DjArt.coverFile(context), true, "Spotishit");
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "library DJ entry failed " + error);
            return null;
        }
    }

    public static boolean libraryOpen(Object entry, Object nav) {
        try {
            if (entry == null || !LIBRARY_ID.equals(DjReflect.text(entry, "getSpotifyId"))) {
                return false;
            }
            Object context = DjReflect.quiet(nav, "getContext");
            if (context instanceof Context) {
                open((Context) context);
            }
            return true;
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "library DJ open failed " + error);
            return false;
        }
    }

    private static Object tintState;
    private static boolean tintFailed;
    private static android.animation.ValueAnimator tintAnimator;
    private static float tintValue;

    private static synchronized Object tintState() {
        if (tintState == null && !tintFailed) {
            try {
                Class<?> kt = Class.forName("androidx.compose.runtime.SnapshotStateKt");
                Method make = kt.getMethod("mutableStateOf$default", Object.class, Class.forName("androidx.compose.runtime.SnapshotMutationPolicy"), int.class, Object.class);
                tintState = make.invoke(null, Float.valueOf(0f), null, 2, null);
            } catch (Throwable error) {
                tintFailed = true;
                Log.w(DjSource.TAG, "player tint unavailable " + error);
            }
        }
        return tintState;
    }

    public static long tint(long color) {
        try {
            Object state = tintState();
            if (state == null) {
                return color;
            }
            Object value = DjReflect.call(state, "getValue");
            float p = value instanceof Float ? (Float) value : 0f;
            if (p <= 0.002f || (color & 0x3fL) != 0) {
                return color;
            }
            int argb = (int) (color >>> 32);
            int target = 0xffb3142a;
            float k = Math.min(1f, p) * 0.88f;
            int a = 0xff;
            int r = (int) (((argb >> 16) & 0xff) * (1 - k) + ((target >> 16) & 0xff) * k);
            int g = (int) (((argb >> 8) & 0xff) * (1 - k) + ((target >> 8) & 0xff) * k);
            int b = (int) ((argb & 0xff) * (1 - k) + (target & 0xff) * k);
            int mixed = (a << 24) | (r << 16) | (g << 8) | b;
            return ((long) mixed) << 32;
        } catch (Throwable error) {
            return color;
        }
    }

    static void tintTo(final boolean on) {
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        main.post(() -> {
            final Object state = tintState();
            if (state == null) {
                return;
            }
            if (tintAnimator != null) {
                tintAnimator.cancel();
            }
            android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(tintValue, on ? 1f : 0f);
            animator.setDuration(on ? 650 : 1400);
            animator.setInterpolator(new android.view.animation.DecelerateInterpolator(on ? 1.6f : 1.2f));
            animator.addUpdateListener(a -> {
                tintValue = (Float) a.getAnimatedValue();
                try {
                    DjReflect.call(state, "setValue", Float.valueOf(tintValue));
                } catch (Throwable ignored) {
                }
            });
            tintAnimator = animator;
            animator.start();
        });
    }

    public static Object miniArt(Object model) {
        try {
            if (DjMini.readLive()) {
                Context context = DjReflect.app();
                String file = context == null ? "" : DjArt.coverFile(context);
                return file.length() > 0 ? file : model;
            }
        } catch (Throwable ignored) {
        }
        return model;
    }

    public static long miniTint(long color) {
        try {
            if (DjMini.readLive()) {
                int[] colors = DjMini.vibe;
                int tint = 0xff8e1020;
                if (colors != null && colors.length > 0) {
                    // The vibe's first colour at about half brightness, like the plain DJ red.
                    int c = colors[0];
                    int r = ((c >> 16) & 0xff) * 55 / 100;
                    int g = ((c >> 8) & 0xff) * 55 / 100;
                    int bl = (c & 0xff) * 55 / 100;
                    tint = 0xff000000 | (r << 16) | (g << 8) | bl;
                }
                return ((long) tint) << 32;
            }
        } catch (Throwable ignored) {
        }
        return color;
    }

    /**
     * Sets the colours of the current vibe for the AI DJ's mini player border, tint and badge, or
     * null for the DJ's own red. Called by the mini player whenever the vibe changes.
     */
    public static void setMiniVibe(int[] colors) {
        DjMini.vibe = colors;
    }

    public static Object miniOuter(Object modifier) {
        Context context = DjReflect.app();
        return context == null ? modifier : DjMini.wrap(modifier, false, DjMini::outer, context);
    }

    public static Object miniBadge(Object modifier) {
        Context context = DjReflect.app();
        return context == null ? modifier : DjMini.wrap(modifier, false, DjMini::badge, context);
    }

    static Activity activity(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    public static void open(Context context) {
        Activity activity = activity(context);
        if (activity == null || activity.isFinishing()) {
            return;
        }
        try {
            DjHome.show(activity);
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "DJ screen failed", error);
        }
    }
}
