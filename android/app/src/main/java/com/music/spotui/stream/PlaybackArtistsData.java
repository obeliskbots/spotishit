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

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class PlaybackArtistsData {
    static final class Entry {
        final String id;
        final String name;
        final String kind;
        final String artists;
        String image;
        volatile Boolean saved;
        volatile boolean pending;
        volatile long revision;
        Entry(String id, String name, String kind, String image, String artists) {
            this.id = id; this.name = name; this.kind = kind; this.image = image; this.artists = artists;
        }
        boolean artist() { return "Artist".equals(kind); }
        String uri() { return "spotify:" + (artist() ? "artist:" : "album:") + id; }
    }
    private static final Map<String, List<Entry>> CACHE = new LinkedHashMap<String, List<Entry>>(64, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, List<PlaybackArtistsData.Entry>> item) { return size() > 64; }
    };
    private static final Map<String, String> PORTRAITS = new LinkedHashMap<String, String>(128, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, String> item) { return size() > 128; }
    };
    private PlaybackArtistsData() { }
    static String string(Object object, String method) {
        try { Object value = PlaybackReflect.call(object, method); return value == null ? "" : String.valueOf(value); }
        catch (Throwable ignored) { return ""; }
    }
    static boolean id(String id) { return id != null && id.matches("[A-Za-z0-9]{22}"); }
    static String extractTrackId(String spotifyTrackId, String url) {
        if (id(spotifyTrackId)) { return spotifyTrackId; }
        if (url != null && url.startsWith("spotify:track:")) {
            String raw = url.substring("spotify:track:".length());
            int cut = raw.indexOf('|');
            if (cut >= 0) { raw = raw.substring(0, cut); }
            int query = raw.indexOf('?');
            if (query >= 0) { raw = raw.substring(0, query); }
            if (id(raw)) { return raw; }
        }
        return "";
    }
    static Object suspend(Object target, String method, Object... arguments) throws Exception {
        return PlaybackReflect.stat("com.music.spotui.play.Refl", "suspendN", target, method, arguments, 12000L);
    }
    static String token() throws Exception {
        Object value = PlaybackReflect.stat("com.music.spotui.play.SearchApi", "token");
        if (!(value instanceof String) || ((String) value).isEmpty()) { throw new IllegalStateException("Catalog token unavailable"); }
        return (String) value;
    }
    static String userToken() throws Exception {
        com.music.spotui.data.api.SpotifyTokenProvider provider = com.music.spotui.data.api.SpotifyTokenProvider.INSTANCE;
        if (!provider.isTokenValid()) {
            Object app = PlaybackReflect.stat("com.music.spotui.play.Refl", "app");
            if (app != null) { suspend(provider, "ensureToken", app); }
        }
        String value = com.metrolist.spotify.Spotify.INSTANCE.getAccessToken();
        if (value == null || value.isEmpty() || !provider.isTokenValid()) {
            throw new IllegalStateException("Primary account unavailable");
        }
        return value;
    }
    static String image(Object object) {
        try {
            Object images = PlaybackReflect.call(object, "getImages");
            if (images instanceof List && !((List<?>) images).isEmpty()) { return string(((List<?>) images).get(0), "getUrl"); }
        } catch (Throwable ignored) { }
        return "";
    }
    static List<Entry> parse(Object track) throws Exception {
        List<Entry> result = new ArrayList<>(); java.util.HashSet<String> seen = new java.util.HashSet<>();
        Object artists = PlaybackReflect.call(track, "getArtists");
        if (artists instanceof List) {
            for (Object artist : (List<?>) artists) {
                String id = string(artist, "getId"); String name = string(artist, "getName");
                if (id(id) && !name.isEmpty() && seen.add(id) && result.size() < 24) { result.add(new Entry(id, name, "Artist", image(artist), "")); }
            }
        }
        Object album = PlaybackReflect.call(track, "getAlbum"); String albumId = string(album, "getId");
        if (id(albumId)) {
            String kind = "single".equalsIgnoreCase(string(album, "getAlbumType")) ? "Single" : "Album";
            List<String> names = new ArrayList<>(); for (Entry artist : result) { names.add(artist.name); }
            result.add(new Entry(albumId, string(album, "getName"), kind, image(album), String.join(", ", names)));
        }
        if (result.isEmpty()) { throw new IllegalStateException("No artist metadata"); }
        return result;
    }
    static List<Entry> copy(List<Entry> entries) {
        List<Entry> result = new ArrayList<>(); for (Entry entry : entries) { result.add(new Entry(entry.id, entry.name, entry.kind, entry.image, entry.artists)); }
        return result;
    }
    static List<Entry> parseGql(JSONObject track) {
        List<Entry> result = new ArrayList<>(); java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (String group : new String[]{"firstArtist", "otherArtists"}) {
            JSONObject holder = track.optJSONObject(group); JSONArray items = holder == null ? null : holder.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject artist = items.optJSONObject(i); if (artist == null) { continue; }
                String id = artist.optString("id", ""); if (!id(id)) { id = PlaybackGql.id(artist.optString("uri", ""), "artist"); }
                JSONObject profile = artist.optJSONObject("profile"); String name = profile == null ? "" : profile.optString("name", "");
                JSONObject visuals = artist.optJSONObject("visuals");
                String image = PlaybackGql.image(visuals == null ? null : visuals.optJSONObject("avatarImage"), 300);
                if (id(id) && !name.isEmpty() && seen.add(id) && result.size() < 24) { result.add(new Entry(id, name, "Artist", image, "")); }
            }
        }
        JSONObject album = track.optJSONObject("albumOfTrack");
        String albumId = album == null ? "" : album.optString("id", "");
        if (album != null && !id(albumId)) { albumId = PlaybackGql.id(album.optString("uri", ""), "album"); }
        if (id(albumId)) {
            String type = album.optString("type", "");
            String kind = "SINGLE".equalsIgnoreCase(type) ? "Single" : "EP".equalsIgnoreCase(type) ? "EP" : "Album";
            List<String> names = new ArrayList<>(); for (Entry artist : result) { if (artist.artist()) { names.add(artist.name); } }
            result.add(new Entry(albumId, album.optString("name", ""), kind, PlaybackGql.image(album.optJSONObject("coverArt"), 300), String.join(", ", names)));
        }
        return result;
    }
    static List<Entry> load(String trackId) throws Exception {
        if (!id(trackId)) { throw new IllegalArgumentException("Track identity unavailable"); }
        token(); List<Entry> cached; synchronized (CACHE) { cached = CACHE.get(trackId); }
        if (cached != null) { return copy(cached); }
        List<Entry> entries = null; Throwable first = null;
        try { entries = parseGql(PlaybackGql.track(trackId)); if (entries.isEmpty()) { entries = null; throw new IllegalStateException("No artist metadata"); } }
        catch (Throwable error) { first = error; }
        if (entries == null) {
            try {
                Object spotify = PlaybackReflect.owner("com.metrolist.spotify.Spotify");
                Object track = suspend(spotify, "track-gIAlu-s", trackId); if (track == null) { throw new IllegalStateException("Track metadata unavailable"); }
                entries = parse(track);
            } catch (Throwable error) {
                android.util.Log.w("SpotishitArtists", "artist lookup failed track=" + trackId + " gql=" + describe(first) + " rest=" + describe(error));
                throw error instanceof Exception ? (Exception) error : new IllegalStateException(error);
            }
        }
        synchronized (CACHE) { CACHE.put(trackId, copy(entries)); }
        return entries;
    }
    static String describe(Throwable error) {
        if (error == null) { return "none"; }
        Throwable root = error instanceof java.lang.reflect.InvocationTargetException && error.getCause() != null ? error.getCause() : error;
        String message = root.getMessage() == null ? "" : root.getMessage().replaceAll("[A-Za-z0-9_-]{40,}", "…");
        return root.getClass().getSimpleName() + (message.isEmpty() ? "" : ":" + (message.length() > 80 ? message.substring(0, 80) : message));
    }
    static void portrait(Entry entry) {
        if (!entry.artist() || !entry.image.isEmpty()) { return; }
        synchronized (PORTRAITS) { String image = PORTRAITS.get(entry.id); if (image != null) { entry.image = image; return; } }
        try { Object artist = suspend(PlaybackReflect.owner("com.metrolist.spotify.Spotify"), "artist-gIAlu-s", entry.id); entry.image = image(artist); if (!entry.image.isEmpty()) { synchronized (PORTRAITS) { PORTRAITS.put(entry.id, entry.image); } } }
        catch (Throwable ignored) { }
    }
    static String containsUrl(List<Entry> entries) throws Exception {
        List<String> uris = new ArrayList<>(); for (Entry entry : entries) { if (id(entry.id)) { uris.add(entry.uri()); } }
        return "https://api.spotify.com/v1/me/library/contains?uris=" + URLEncoder.encode(String.join(",", uris), StandardCharsets.UTF_8.name());
    }
    static void status(List<Entry> entries) throws Exception {
        long[] versions = new long[entries.size()]; for (int i = 0; i < entries.size(); i++) { versions[i] = entries.get(i).revision; }
        HttpURLConnection connection = (HttpURLConnection) new URL(containsUrl(entries)).openConnection();
        try {
            connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(6000); connection.setReadTimeout(6000);
            connection.setRequestProperty("Authorization", "Bearer " + userToken()); connection.setRequestProperty("Accept", "application/json");
            if (connection.getResponseCode() != 200) { return; }
            byte[] bytes; try (java.io.InputStream input = connection.getInputStream()) { java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[2048]; int count; while ((count = input.read(buffer)) > 0) { if (output.size() + count > 65536) { throw new IllegalStateException("Status too large"); } output.write(buffer, 0, count); } bytes = output.toByteArray(); }
            applyStatus(entries, new JSONArray(new String(bytes, StandardCharsets.UTF_8)), versions);
        } finally { connection.disconnect(); }
    }
    static void applyStatus(List<Entry> entries, JSONArray statuses) {
        applyStatus(entries, statuses, null);
    }
    static void applyStatus(List<Entry> entries, JSONArray statuses, long[] versions) {
        if (statuses.length() != entries.size()) { return; }
        for (int i = 0; i < entries.size(); i++) { Object value = statuses.opt(i); if (value instanceof Boolean && !entries.get(i).pending && (versions == null || entries.get(i).revision == versions[i])) { entries.get(i).saved = (Boolean) value; } }
    }
    static boolean save(Entry entry, boolean saved) throws Exception {
        if (!id(entry.id)) { return false; } userToken();
        Object result = suspend(PlaybackReflect.owner("com.metrolist.spotify.Spotify"), saved ? "addToLibrary-gIAlu-s" : "removeFromLibrary-gIAlu-s", Collections.singletonList(entry.uri()));
        if (result == null || !"kotlin.Unit".equals(result.getClass().getName())) { return false; }
        entry.saved = saved; entry.revision++; return true;
    }
}
