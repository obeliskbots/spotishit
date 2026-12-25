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
 * Releases the drawing caches of the render thread while a full-screen window of the app, such as
 * Settings, covers the main screen and the main screen's window is hidden. It runs the same pass
 * as the background trim ({@link RendererTrim}), which frees the CPU glyph and path caches and lets
 * the render thread trim the GPU caches of windows that no longer draw.
 */
public final class CoveredTrim {
    private CoveredTrim() { }

    /** Starts one trim pass. For the main thread. */
    public static void release() {
        try {
            com.music.spotui.stream.LookUi.trimMemory();
        } catch (Throwable ignored) {
        }
        RendererTrim.start("Covered screen renderer caches released");
    }
}
