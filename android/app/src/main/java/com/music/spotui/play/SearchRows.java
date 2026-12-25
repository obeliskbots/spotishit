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

import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.stream.Lang;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Puts together the rows of an opened search from what the catalog and the phone have. */
final class SearchRows {
    private static final int MAX_QUERIES = 5;
    private static final int MAX_ENTRIES = 16;

    private SearchRows() {}

    /** The rows of a search in which nothing is typed yet. */
    static List<SearchRow> recents(List<RecentItem> recents) {
        List<SearchRow> rows = new ArrayList<>();
        if (recents.isEmpty()) {
            rows.add(
                    SearchRow.message(
                            "Play what you love",
                            "Search for artists, songs, podcasts, and more.",
                            false));
            return rows;
        }
        rows.add(SearchRow.title("Recents"));
        for (RecentItem recent : recents) {
            rows.add(SearchRow.removable(recent));
        }
        rows.add(SearchRow.clearRecents());
        return rows;
    }

    /**
     * The rows for the [text] typed so far. Until the catalog has answered they come from the
     * answer to a shorter text, or from the recent searches that match.
     *
     * @param failed whether the catalog could not be asked for this text
     * @param recents reads the recent searches, which most texts do not need
     */
    static List<SearchRow> suggestions(
            String text, boolean offline, boolean failed, Supplier<List<RecentItem>> recents) {
        String key = SearchApi.norm(text);
        SearchApi.Result answer = SearchApi.cachedSuggest(key);
        List<SearchRow> rows = rowsOf(answer == null ? hitsOfShorterText(key) : answer.hits);
        if (offline) {
            rows.add(0, offlineMessage(!rows.isEmpty()));
            return rows;
        }
        if (rows.isEmpty()) {
            if (answer != null) {
                rows.add(nothingFound(text));
                return rows;
            }
            if (failed) {
                rows.add(notLoaded());
                return rows;
            }
            addMatching(rows, recents.get(), key);
            if (rows.isEmpty()) {
                return placeholders(6);
            }
        }
        rows.add(SearchRow.allResults(text));
        return rows;
    }

    /**
     * The rows for the results of [query].
     *
     * @param page the results, or null while they are on their way
     * @param failed whether the catalog could not be asked for them
     */
    static List<SearchRow> results(
            String query,
            SearchApi.Page page,
            SearchFilter filter,
            boolean offline,
            boolean failed) {
        List<SearchRow> rows = new ArrayList<>();
        if (offline) {
            boolean downloads = page != null && !page.tracks.isEmpty();
            rows.add(offlineMessage(downloads));
            if (downloads) {
                addAll(rows, page.tracks, false);
            }
            return rows;
        }
        if (page == null) {
            if (!failed) {
                return placeholders(7);
            }
            rows.add(notLoaded());
            return rows;
        }
        addAll(rows, filter.hits(page), filter == SearchFilter.TOP);
        if (rows.isEmpty()) {
            rows.add(nothingFound(query));
        }
        return rows;
    }

    private static void addAll(List<SearchRow> rows, List<SearchApi.Hit> hits, boolean mixed) {
        for (SearchApi.Hit hit : hits) {
            rows.add(SearchRow.of(hit, mixed));
        }
    }

    /** The first suggested searches of [hits], followed by the first songs, artists and so on. */
    private static List<SearchRow> rowsOf(List<SearchApi.Hit> hits) {
        List<SearchRow> queries = new ArrayList<>();
        List<SearchRow> entries = new ArrayList<>();
        for (SearchApi.Hit hit : hits) {
            if (hit.type == SearchApi.QUERY) {
                if (queries.size() < MAX_QUERIES) {
                    queries.add(SearchRow.query(hit));
                }
            } else if (entries.size() < MAX_ENTRIES) {
                entries.add(SearchRow.of(hit, true));
            }
        }
        queries.addAll(entries);
        return queries;
    }

    /** What the answer to the longest shorter text holds for [key]. */
    private static List<SearchApi.Hit> hitsOfShorterText(String key) {
        SearchApi.Result shorter = SearchApi.bestPrefix(key);
        List<SearchApi.Hit> matching = new ArrayList<>();
        if (shorter == null) {
            return matching;
        }
        String[] words = key.split(" ");
        for (SearchApi.Hit hit : shorter.hits) {
            boolean matches =
                    hit.type == SearchApi.QUERY
                            ? SearchApi.norm(hit.title).startsWith(key)
                            : hasAll(hit, words);
            if (matches) {
                matching.add(hit);
            }
        }
        return matching;
    }

    private static boolean hasAll(SearchApi.Hit hit, String[] words) {
        String names = SearchApi.norm(hit.title + " " + hit.artists + " " + hit.detail);
        for (String word : words) {
            if (!names.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private static void addMatching(List<SearchRow> rows, List<RecentItem> recents, String key) {
        for (RecentItem recent : recents) {
            String names = SearchApi.norm(recent.getName() + " " + recent.getSinger());
            if (names.contains(key)) {
                rows.add(SearchRow.of(recent));
            }
        }
    }

    private static SearchRow offlineMessage(boolean downloads) {
        return SearchRow.message(
                downloads ? "Searching your downloads" : "No matching downloads",
                "Connect to the internet to search the full catalog.",
                false);
    }

    private static SearchRow nothingFound(String text) {
        return SearchRow.message(
                Lang.name(Lang.format("No results found for “{}”", text)),
                "Check the spelling, or try different keywords.",
                false);
    }

    private static SearchRow notLoaded() {
        return SearchRow.message(
                "Couldn't load results", "Check your connection, then try again.", true);
    }

    private static List<SearchRow> placeholders(int count) {
        List<SearchRow> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            rows.add(SearchRow.placeholder());
        }
        return rows;
    }
}
