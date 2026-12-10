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

package com.music.spotui.lyrics;

/**
 * Gives the lock screen wallpaper the same backdrop shader the lyrics screen draws, so the two
 * glows look alike. The shader takes the uniforms {@code u_previous}, {@code u_current} (blurred
 * covers), {@code u_previousSize}, {@code u_currentSize}, {@code u_time}, {@code u_blend} and
 * {@code u_resolution}.
 */
public final class LockGlowShader {
    private LockGlowShader() { }

    /** The AGSL source of the lyrics backdrop shader (Android 13 and later). */
    public static String source() {
        return SpicyCanvasShader.source();
    }
}
