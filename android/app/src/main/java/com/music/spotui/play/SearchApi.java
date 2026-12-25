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
import android.util.Log;
import com.metrolist.spotify.SpotifyHashProvider;
import com.music.spotui.AppContext;
import com.music.spotui.stream.Lang;
import com.music.spotui.threads.Workers;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

public final class SearchApi {
    static final int QUERY = 0;
    static final int TRACK = 1;
    static final int ARTIST = 2;
    static final int ALBUM = 3;
    static final int PLAYLIST = 4;
    static final int SHOW = 5;
    static final int EPISODE = 6;
    static final int GENRE = 7;

    static final int SQUARE = 0;
    static final int ROUND = 1;
    static final int SOFT = 2;

    private static final String TAG = "SearchApi";
    private static final String GQL = "https://api-partner.spotify.com/pathfinder/v2/query";
    private static final String SUGGEST_HASH = "f244254b94c0e824d458ac216e0f8406a73f2f69a9ff52831a2f78fa774ff6ce";
    private static final String AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";
    private static final long FRESH_MS = 180000;

    static final ExecutorService POOL = Workers.pool("NbPlay-searchapi", 3);

    private static final Map<String, Result> SUGGEST = new LinkedHashMap<String, Result>(64, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > 120;
        }
    };
    private static final Map<String, Page> FULL = new LinkedHashMap<String, Page>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Page> eldest) {
            return size() > 24;
        }
    };
    private static volatile boolean suggestBroken;
    private static volatile long warmedAt;

    private SearchApi() {
    }

    static final class Hit {
        int type;
        int shape;
        String uri = "";
        String id = "";
        String title = "";
        String kind = "";
        String detail = "";
        String image = "";
        String album = "";
        String artists = "";
        String artistId = "";
        boolean explicit;
        int durationMs;

        String subtitle(boolean typed) {
            if (type == TRACK) {
                return typed ? "Song • " + Lang.name(artists) : Lang.name(artists);
            }
            if (detail.length() == 0) {
                return kind;
            }
            return kind.length() == 0 ? Lang.name(detail) : kind + " • " + Lang.name(detail);
        }
    }

    static final class Result {
        String query = "";
        long at;
        List<Hit> hits = new ArrayList<Hit>();
    }

    static final class Page {
        String query = "";
        long at;
        List<Hit> top = new ArrayList<Hit>();
        List<Hit> tracks = new ArrayList<Hit>();
        List<Hit> artists = new ArrayList<Hit>();
        List<Hit> albums = new ArrayList<Hit>();
        List<Hit> playlists = new ArrayList<Hit>();
        List<Hit> shows = new ArrayList<Hit>();
        List<Hit> episodes = new ArrayList<Hit>();
        List<String> order = new ArrayList<String>();
    }

    static final class HashGone extends Exception {
        HashGone(String message) {
            super(message);
        }
    }

    /**
     * The accents of Latin, Greek and Cyrillic letters and the vowel points of Hebrew and Arabic,
     * which listeners leave out. The marks of other scripts are vowels (Hindi, Thai) or make another
     * letter (Japanese), so without them two words would be the same search.
     */
    private static final Pattern ACCENTS =
            Pattern.compile("[\\u0300-\\u036F\\u0591-\\u05C7\\u0610-\\u061A\\u064B-\\u065F\\u0670]+");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    static String norm(String text) {
        if (text == null) {
            return "";
        }
        String s = ACCENTS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
        s = s.replace('’', '\'').replace('‘', '\'').toLowerCase(Locale.ROOT);
        return SPACES.matcher(s).replaceAll(" ").trim();
    }

    static Result cachedSuggest(String key) {
        Result local = OfflineSearch.suggest(key);
        if (local != null) return local;
        synchronized (SUGGEST) {
            return SUGGEST.get(key);
        }
    }

    static boolean fresh(Result r) {
        return r != null && SystemClock.elapsedRealtime() - r.at < FRESH_MS;
    }

    static Page cachedFull(String key) {
        Page local = OfflineSearch.page(key);
        if (local != null) return local;
        synchronized (FULL) {
            Page p = FULL.get(key);
            if (p != null && SystemClock.elapsedRealtime() - p.at > FRESH_MS * 2) {
                return null;
            }
            return p;
        }
    }

    static Result bestPrefix(String key) {
        synchronized (SUGGEST) {
            for (int n = key.length() - 1; n > 0; n--) {
                Result r = SUGGEST.get(key.substring(0, n));
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    public static String token() {
        com.music.spotui.data.api.SpotifyTokenProvider provider = com.music.spotui.data.api.SpotifyTokenProvider.INSTANCE;
        String cached = provider.currentReadToken();
        if (cached != null && cached.length() > 0) {
            return cached;
        }
        Context app = AppContext.get();
        if (app != null) {
            String fresh = provider.readTokenBlocking(app);
            if (fresh != null && fresh.length() > 0) {
                return fresh;
            }
        }
        String fallback = provider.currentReadToken();
        return fallback != null && fallback.length() > 0 ? fallback : null;
    }

    static void warm() {
        if (SystemClock.elapsedRealtime() - warmedAt < 60000) {
            return;
        }
        warmedAt = SystemClock.elapsedRealtime();
        POOL.execute(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    token();
                    c = (HttpURLConnection) new URL(GQL).openConnection();
                    c.setConnectTimeout(6000);
                    c.setReadTimeout(6000);
                    c.setRequestProperty("User-Agent", AGENT);
                    c.setRequestProperty("Origin", "https://open.spotify.com");
                    int code = c.getResponseCode();
                    drain(code >= 400 ? c.getErrorStream() : c.getInputStream());
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) {
                        c.disconnect();
                    }
                }
            }
        });
    }

    private static byte[] drain(InputStream in) throws Exception {
        if (in == null) {
            return new byte[0];
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static JSONObject post(String op, String hash, JSONObject variables) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = token();
            if (token == null) {
                throw new IllegalStateException("Spotify catalog unavailable");
            }
            JSONObject body = new JSONObject();
            body.put("variables", variables);
            body.put("operationName", op);
            JSONObject persisted = new JSONObject();
            persisted.put("version", 1);
            persisted.put("sha256Hash", hash);
            JSONObject extensions = new JSONObject();
            extensions.put("persistedQuery", persisted);
            body.put("extensions", extensions);
            byte[] payload = body.toString().getBytes("UTF-8");
            long started = SystemClock.elapsedRealtime();
            HttpURLConnection c = (HttpURLConnection) new URL(GQL).openConnection();
            try {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setUseCaches(false);
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                c.setFixedLengthStreamingMode(payload.length);
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
                c.setRequestProperty("Accept", "application/json");
                c.setRequestProperty("app-platform", "WebPlayer");
                c.setRequestProperty("Origin", "https://open.spotify.com");
                c.setRequestProperty("Referer", "https://open.spotify.com/");
                c.setRequestProperty("User-Agent", AGENT);
                c.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag());
                OutputStream out = c.getOutputStream();
                out.write(payload);
                out.close();
                int code = c.getResponseCode();
                String text = new String(drain(code >= 400 ? c.getErrorStream() : c.getInputStream()), "UTF-8");
                Log.d(TAG, op + " " + code + " " + (SystemClock.elapsedRealtime() - started) + "ms " + text.length() + "b");
                if (code == 401 && attempt == 0) {
                    com.music.spotui.data.api.SpotifyTokenProvider.INSTANCE.invalidateReadToken();
                    continue;
                }
                if (code == 412 || text.contains("PersistedQueryNotFound")) {
                    throw new HashGone(op);
                }
                if (code != 200) {
                    throw new IllegalStateException(op + " HTTP " + code);
                }
                JSONObject json = new JSONObject(text);
                if (json.optJSONObject("data") == null) {
                    throw new IllegalStateException(op + " empty");
                }
                return json;
            } finally {
                c.disconnect();
            }
        }
        throw new IllegalStateException(op + " HTTP 401");
    }

    static Result suggest(String raw) throws Exception {
        String key = norm(raw);
        Result result = new Result();
        result.query = key;
        if (!suggestBroken) {
            try {
                JSONObject vars = new JSONObject();
                vars.put("query", raw.trim());
                vars.put("limit", 20);
                vars.put("numberOfTopResults", 20);
                vars.put("offset", 0);
                vars.put("includeAuthors", false);
                vars.put("includeAlbumPreReleases", false);
                vars.put("includeEpisodeContentRatingsV2", false);
                JSONObject json = post("searchSuggestions", SUGGEST_HASH, vars);
                JSONArray items = arr(obj(obj(obj(json, "data"), "searchV2"), "topResultsV2"), "itemsV2");
                Set<String> seen = new HashSet<String>();
                for (int i = 0; items != null && i < items.length(); i++) {
                    Hit hit = wrapper(obj(items.optJSONObject(i), "item"));
                    if (hit != null && seen.add(hit.type + hit.uri + hit.title)) {
                        result.hits.add(hit);
                    }
                }
            } catch (HashGone gone) {
                suggestBroken = true;
                Log.w(TAG, "searchSuggestions hash rejected, using searchDesktop");
            }
        }
        if (suggestBroken) {
            Page page = read(raw, 10);
            Set<String> seen = new HashSet<String>();
            for (Hit hit : page.top) {
                if (seen.add(hit.uri)) {
                    result.hits.add(hit);
                }
            }
            for (Hit hit : page.tracks) {
                if (seen.add(hit.uri) && result.hits.size() < 16) {
                    result.hits.add(hit);
                }
            }
        }
        result.at = SystemClock.elapsedRealtime();
        synchronized (SUGGEST) {
            SUGGEST.put(key, result);
        }
        return result;
    }

    /** Asks for the results of [raw], [limit] of each kind, and keeps them for the results page. */
    static Page full(String raw, int limit) throws Exception {
        Page page = read(raw, limit);
        synchronized (FULL) {
            FULL.put(page.query, page);
        }
        return page;
    }

    private static Page read(String raw, int limit) throws Exception {
        String key = norm(raw);
        String hash = SpotifyHashProvider.INSTANCE.getHash("searchDesktop");
        JSONObject vars = new JSONObject();
        vars.put("searchTerm", raw.trim());
        vars.put("offset", 0);
        vars.put("limit", limit);
        vars.put("numberOfTopResults", 5);
        vars.put("includeAudiobooks", true);
        vars.put("includeArtistHasConcertsField", false);
        vars.put("includePreReleases", false);
        vars.put("includeLocalConcertsField", false);
        vars.put("includeAuthors", false);
        JSONObject root = obj(obj(post("searchDesktop", hash, vars), "data"), "searchV2");
        Page page = new Page();
        page.query = key;
        JSONArray top = arr(obj(root, "topResultsV2"), "itemsV2");
        for (int i = 0; top != null && i < top.length(); i++) {
            add(page.top, wrapper(obj(top.optJSONObject(i), "item")));
        }
        JSONArray tracks = arr(obj(root, "tracksV2"), "items");
        for (int i = 0; tracks != null && i < tracks.length(); i++) {
            add(page.tracks, wrapper(obj(tracks.optJSONObject(i), "item")));
        }
        section(page.artists, root, "artists");
        section(page.albums, root, "albumsV2");
        section(page.playlists, root, "playlists");
        section(page.shows, root, "podcasts");
        section(page.episodes, root, "episodes");
        JSONArray chips = arr(root, "chipOrder");
        for (int i = 0; chips != null && i < chips.length(); i++) {
            String name = s(chips.optJSONObject(i), "typeName");
            if (name.length() > 0) {
                page.order.add(name);
            }
        }
        page.at = SystemClock.elapsedRealtime();
        return page;
    }

    private static void section(List<Hit> into, JSONObject root, String name) {
        JSONArray items = arr(obj(root, name), "items");
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null && item.has("item") && !item.has("data")) {
                item = obj(item, "item");
            }
            add(into, wrapper(item));
        }
    }

    private static void add(List<Hit> into, Hit hit) {
        if (hit != null) {
            into.add(hit);
        }
    }

    private static JSONObject obj(JSONObject o, String key) {
        return o == null ? null : o.optJSONObject(key);
    }

    private static JSONArray arr(JSONObject o, String key) {
        return o == null ? null : o.optJSONArray(key);
    }

    private static String s(JSONObject o, String key) {
        if (o == null || o.isNull(key)) {
            return "";
        }
        Object value = o.opt(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static String last(String uri) {
        int at = uri.lastIndexOf(':');
        return at < 0 ? uri : uri.substring(at + 1);
    }

    private static String image(JSONObject holder, int want) {
        JSONArray sources = arr(holder, "sources");
        if (sources == null || sources.length() == 0) {
            return "";
        }
        String best = "";
        int bestWidth = 0;
        String fallback = "";
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.optJSONObject(i);
            String url = s(src, "url");
            if (url.length() == 0) {
                continue;
            }
            if (fallback.length() == 0) {
                fallback = url;
            }
            int w = src.optInt("width", 0);
            if (w <= 0) {
                continue;
            }
            boolean better;
            if (best.length() == 0) {
                better = true;
            } else if (bestWidth < want) {
                better = w > bestWidth;
            } else {
                better = w >= want && w < bestWidth;
            }
            if (better) {
                best = url;
                bestWidth = w;
            }
        }
        return best.length() > 0 ? best : fallback;
    }

    private static String names(JSONObject artists) {
        JSONArray items = arr(artists, "items");
        StringBuilder out = new StringBuilder();
        for (int i = 0; items != null && i < items.length(); i++) {
            String name = s(obj(items.optJSONObject(i), "profile"), "name");
            if (name.length() == 0) {
                continue;
            }
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(name);
        }
        return out.toString();
    }

    private static String firstArtist(JSONObject artists) {
        JSONArray items = arr(artists, "items");
        return items == null || items.length() == 0 ? "" : last(s(items.optJSONObject(0), "uri"));
    }

    private static String cap(String type) {
        if (type.length() == 0) {
            return "Album";
        }
        if (type.equals("EP")) {
            return "EP";
        }
        return type.substring(0, 1) + type.substring(1).toLowerCase(Locale.ROOT);
    }

    static Hit wrapper(JSONObject w) {
        if (w == null) {
            return null;
        }
        String tn = s(w, "__typename");
        JSONObject d = obj(w, "data");
        if (d == null) {
            return null;
        }
        Hit h = new Hit();
        h.uri = s(d, "uri");
        h.id = last(h.uri);
        if (tn.equals("SearchAutoCompleteEntity")) {
            h.type = QUERY;
            h.title = s(d, "text");
            return h.title.length() == 0 ? null : h;
        }
        String dt = s(d, "__typename");
        if (tn.equals("TrackResponseWrapper") && dt.equals("Track")) {
            h.type = TRACK;
            String id = s(d, "id");
            if (id.length() > 0) {
                h.id = id;
            }
            h.title = s(d, "name");
            h.artists = names(obj(d, "artists"));
            h.artistId = firstArtist(obj(d, "artists"));
            JSONObject album = obj(d, "albumOfTrack");
            h.album = s(album, "name");
            h.image = image(obj(album, "coverArt"), 300);
            h.explicit = "EXPLICIT".equals(s(obj(d, "contentRating"), "label"));
            h.durationMs = obj(d, "duration") == null ? 0 : obj(d, "duration").optInt("totalMilliseconds", 0);
            h.kind = "Song";
        } else if (tn.equals("ArtistResponseWrapper") && dt.equals("Artist")) {
            h.type = ARTIST;
            h.shape = ROUND;
            h.title = s(obj(d, "profile"), "name");
            h.image = image(obj(obj(d, "visuals"), "avatarImage"), 300);
            h.kind = "Artist";
        } else if (tn.equals("AlbumResponseWrapper") && dt.equals("Album")) {
            h.type = ALBUM;
            h.title = s(d, "name");
            h.artists = names(obj(d, "artists"));
            h.image = image(obj(d, "coverArt"), 300);
            h.kind = cap(s(d, "type"));
            h.detail = h.artists;
        } else if (tn.equals("PlaylistResponseWrapper") && dt.equals("Playlist")) {
            h.type = PLAYLIST;
            h.title = s(d, "name");
            JSONArray images = arr(obj(d, "images"), "items");
            h.image = images == null || images.length() == 0 ? "" : image(images.optJSONObject(0), 300);
            h.kind = "Playlist";
            h.detail = s(obj(obj(d, "ownerV2"), "data"), "name");
        } else if (tn.equals("PodcastResponseWrapper") && dt.equals("Podcast")) {
            h.type = SHOW;
            h.shape = SOFT;
            h.title = s(d, "name");
            h.image = image(obj(d, "coverArt"), 300);
            h.kind = "Podcast";
            h.detail = s(obj(d, "publisher"), "name");
        } else if (tn.equals("AudiobookResponseWrapper") && dt.equals("Audiobook")) {
            h.type = SHOW;
            h.shape = SOFT;
            h.title = s(d, "name");
            h.image = image(obj(d, "coverArt"), 300);
            h.kind = "Audiobook";
            JSONArray authors = arr(d, "authorsV2");
            h.detail = authors == null || authors.length() == 0 ? "" : s(authors.optJSONObject(0), "name");
        } else if (tn.equals("EpisodeResponseWrapper") && dt.equals("Episode")) {
            h.type = EPISODE;
            h.shape = SOFT;
            h.title = s(d, "name");
            h.image = image(obj(d, "coverArt"), 300);
            JSONObject show = obj(obj(d, "podcastV2"), "data");
            h.album = s(show, "name");
            if (h.image.length() == 0) {
                h.image = image(obj(show, "coverArt"), 300);
            }
            h.kind = "Episode";
            h.detail = h.album;
            h.explicit = "EXPLICIT".equals(s(obj(d, "contentRating"), "label"));
            h.durationMs = obj(d, "duration") == null ? 0 : obj(d, "duration").optInt("totalMilliseconds", 0);
        } else if (tn.equals("GenreResponseWrapper") && dt.equals("Genre")) {
            h.type = GENRE;
            h.shape = SOFT;
            h.title = s(d, "name");
            h.image = image(obj(d, "image"), 300);
            h.kind = "Genre";
        } else {
            return null;
        }
        return h.title.length() == 0 ? null : h;
    }
}
