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

import android.os.Bundle;
import android.os.SystemClock;

/** A search that was left for another page, as it is shown again on the way back. */
final class SavedSearch {
    private static final long KEPT_MS = 30L * 60L * 1000L;

    /** What the listener typed. */
    String text = "";

    SearchMode mode = SearchMode.RECENTS;

    /** The search whose results were shown; see {@link SearchMode#RESULTS}. */
    String submitted = "";

    SearchFilter filter = SearchFilter.TOP;

    /** The first row on screen and the place of its top edge. */
    int firstRow;

    int rowTop;

    /** When the search was left, in milliseconds since the phone was started. */
    long at;

    /** The results of [query], as they are after a search. */
    static SavedSearch results(String query) {
        SavedSearch search = new SavedSearch();
        search.text = query;
        search.submitted = query;
        search.mode = SearchMode.RESULTS;
        search.at = SystemClock.elapsedRealtime();
        return search;
    }

    /** Whether it is still recent enough to be shown again. */
    boolean isCurrent() {
        return SystemClock.elapsedRealtime() - at < KEPT_MS;
    }

    Bundle toBundle() {
        Bundle state = new Bundle();
        state.putString("text", text);
        state.putInt("mode", mode.ordinal());
        state.putString("fullQuery", submitted);
        state.putInt("chip", filter.ordinal());
        state.putLong("at", at);
        state.putInt("first", firstRow);
        state.putInt("top", rowTop);
        return state;
    }

    /** The search kept in [state], or null when the phone was started again since. */
    static SavedSearch from(Bundle state) {
        SavedSearch search = new SavedSearch();
        search.text = state.getString("text", "");
        SearchMode[] modes = SearchMode.values();
        search.mode = modes[Math.max(0, Math.min(modes.length - 1, state.getInt("mode")))];
        search.submitted = state.getString("fullQuery", "");
        SearchFilter[] filters = SearchFilter.values();
        search.filter = filters[Math.max(0, Math.min(filters.length - 1, state.getInt("chip")))];
        search.at = state.getLong("at");
        search.firstRow = state.getInt("first");
        search.rowTop = state.getInt("top");
        return SystemClock.elapsedRealtime() < search.at ? null : search;
    }
}
