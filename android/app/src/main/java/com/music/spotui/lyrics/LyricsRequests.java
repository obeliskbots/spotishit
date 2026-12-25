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

package com.music.spotui.lyrics;

import android.content.Context;
import com.music.spotui.data.api.LyricsApi;
import com.music.spotui.data.entity.LyricLine;
import com.music.spotui.data.entity.Lyrics;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONObject;

/** The requests for lyrics that {@link SpicyData} makes itself. Other sources have classes of their own. */
final class LyricsRequests {
    private LyricsRequests() {}

    /** The entry of the Spicy Lyrics catalog for {@code track}, or null. */
    static JSONObject catalog(String track, String clientKey) throws Exception {
        JSONObject response = getJson("https://api.spicylyrics.org/v1/lyrics/" + track, clientKey);
        return response == null ? null : SpicyCatalog.parseResponse(response, track);
    }

    /** The lyrics that the listener's account gives for {@code track}, or null. */
    static JSONObject spotify(Context context, String track) throws Exception {
        Lyrics lyrics = LyricsApi.spotifyForSpicy(context, track);
        if (lyrics == null) return null;
        boolean synced = lyrics.getSynced();
        JSONArray lines = new JSONArray();
        for (LyricLine line : lyrics.getLines()) {
            if (line.getText().trim().isEmpty()) continue;
            long start = synced ? line.getTimeMs() : -1;
            lines.put(
                    new JSONObject()
                            .put("text", line.getText())
                            .put("start", start)
                            .put("end", synced ? start + 5000 : -1));
        }
        if (synced) {
            for (int i = 0; i + 1 < lines.length(); i++) {
                lines.getJSONObject(i).put("end", lines.getJSONObject(i + 1).optLong("start"));
            }
        }
        return lines.length() == 0
                ? null
                : new JSONObject()
                        .put("mode", synced ? "Line" : "Static")
                        .put("source", "Spotify")
                        .put("exactMatch", true)
                        .put("lines", lines);
    }

    private static JSONObject getJson(String address, String clientKey) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(15_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty(
                "User-Agent", "Spotishit (https://github.com/obeliskbots/spotishit)");
        connection.setRequestProperty("Accept", "application/json");
        if (clientKey != null) {
            connection.setRequestProperty("Authorization", "Bearer " + clientKey);
        }
        try {
            int status = connection.getResponseCode();
            if (clientKey != null) {
                if (!SpicyCatalog.hasLyrics(status)) return null;
            } else {
                if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
                if (status != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + status);
            }
            try (InputStream input = connection.getInputStream()) {
                return SpicyCatalog.readJson(input, SpicyCatalog.MAX_LYRICS_BYTES);
            }
        } finally {
            connection.disconnect();
        }
    }

    /** The entry of LRCLIB for this very version of the song, or null. */
    static JSONObject lrclib(String title, String artist, String album, long duration)
            throws Exception {
        // Without a length the name alone matches any version of the song.
        if (duration <= 0) return null;
        String clean = title.replaceAll("(?i)\\s*\\((?:feat\\.?|ft\\.?).*?\\)", "").trim();
        String primary = artist.split(",| feat\\. | & ", 2)[0].trim();
        JSONObject raw = null;
        for (String[] query : new String[][] {{title, artist}, {clean, primary}}) {
            String address = "https://lrclib.net/api/get?track_name="
                    + URLEncoder.encode(query[0], "UTF-8")
                    + "&artist_name="
                    + URLEncoder.encode(query[1], "UTF-8");
            if (duration > 0) address += "&duration=" + duration / 1000;
            JSONObject found = getJson(address, null);
            if (found != null
                    && found.has("id")
                    && LyricsMatch.sameVersion(found.optString("trackName"), title)
                    && LyricsMatch.sameLength(
                            Math.round(found.optDouble("duration") * 1000), duration)) {
                raw = found;
                break;
            }
        }
        if (raw == null) return null;
        if (raw.optBoolean("instrumental")) {
            return new JSONObject()
                    .put("mode", "Instrumental")
                    .put("source", "LRCLIB")
                    .put(
                            "lines",
                            new JSONArray()
                                    .put(
                                            new JSONObject()
                                                    .put("text", "Instrumental")
                                                    .put("start", 0)
                                                    .put("end", duration)));
        }
        String synced = raw.isNull("syncedLyrics") ? "" : raw.optString("syncedLyrics");
        String plain = raw.isNull("plainLyrics") ? "" : raw.optString("plainLyrics");
        JSONObject data = TtmlLyrics.parseLrc(synced, "LRCLIB");
        return data == null ? TtmlLyrics.parseLrc(plain, "LRCLIB") : data;
    }
}
