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

import android.content.Context;
import android.graphics.Typeface;

/** The two fonts of the Classic lyrics style, read from the assets once. */
final class LyricsFonts {
    private static Typeface cachedBold;
    private static Typeface cachedRegular;

    final Typeface bold;
    final Typeface regular;

    LyricsFonts(Context context) {
        ensureFonts(context);
        bold = cachedBold;
        regular = cachedRegular;
    }

    private static synchronized void ensureFonts(Context context) {
        if (cachedBold == null) {
            try {
                cachedBold = Typeface.createFromAsset(context.getAssets(), "spicy/LyricsBold.ttf");
            } catch (Throwable ignored) {
                cachedBold = Typeface.create("sans-serif", Typeface.BOLD);
            }
        }
        if (cachedRegular == null) {
            try {
                cachedRegular = Typeface.createFromAsset(context.getAssets(), "spicy/LyricsRegular.ttf");
            } catch (Throwable ignored) {
                cachedRegular = Typeface.SANS_SERIF;
            }
        }
    }
}
