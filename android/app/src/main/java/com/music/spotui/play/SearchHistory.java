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
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.data.preferences.RecentItemsPrefKt;
import java.util.List;

/** The recent searches of the listener, which are kept in the app's preferences. */
final class SearchHistory {
    private final Context context;

    SearchHistory(Context context) {
        this.context = context;
    }

    /** The recent searches, the latest first. */
    List<RecentItem> all() {
        return RecentItemsPrefKt.getRecentItems(context);
    }

    /** Puts [item] at the top. */
    void add(RecentItem item) {
        RecentItemsPrefKt.addRecentItem(context, item);
    }

    void remove(RecentItem item) {
        RecentItemsPrefKt.removeRecentItem(context, item);
    }

    void clear() {
        RecentItemsPrefKt.clearRecentItems(context);
    }
}
