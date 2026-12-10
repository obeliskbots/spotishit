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

import android.content.Context;
import android.widget.LinearLayout;

/** Adds settings contributed by the optional web player. */
public final class EngineSettings {
    private EngineSettings() { }

    public static void append(Context context, LinearLayout column) {
        ProviderBridge.current().appendSettings("web-player", context, column);
    }
}
