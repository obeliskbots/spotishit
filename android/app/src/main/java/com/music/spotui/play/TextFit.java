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

/** Sizes of texts whose space does not grow with the system font size. */
public final class TextFit {
    private static final float TILE_SP = 12f;
    private static final float TILE_MAX_SCALE = 1.15f;

    private TextFit() {
    }

    /** The size of a Home shortcut's title in sp: its two lines have to fit the tile. */
    public static float homeTile() {
        return capped(TILE_SP, TILE_MAX_SCALE);
    }

    /** [base] sp, or less where the system font size would draw it larger than [maxScale] times. */
    private static float capped(float base, float maxScale) {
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
}
