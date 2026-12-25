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

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.stream.Lang;

/** One row of an opened search. */
final class SearchRow {
    /** The kinds of rows, each with a layout of its own. */
    enum Kind {
        /** A title above the rows that follow. */
        TITLE,
        /** A search that the catalog suggests. */
        QUERY,
        /** A song, artist, album, playlist or podcast. */
        ENTRY,
        CLEAR_RECENTS,
        ALL_RESULTS,
        /** A message in place of results. */
        MESSAGE,
        /** The grey outline of a row whose content is on its way. */
        PLACEHOLDER
    }

    final Kind kind;
    String title = "";
    String detail = "";
    String image = "";

    /** One of the shapes of {@link SearchApi.Hit#shape}. */
    int shape;

    boolean explicit;

    /** Which buttons stand at the end of the row. */
    boolean menuButton;

    boolean saveButton;

    /** An episode: a tap opens its page, and this button plays it. */
    boolean playButton;

    boolean removeButton;

    /** Whether a message offers to ask the catalog again. */
    boolean retry;

    /** The number of the song or episode in the queue and in Liked Songs, or 0. */
    int songId;

    /** What the row stands for: a result, a recent search, or neither. */
    SearchApi.Hit hit;

    RecentItem recent;

    private SearchRow(Kind kind) {
        this.kind = kind;
    }

    static SearchRow title(String title) {
        SearchRow row = new SearchRow(Kind.TITLE);
        row.title = title;
        return row;
    }

    static SearchRow message(String title, String detail, boolean retry) {
        SearchRow row = new SearchRow(Kind.MESSAGE);
        row.title = title;
        row.detail = detail;
        row.retry = retry;
        return row;
    }

    static SearchRow clearRecents() {
        return new SearchRow(Kind.CLEAR_RECENTS);
    }

    static SearchRow placeholder() {
        return new SearchRow(Kind.PLACEHOLDER);
    }

    /** The last suggestion: all results for the typed [text]. */
    static SearchRow allResults(String text) {
        SearchRow row = new SearchRow(Kind.ALL_RESULTS);
        row.title = Lang.name(Lang.format("View all results for “{}”", text));
        return row;
    }

    static SearchRow query(SearchApi.Hit hit) {
        SearchRow row = new SearchRow(Kind.QUERY);
        row.hit = hit;
        row.title = hit.title;
        return row;
    }

    /** The row of [hit]. With [mixed] its detail line names the kind, as other kinds are near. */
    static SearchRow of(SearchApi.Hit hit, boolean mixed) {
        SearchRow row = new SearchRow(Kind.ENTRY);
        row.hit = hit;
        row.title = hit.title;
        row.detail = hit.subtitle(mixed);
        row.image = hit.image;
        row.shape = hit.shape;
        row.explicit = hit.explicit;
        row.saveButton = hit.type == SearchApi.TRACK;
        row.playButton = hit.type == SearchApi.EPISODE;
        row.menuButton = row.saveButton || row.playButton;
        row.songId = SearchSongs.idOf(hit);
        return row;
    }

    /** The row of a recent search among suggestions, without buttons. */
    static SearchRow of(RecentItem recent) {
        SearchRow row = new SearchRow(Kind.ENTRY);
        row.recent = recent;
        row.title = recent.getName();
        row.image = recent.getImage();
        row.detail = describe(recent);
        row.shape =
                switch (recent.getType()) {
                    case "artist" -> SearchApi.ROUND;
                    case "show" -> SearchApi.SOFT;
                    default -> SearchApi.SQUARE;
                };
        return row;
    }

    /** The row of a recent search in the list of them. */
    static SearchRow removable(RecentItem recent) {
        SearchRow row = of(recent);
        boolean song = isSong(recent);
        boolean episode = SearchSongs.isEpisode(recent);
        row.explicit = song && recent.getExplicit();
        row.saveButton = song && !episode;
        row.playButton = episode;
        row.removeButton = true;
        row.songId = recent.getSongId();
        return row;
    }

    private static boolean isSong(RecentItem recent) {
        return recent.getType().equals("song");
    }

    private static String describe(RecentItem recent) {
        String kind =
                switch (recent.getType()) {
                    case "artist" -> "Artist";
                    case "album" -> "Album";
                    case "show" -> "Podcast";
                    case "playlist" -> "Playlist";
                    default -> SearchSongs.isEpisode(recent) ? "Episode" : "Song";
                };
        String by = recent.getSinger();
        if (kind.equals("Artist") || SearchSongs.isBlank(by)) {
            return kind;
        }
        return kind + " • " + Lang.name(by);
    }

    /** Whether the row has the menu of a song or episode. */
    boolean hasMenu() {
        return menuButton || (recent != null && isSong(recent));
    }

    /** Whether any button stands at the end of the row. */
    boolean hasButtons() {
        return menuButton || saveButton || playButton || removeButton;
    }

    /** The song or episode of the row for the player, or null. */
    SongsModel song() {
        if (hit != null) {
            return SearchSongs.of(hit);
        }
        return recent == null ? null : SearchSongs.of(recent);
    }
}
