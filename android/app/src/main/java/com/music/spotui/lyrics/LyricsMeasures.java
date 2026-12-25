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

import android.content.res.Resources;

/**
 * The sizes that the layout and the drawing of the lines have in common. Everything is asked for
 * anew, because the settings of the lyrics and the density of the display change while they are shown.
 */
final class LyricsMeasures {
    private final Resources resources;
    private final boolean inline;
    private final boolean stage;
    private final SpicyNativeMotion.MotionController motion;

    /** Measures for the card in Now Playing when {@code inline}, for the wide page of a TV when {@code stage}, else for a phone. */
    LyricsMeasures(Resources resources, boolean inline, boolean stage, SpicyNativeMotion.MotionController motion) {
        this.resources = resources;
        this.inline = inline;
        this.stage = stage;
        this.motion = motion;
    }

    int dp(int value) {
        return Math.round(value * resources.getDisplayMetrics().density);
    }

    float dpF(float value) {
        return value * resources.getDisplayMetrics().density;
    }

    /** The room at the left and at the right of the lines. */
    int side() {
        return dp(inline ? 22 : stage ? 16 : 25);
    }

    /** The room above the first line. */
    int top() {
        return dp(inline ? 12 : stage ? 48 : 28);
    }

    /** The room between the two sides of a page of this width. */
    int textWidth(int width) {
        return Math.max(dp(80), width - side() * 2);
    }

    /** The size of the letters of a line on a page of this width, in pixels. */
    float leadSize(int width) {
        float baseSize = inline ? dpF(25)
                : stage ? clamp(dpF(28), width * 0.044f, dpF(58))
                : clamp(dpF(32), width * 0.0865f, dpF(54));
        return baseSize * (motion.config().sizePercent / 100f);
    }

    /** The room a voice of a duet leaves on the side it does not stand at. */
    float duetInset(int textWidth) {
        boolean duet = motion.hasDuet() && !motion.config().horizontal;
        return duet ? textWidth * 0.05f : 0f;
    }

    /** The room for the words of a line. */
    float rowWidth(int textWidth) {
        return Math.max(dpF(60), textWidth - duetInset(textWidth));
    }

    /** Whether a line stands at the left (0), in the middle (1) or at the right (2). */
    int alignment(SpicyNativeMotion.RowState row) {
        int chosen = motion.config().align;
        boolean opposite = row.line.opposite;
        if (chosen == 1) return 1;
        if (chosen == 2) return opposite ? 0 : 2;
        return (opposite || row.rightToLeft) ? 2 : 0;
    }

    static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
