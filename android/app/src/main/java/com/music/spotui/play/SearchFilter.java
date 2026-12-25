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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The filters above the results of a search. The order is part of the saved state, see {@link
 * SavedSearch}.
 */
enum SearchFilter {
    /** The best results of every kind. */
    TOP("Top"),
    SONGS("Songs"),
    ARTISTS("Artists"),
    PLAYLISTS("Playlists"),
    ALBUMS("Albums"),
    PODCASTS("Podcasts & Shows");

    final String title;

    SearchFilter(String title) {
        this.title = title;
    }

    /** The filters that leave something of [page], in the order the catalog gives its kinds. */
    static List<SearchFilter> of(SearchApi.Page page) {
        Set<SearchFilter> filters = new LinkedHashSet<>();
        filters.add(TOP);
        for (String kind : page.order) {
            SearchFilter filter =
                    switch (kind) {
                        case "TRACKS" -> SONGS;
                        case "ARTISTS" -> ARTISTS;
                        case "PLAYLISTS" -> PLAYLISTS;
                        case "ALBUMS" -> ALBUMS;
                        case "PODCASTS", "EPISODES", "AUDIOBOOKS" -> PODCASTS;
                        default -> TOP;
                    };
            if (!filter.hits(page).isEmpty()) {
                filters.add(filter);
            }
        }
        for (SearchFilter filter : values()) {
            if (!filter.hits(page).isEmpty()) {
                filters.add(filter);
            }
        }
        return new ArrayList<>(filters);
    }

    /** What the filter shows of [page]. */
    List<SearchApi.Hit> hits(SearchApi.Page page) {
        return switch (this) {
            case TOP -> best(page);
            case SONGS -> page.tracks;
            case ARTISTS -> page.artists;
            case PLAYLISTS -> page.playlists;
            case ALBUMS -> page.albums;
            case PODCASTS -> {
                List<SearchApi.Hit> both = new ArrayList<>(page.shows);
                both.addAll(page.episodes);
                yield both;
            }
        };
    }

    private static List<SearchApi.Hit> best(SearchApi.Page page) {
        Map<String, SearchApi.Hit> best = new LinkedHashMap<>();
        addNew(best, page.top, 8);
        addNew(best, page.tracks, 8);
        addNew(best, page.artists, 3);
        addNew(best, page.playlists, 4);
        addNew(best, page.albums, 4);
        addNew(best, page.shows, 3);
        addNew(best, page.episodes, 2);
        return new ArrayList<>(best.values());
    }

    /** Adds the first [limit] of [hits] that are not in [best] yet. */
    private static void addNew(
            Map<String, SearchApi.Hit> best, List<SearchApi.Hit> hits, int limit) {
        int added = 0;
        for (SearchApi.Hit hit : hits) {
            if (added >= limit) {
                return;
            }
            if (best.putIfAbsent(hit.type + ":" + hit.uri, hit) == null) {
                added++;
            }
        }
    }
}
