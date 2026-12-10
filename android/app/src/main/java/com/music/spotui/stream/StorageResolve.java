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
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Resolves the content delivery address of one encrypted audio file.
 *
 * The protected playback path ({@link ProtectedAssetLoader}) calls this through
 * {@link NbStream#legacy} with the name {@code resolveCdn}. The request goes to the
 * storage-resolve endpoint of the Spotify client service with the playback bearer
 * token, and the first {@code cdnurl} value in the JSON reply is returned. The
 * request headers match the ones the previous release sent for the same call.
 */
final class StorageResolve {
    private static final String BASE =
            "https://guc3-spclient.spotify.com/storage-resolve/v2/files/audio/interactive/11/";
    private static final String QUERY = "?version=10000000&product=9&platform=39&alt=json";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14) Gecko/20100101 Firefox/134.0";

    private StorageResolve() { }

    /**
     * Returns the HTTPS content address for {@code fileId}.
     *
     * @param fileId the audio file identifier from the track metadata
     * @param bearer the bearer token sent in the authorization header
     * @param clientToken the value sent in the client-token header
     * @param appVersion the value sent in the spotify-app-version header
     * @return the first {@code cdnurl} value in the reply
     * @throws IOException when the request fails or the reply has no content address
     */
    static String cdn(String fileId, String bearer, String clientToken, String appVersion) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(BASE + fileId + QUERY).openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(30_000);
            connection.setRequestProperty("accept", "application/json");
            header(connection, "authorization", "Bearer " + bearer);
            header(connection, "client-token", clientToken);
            header(connection, "spotify-app-version", appVersion);
            header(connection, "app-platform", "WebPlayer");
            header(connection, "accept-language", "zh-CN");
            header(connection, "referer", "https://open.spotify.com/");
            header(connection, "user-agent", USER_AGENT);
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("storage-resolve HTTP " + code);
            }
            String body = new String(read(connection.getInputStream()), "UTF-8");
            String url = firstCdnUrl(body);
            if (url.isEmpty()) {
                throw new IllegalStateException("getCDNUrls error");
            }
            return url;
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Sets a request header only when its value is non-empty, as the previous release does
     * when it applies header pairs to the request.
     */
    private static void header(HttpURLConnection connection, String name, String value) {
        if (value != null && !value.isEmpty()) {
            connection.setRequestProperty(name, value);
        }
    }

    /**
     * Returns the first {@code cdnurl} entry of the reply, which is either a string or
     * an array of strings, or an empty string when the reply has none.
     */
    static String firstCdnUrl(String body) throws IOException {
        try {
            JSONObject json = new JSONObject(body);
            Object value = json.opt("cdnurl");
            if (value instanceof JSONArray) {
                JSONArray array = (JSONArray) value;
                for (int i = 0; i < array.length(); i++) {
                    String candidate = array.optString(i, "");
                    if (!candidate.isEmpty()) {
                        return candidate;
                    }
                }
                return "";
            }
            return value instanceof String ? (String) value : "";
        } catch (org.json.JSONException error) {
            throw new IOException("storage-resolve reply is not JSON", error);
        }
    }

    private static byte[] read(InputStream stream) throws IOException {
        try (InputStream input = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }
}
