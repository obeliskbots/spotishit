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

import android.content.Context;

/** Framework component for search boost. */
public final class SearchBoost {
    private SearchBoost() {
    }

    /**
     * Prepares Search when the app opens: the search overlay, and the Browse all tiles and category
     * pages, which {@link com.music.spotui.data.api.BrowseTileImages#warm} refreshes on unmetered
     * networks only.
     */
    public static void warm(final Context context) {
        SearchOverlay.prepare();
        com.music.spotui.data.api.BrowseTileImages.warm(context);
    }
}
