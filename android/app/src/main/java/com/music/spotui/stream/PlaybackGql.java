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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

final class PlaybackGql {
    static final String URL = "https://api-partner.spotify.com/pathfinder/v2/query";
    static final String TRACK = "a8ef9e9f02b836feb0da3003c31dbb30decc6f4b473ef89ca88c882386d668de";
    static final String NPV_ARTIST = "e1ae46a21911a3075c1aa29bf09a6c60f9a45b6a2b1132429f10ad06c299b5d7";
    private static final int LIMIT = 4 * 1024 * 1024;
    private PlaybackGql() { }

    static final class Failure extends Exception {
        final int status;
        Failure(int status, String message) { super(message); this.status = status; }
    }

    static String body(String operation, String hash, JSONObject variables) throws Exception {
        JSONObject query = new JSONObject().put("version", 1).put("sha256Hash", hash);
        return new JSONObject().put("operationName", operation).put("variables", variables)
                .put("extensions", new JSONObject().put("persistedQuery", query)).toString();
    }

    static JSONObject data(String text) throws Exception {
        JSONObject root = new JSONObject(text);
        JSONObject data = root.optJSONObject("data");
        JSONArray errors = root.optJSONArray("errors");
        if (data == null) {
            String message = errors != null && errors.length() > 0 ? errors.optJSONObject(0).optString("message", "error") : "No data";
            throw new Failure(200, message.length() > 80 ? message.substring(0, 80) : message);
        }
        return data;
    }

    static final String AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36";

    static JSONObject query(String operation, String hash, JSONObject variables) throws Exception {
        try {
            return direct(operation, hash, variables);
        } catch (Failure error) {
            if (error.status == 401) {
                com.music.spotui.data.api.SpotifyTokenProvider.INSTANCE.invalidateReadToken();
                return direct(operation, hash, variables);
            }
            throw error;
        }
    }

    static JSONObject direct(String operation, String hash, JSONObject variables) throws Exception {
        String token = PlaybackArtistsData.token();
        HttpURLConnection connection = (HttpURLConnection) new URL(URL).openConnection();
        try {
            connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(8000); connection.setReadTimeout(10000);
            connection.setRequestMethod("POST"); connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("App-Platform", "WebPlayer");
            connection.setRequestProperty("User-Agent", AGENT);
            connection.setRequestProperty("Origin", "https://open.spotify.com");
            connection.setRequestProperty("Referer", "https://open.spotify.com/");
            byte[] payload = body(operation, hash, variables).getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = connection.getOutputStream()) { output.write(payload); }
            int status = connection.getResponseCode();
            if (status != 200) { throw new Failure(status, operation + " HTTP " + status); }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) > 0) {
                    if (output.size() + count > LIMIT) { throw new Failure(status, operation + " response too large"); }
                    output.write(buffer, 0, count);
                }
            }
            return data(new String(output.toByteArray(), StandardCharsets.UTF_8));
        } finally { connection.disconnect(); }
    }

    static JSONObject track(String trackId) throws Exception {
        return query("getTrack", TRACK, new JSONObject().put("uri", "spotify:track:" + trackId)).getJSONObject("trackUnion");
    }

    static JSONObject npvArtist(String artistId, String trackId) throws Exception {
        JSONObject variables = new JSONObject().put("artistUri", "spotify:artist:" + artistId).put("trackUri", "spotify:track:" + trackId)
                .put("contributorsLimit", 50).put("contributorsOffset", 0).put("enableRelatedVideos", false).put("enableRelatedAudioTracks", false);
        return query("queryNpvArtist", NPV_ARTIST, variables);
    }

    /** The text {@code key} of {@code holder}, or an empty one when it is missing or null. */
    static String text(JSONObject holder, String key) {
        return holder == null || holder.isNull(key) ? "" : holder.optString(key, "");
    }

    /** The array "items" of the object {@code key} in {@code holder}; empty when there is none. */
    static JSONArray items(JSONObject holder, String key) {
        JSONObject list = holder == null ? null : holder.optJSONObject(key);
        JSONArray items = list == null ? null : list.optJSONArray("items");
        return items == null ? new JSONArray() : items;
    }

    static String image(JSONObject holder, int preferred) {
        JSONArray sources = holder == null ? null : holder.optJSONArray("sources");
        if (sources == null || sources.length() == 0) { return ""; }
        String best = ""; int bestScore = Integer.MAX_VALUE;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i); if (source == null) { continue; }
            String url = source.optString("url", ""); if (!url.startsWith("https://")) { continue; }
            int size = Math.max(source.optInt("width", source.optInt("maxWidth", 0)), source.optInt("height", source.optInt("maxHeight", 0)));
            int score = size == 0 ? 100000 : Math.abs(size - preferred);
            if (score < bestScore) { best = url; bestScore = score; }
        }
        return best;
    }

    static String id(String uri, String kind) {
        String prefix = "spotify:" + kind + ":";
        if (uri == null || !uri.startsWith(prefix)) { return ""; }
        String id = uri.substring(prefix.length());
        return PlaybackArtistsData.isId(id) ? id : "";
    }
}
