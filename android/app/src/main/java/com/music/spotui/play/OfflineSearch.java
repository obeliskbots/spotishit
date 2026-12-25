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
import android.os.SystemClock;
import com.music.spotui.AppContext;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.stream.PlaybackOfflineNetwork;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Answers searches from the downloaded songs while the phone is offline. */
final class OfflineSearch {
    private static final Pattern TRACK_ID = Pattern.compile("[A-Za-z0-9]{22}");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final int SUGGESTIONS = 30;
    private static final int RESULTS = 400;
    private static final int TOP = 5;
    private static final long KEEP_MS = 5000;

    /** The answers given in the last seconds, by query. The page compares them by identity. */
    private static final Map<String, SearchApi.Result> SUGGESTED = new RecentAnswers<>();
    private static final Map<String, SearchApi.Page> PAGES = new RecentAnswers<>();
    private static long loaded;

    private OfflineSearch() { }

    private static final class RecentAnswers<T> extends LinkedHashMap<String, T> {
        RecentAnswers() { super(32, .75f, true); }
        @Override protected boolean removeEldestEntry(Map.Entry<String, T> eldest) { return size() > 32; }
    }

    /** Suggestions for [query], or null while the phone is online. */
    static synchronized SearchApi.Result suggest(String query) {
        Context context = offlineContext();
        if (context == null) return null;
        SearchApi.Result result = SUGGESTED.get(query);
        if (result == null) {
            result = new SearchApi.Result();
            result.query = query.toLowerCase(Locale.ROOT);
            result.at = loaded;
            result.hits = find(DownloadCacheKt.getDownloadedSongs(context), query, SUGGESTIONS);
            SUGGESTED.put(query, result);
        }
        return result;
    }

    /** The results page for [query], or null while the phone is online. */
    static synchronized SearchApi.Page page(String query) {
        Context context = offlineContext();
        if (context == null) return null;
        SearchApi.Page page = PAGES.get(query);
        if (page == null) {
            page = new SearchApi.Page();
            page.query = query.toLowerCase(Locale.ROOT);
            page.at = loaded;
            page.tracks = find(DownloadCacheKt.getDownloadedSongs(context), query, RESULTS);
            page.top = new ArrayList<>(page.tracks.subList(0, Math.min(TOP, page.tracks.size())));
            PAGES.put(query, page);
        }
        return page;
    }

    /** The app's context while the phone is offline, else null. Answers older than [KEEP_MS] are dropped. */
    private static Context offlineContext() {
        boolean offline = PlaybackOfflineNetwork.offline();
        long now = SystemClock.elapsedRealtime();
        if (!offline || now - loaded > KEEP_MS) {
            SUGGESTED.clear();
            PAGES.clear();
            loaded = now;
        }
        return offline ? AppContext.get() : null;
    }

    /** The first [most] songs of [songs] whose title, artist and album together contain every word of [query]. */
    static List<SearchApi.Hit> find(List<SongsModel> songs, String query, int most) {
        List<SearchApi.Hit> hits = new ArrayList<>();
        String[] words = plain(query).split("\\s+");
        for (SongsModel song : songs) {
            if (hits.size() == most) break;
            if (!TRACK_ID.matcher(song.getSpotifyTrackId()).matches()) continue;
            if (hasAll(plain(song.getTitle() + " " + song.getSinger() + " " + song.getAlbum()), words)) hits.add(hit(song));
        }
        return hits;
    }

    private static boolean hasAll(String text, String[] words) {
        for (String word : words) if (!text.contains(word)) return false;
        return true;
    }

    private static SearchApi.Hit hit(SongsModel song) {
        SearchApi.Hit hit = new SearchApi.Hit();
        hit.type = SearchApi.TRACK;
        hit.id = song.getSpotifyTrackId();
        hit.uri = "spotify:track:" + hit.id;
        hit.title = song.getTitle();
        hit.artists = song.getSinger();
        hit.album = song.getAlbum();
        hit.image = song.getCoverUri();
        hit.kind = "Downloaded song";
        hit.explicit = song.getExplicit();
        hit.durationMs = song.getDurationMs();
        return hit;
    }

    /** [text] in lower case without accents. */
    private static String plain(String text) {
        return ACCENTS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("").trim().toLowerCase(Locale.ROOT);
    }
}
