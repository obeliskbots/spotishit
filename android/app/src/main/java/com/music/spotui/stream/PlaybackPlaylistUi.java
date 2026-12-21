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

import android.app.Activity;
import android.content.Context;
import android.view.inputmethod.InputMethodManager;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.WeakHashMap;

/** Framework component for playback playlist ui. */
public final class PlaybackPlaylistUi {
    private static final Map<Object, Scene> SCENES = new WeakHashMap<>();
    private static final Map<Object, WeakReference<Scene>> PALETTES = new WeakHashMap<>();
    private static final ThreadLocal<Scene> CURRENT = new ThreadLocal<>();
    private static final int LIKED = 0xff314e5a;
    private PlaybackPlaylistUi() { }
    private static final class Scene {
        final WeakReference<Object> query;
        Object focus;
        WeakReference<Object> palette = new WeakReference<>(null);
        Object listener;
        Scene(Object query) { this.query = new WeakReference<>(query); }
    }
    public static void enter(Object query, Object palette) {
        try {
            Scene scene;
            synchronized (SCENES) {
                scene = SCENES.get(query);
                if (scene == null) {
                    scene = new Scene(query);
                    scene.focus = PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "mutableStateOf", false,
                            PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "structuralEqualityPolicy"));
                    SCENES.put(query, scene);
                }
                if (palette != null) {
                    Object value = palette;
                    try { value = PlaybackReflect.value(palette); } catch (Throwable ignored) { }
                    scene.palette = new WeakReference<>(value); PALETTES.put(value, new WeakReference<>(scene));
                }
            }
            CURRENT.set(scene);
        } catch (Throwable ignored) { }
    }
    private static boolean editing(Scene scene) {
        if (scene == null || scene.query.get() == null) { return false; }
        try { return Boolean.TRUE.equals(PlaybackReflect.value(scene.focus)) || !String.valueOf(PlaybackReflect.value(scene.query.get())).isEmpty(); }
        catch (Throwable ignored) { return false; }
    }
    public static Object field(Object modifier) {
        return focusTracked(compact(modifier));
    }

    /**
     * Reports the focus of the field [modifier] belongs to, like [field], without changing its
     * size or shape. Used by fields that lay themselves out, such as the playlist find bar.
     */
    public static Object focusTracked(Object modifier) {
        Scene scene = CURRENT.get(); if (scene == null) { return modifier; }
        try {
            if (scene.listener == null) {
                scene.listener = PlaybackReflect.function("Function1", (self, method, args) -> {
                    boolean focused = Boolean.TRUE.equals(PlaybackReflect.call(args[0], "isFocused"));
                    PlaybackReflect.call(scene.focus, "setValue", focused); return PlaybackReflect.unit();
                });
            }
            return PlaybackReflect.stat("androidx.compose.ui.focus.FocusChangedModifierKt", "onFocusChanged", modifier, scene.listener);
        } catch (Throwable ignored) { return modifier; }
    }
    static final float FIELD_DP = 56f;
    static final float VISIBLE_DP = 48f;
    static final float CORNER_DP = 11f;
    static Object compact(Object modifier) {
        try {
            Object shape = PlaybackReflect.stat("androidx.compose.foundation.shape.RoundedCornerShapeKt", "RoundedCornerShape-0680j_4", CORNER_DP);
            Object clipped = PlaybackReflect.stat("androidx.compose.ui.draw.ClipKt", "clip", modifier, shape);
            Object visible = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", clipped, VISIBLE_DP);
            return PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "requiredHeight-3ABfNKs", visible, FIELD_DP);
        } catch (Throwable ignored) { return modifier; }
    }
    public static Object liked(Object modifier) {
        if (!editing(CURRENT.get())) { return modifier; }
        try {
            return clipped(modifier, 164f);
        } catch (Throwable ignored) { return modifier; }
    }
    public static Object hero(Object modifier, Object palette) {
        Scene scene = null;
        synchronized (SCENES) { WeakReference<Scene> reference = PALETTES.get(palette); if (reference != null) { scene = reference.get(); } }
        if (!editing(scene)) { return modifier; }
        try {
            return clipped(modifier, 0f);
        } catch (Throwable ignored) { return modifier; }
    }
    static int band(int secondary, boolean field) {
        int color = PlaybackPlaylistBar.blend(secondary, ThemeStore.map(0xff182225), 0.68f);
        return field ? PlaybackPlaylistBar.blend(0xffffffff, color, 0.13f) : color;
    }
    public static long color(boolean field) {
        if (!field) return 0L;
        int color = LIKED; Scene scene = CURRENT.get();
        if (scene != null && scene.palette.get() != null) {
            try {
                int secondary = (int) (((Number) PlaybackReflect.call(scene.palette.get(), "getSecondary-0d7_KjU")).longValue() >>> 32);
                return ((long) band(secondary, true)) << 32;
            } catch (Throwable ignored) { }
        }
        if (scene != null && scene.palette.get() != null) {
            try { color = (int) (((Number) PlaybackReflect.call(scene.palette.get(), "getPrimary-0d7_KjU")).longValue() >>> 32); }
            catch (Throwable ignored) { }
        }
        return ((long) band(color, true)) << 32;
    }
    public static String sortLabel(String original) { return editing(CURRENT.get()) ? "Done" : original; }
    private static Object modifierCompanion;
    private static Object clipped(Object original, float height) throws Exception {
        if (modifierCompanion == null) modifierCompanion = PlaybackReflect.field(Class.forName("androidx.compose.ui.Modifier"), "Companion");
        Object companion = modifierCompanion;
        Object shortHeader = PlaybackReflect.stat("androidx.compose.foundation.layout.SizeKt", "height-3ABfNKs", companion, height);
        shortHeader = PlaybackReflect.stat("androidx.compose.ui.draw.ClipKt", "clipToBounds", shortHeader);
        return PlaybackReflect.call(shortHeader, "then", original);
    }
    public static Object sort(Object original) {
        Scene scene = CURRENT.get(); if (scene == null) { return original; }
        try {
            return PlaybackReflect.function("Function0", (self, method, args) -> {
                if (!editing(scene)) { return PlaybackReflect.call(original, "invoke"); }
                PlaybackReflect.call(scene.query.get(), "setValue", ""); PlaybackReflect.call(scene.focus, "setValue", false);
                try {
                    Object reference = PlaybackReflect.field(Class.forName("com.music.spotui.stream.PlaybackAccounts"), "foreground");
                    Object activity = ((WeakReference<?>) reference).get();
                    if (activity instanceof Activity) {
                        Activity owner = (Activity) activity; android.view.View focused = owner.getCurrentFocus(); if (focused != null) { focused.clearFocus(); }
                        InputMethodManager manager = (InputMethodManager) owner.getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (manager != null) { manager.hideSoftInputFromWindow(owner.getWindow().getDecorView().getWindowToken(), 0); }
                    }
                } catch (Throwable ignored) { }
                return PlaybackReflect.unit();
            });
        } catch (Throwable ignored) { return original; }
    }
}
