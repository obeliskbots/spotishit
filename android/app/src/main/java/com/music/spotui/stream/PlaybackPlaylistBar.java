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
import java.lang.reflect.Method;

/**
 * Drawing helpers shared by Settings and Now Playing canvases: the native canvas and size of a
 * Compose draw scope, and colour blending. The collapsing top bar of the playlist, album and
 * Liked Songs screens that this class used to draw is now composed in Kotlin
 * (com.music.spotui.ui.screens.PlaylistTopBar).
 */
public final class PlaybackPlaylistBar {
    private static Method drawSize;
    private static Method drawContext;
    private static Method contextCanvas;
    private static Method nativeCanvas;
    private PlaybackPlaylistBar() { }

    static float clamp(float value) { return value < 0 ? 0 : value > 1 ? 1 : value; }

    static float smooth(float value) { float t = clamp(value); return t * t * (3f - 2f * t); }

    static int blend(int color, int base, float weight) {
        int r = Math.round(((color >> 16) & 255) * weight + ((base >> 16) & 255) * (1 - weight));
        int g = Math.round(((color >> 8) & 255) * weight + ((base >> 8) & 255) * (1 - weight));
        int b = Math.round((color & 255) * weight + (base & 255) * (1 - weight));
        return 0xff000000 | r << 16 | g << 8 | b;
    }

    static int alpha(int color, float alpha) { return (Math.round(((color >>> 24) & 255) * clamp(alpha)) << 24) | (color & 0xffffff); }

    private static Object invoke(Method method, Object target, Object... args) throws Exception { return method.invoke(target, args); }
    private static Method find(String type, String name, Class<?>... parameters) throws Exception {
        Class<?> owner;
        try { owner = Class.forName(type); } catch (ClassNotFoundException error) { com.music.spotui.LookupLog.missingClass(type); throw error; }
        try { Method method = owner.getMethod(name, parameters); method.setAccessible(true); return method; }
        catch (NoSuchMethodException error) { com.music.spotui.LookupLog.missingMethod(owner, name, parameters.length); throw error; }
    }
    private static Method drawSize() throws Exception { if (drawSize == null) { drawSize = find("androidx.compose.ui.graphics.drawscope.DrawScope", "getSize-NH-jbRc"); } return drawSize; }
    private static Method drawContext() throws Exception { if (drawContext == null) { drawContext = find("androidx.compose.ui.graphics.drawscope.DrawScope", "getDrawContext"); } return drawContext; }
    private static Method contextCanvas() throws Exception { if (contextCanvas == null) { contextCanvas = find("androidx.compose.ui.graphics.drawscope.DrawContext", "getCanvas"); } return contextCanvas; }
    private static Method nativeCanvas() throws Exception {
        if (nativeCanvas == null) { nativeCanvas = find("androidx.compose.ui.graphics.AndroidCanvas_androidKt", "getNativeCanvas", Class.forName("androidx.compose.ui.graphics.Canvas")); }
        return nativeCanvas;
    }

    /** The Android canvas behind the Compose draw scope [scope]. */
    static Canvas canvas(Object scope) throws Exception { return (Canvas) nativeCanvas().invoke(null, invoke(contextCanvas(), invoke(drawContext(), scope))); }

    /** The width and height of the Compose draw scope [scope], in pixels. */
    static float[] size(Object scope) throws Exception {
        long packed = (Long) invoke(drawSize(), scope);
        return new float[]{Float.intBitsToFloat((int) (packed >> 32)), Float.intBitsToFloat((int) packed)};
    }
}
