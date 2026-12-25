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

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Asks the catalog for what an opened search shows. The answers are kept by {@link SearchApi}; the
 * page is told when one has arrived. Main thread only.
 */
final class SearchRequests {
    private static final String TAG = "SearchOverlay";
    private static final int MAX_RUNNING = 2;
    private static final int RESULTS_PER_KIND = 20;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final SearchPage page;

    /** The latest text that waits for a free place, or null. Texts before it are not asked for. */
    private String waiting;

    private int running;

    /** The text for which the last request failed. */
    private String failedKey = "";

    /** The search whose results are on their way, or null. */
    private String loadingKey;

    private boolean resultsFailed;

    SearchRequests(SearchPage page) {
        this.page = page;
    }

    /** Asks for suggestions for the typed [text], unless the phone is offline. */
    void suggest(String text) {
        if (page.isOffline()) {
            return;
        }
        waiting = text;
        startWaiting();
        page.showProgress();
    }

    private void startWaiting() {
        if (page.isOffline()) {
            waiting = null;
            return;
        }
        while (running < MAX_RUNNING && waiting != null) {
            String text = waiting;
            waiting = null;
            if (!isCurrent(text)) {
                running++;
                SearchApi.POOL.execute(() -> loadSuggestions(text));
            }
        }
    }

    /** Whether the suggestions for [text] are known and not old. */
    static boolean isCurrent(String text) {
        return SearchApi.fresh(SearchApi.cachedSuggest(SearchApi.norm(text)));
    }

    private void loadSuggestions(String text) {
        boolean failed = false;
        try {
            SearchApi.suggest(text);
        } catch (Throwable error) {
            failed = true;
            Log.w(TAG, "suggest failed: " + error);
        }
        boolean hasFailed = failed;
        MAIN.post(() -> suggestionsArrived(SearchApi.norm(text), hasFailed));
    }

    private void suggestionsArrived(String key, boolean failed) {
        if (!page.isOpen()) {
            return;
        }
        running--;
        if (failed) {
            failedKey = key;
        } else if (key.equals(failedKey)) {
            failedKey = "";
        }
        page.suggestionsArrived(key);
        startWaiting();
        page.showProgress();
    }

    /** Asks for the results of [query], unless the phone is offline. */
    void loadResults(String query) {
        if (page.isOffline()) {
            return;
        }
        loadingKey = SearchApi.norm(query);
        resultsFailed = false;
        page.showProgress();
        SearchApi.POOL.execute(
                () -> {
                    boolean failed = false;
                    try {
                        SearchApi.full(query, RESULTS_PER_KIND);
                    } catch (Throwable error) {
                        failed = true;
                        Log.w(TAG, "full search failed: " + error);
                    }
                    boolean hasFailed = failed;
                    MAIN.post(() -> resultsArrived(query, hasFailed));
                });
    }

    private void resultsArrived(String query, boolean failed) {
        if (!page.isOpen()) {
            return;
        }
        if (SearchApi.norm(query).equals(loadingKey)) {
            loadingKey = null;
        }
        if (!page.isSubmitted(query)) {
            return;
        }
        resultsFailed = failed;
        page.render();
    }

    /** Whether the last request for suggestions failed and was made for [text]. */
    boolean suggestionsFailed(String text) {
        return SearchApi.norm(text).equals(failedKey);
    }

    void forgetFailedSuggestions() {
        failedKey = "";
    }

    boolean resultsFailed() {
        return resultsFailed;
    }

    void forgetFailedResults() {
        resultsFailed = false;
    }

    /**
     * Whether an answer is on its way for what the search shows.
     *
     * @param submitted the search that was sent last, whose results are shown
     */
    boolean isLoading(SearchMode mode, String text, String submitted) {
        if (page.isOffline()) {
            return false;
        }
        return switch (mode) {
            case RECENTS -> false;
            case SUGGESTIONS ->
                    (running > 0 || waiting != null)
                            && !isCurrent(text)
                            && !suggestionsFailed(text);
            case RESULTS -> SearchApi.norm(submitted).equals(loadingKey);
        };
    }
}
