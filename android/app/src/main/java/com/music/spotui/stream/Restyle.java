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

import androidx.compose.runtime.MutableIntState;
import androidx.compose.runtime.SnapshotIntStateKt;

/**
 * Tells Compose that the colours, the interface style or the fonts have changed.
 *
 * <p>The stores that hold them ({@link ThemeStore}, {@link LookUi} and AppFonts) are plain
 * objects. Each of their getters calls {@link #read} and each change calls {@link #changed}, so
 * a screen that used an old value is composed or drawn again with the new one. The previews in
 * the Customize editor depend on this: they are the app's own screens and follow every choice
 * while they are shown.
 */
public final class Restyle {
    private static final MutableIntState TICK = SnapshotIntStateKt.mutableIntStateOf(0);

    private Restyle() { }

    /** Marks the calling composition or drawing as using a colour, style or font. */
    public static void read() { TICK.getIntValue(); }

    /** The number of changes so far, for keys of remembered values that hold a colour or shape. */
    public static int count() { return TICK.getIntValue(); }

    /** Makes everything that called {@link #read} compose or draw again. */
    public static void changed() {
        TICK.setIntValue(TICK.getIntValue() + 1);
    }
}
