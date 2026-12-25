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

package com.music.spotui.data.cache;

import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Stores the account key and version alongside cached feed entries. */
final class FeedSnapshot {
    static final int VERSION = 3;
    static final String FILE_NAME = "feeds.json";
    static final String TEMP_FILE_NAME = "feeds.json.tmp";

    private final JSONObject contents;

    FeedSnapshot(String accountKey) throws JSONException {
        contents = new JSONObject();
        contents.put("version", VERSION);
        contents.put("accountKey", accountKey);
        for (String name : new String[]{"home", "albums", "artists", "library", "followedArtists", "account", "likedSongs"}) {
            contents.put(name, JSONObject.NULL);
        }
        contents.put("playlistSongs", new JSONObject());
        contents.put("playlists", new JSONObject());
        contents.put("likedSongsUpdatedAtMs", 0L);
        contents.put("likedSongsSignature", "");
        contents.put("playlistUpdatedAtMs", new JSONObject());
        contents.put("playlistSignatures", new JSONObject());
    }

    FeedSnapshot(JSONObject contents) {
        this.contents = contents;
    }

    /**
     * Reads a version 3 file as the previous build did, checking every value with the codecs
     * the catalog reads it with. Returns null when it is malformed or written by a newer build.
     */
    static FeedSnapshot parse(byte[] bytes) {
        try {
            FeedSnapshot loaded = new FeedSnapshot(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
            if (loaded.version() > VERSION) throw new JSONException("Unsupported snapshot version");
            FeedSnapshotJson.validate(loaded);
            if (loaded.version() < VERSION) {
                Object liked = loaded.get(SnapshotParts.LIKED);
                if (liked instanceof JSONArray tracks && hasMissingCover(tracks)) loaded.put(SnapshotParts.LIKED, null);
                JSONObject playlists = loaded.entries("playlistSongs");
                if (playlists != null) {
                    Iterator<String> ids = playlists.keys();
                    while (ids.hasNext()) {
                        if (hasMissingCover(playlists.getJSONArray(ids.next()))) ids.remove();
                    }
                }
                loaded.put("version", VERSION);
            }
            return loaded;
        } catch (JSONException | ClassCastException malformed) {
            SnapshotFiles.log("offline catalog file of an older build cannot be read: " + malformed.getMessage() + "; it is left as it is");
            return null;
        }
    }

    private static boolean hasMissingCover(JSONArray tracks) throws JSONException {
        for (int i = 0; i < tracks.length(); i++) {
            if (SnapshotParts.isBlank(tracks.getJSONObject(i).getString("coverUri"))) return true;
        }
        return false;
    }

    String accountKey() { return contents.optString("accountKey"); }
    int version() { return contents.optInt("version", VERSION); }
    Object get(String key) { return contents.opt(key); }
    JSONObject entries(String key) { return contents.optJSONObject(key); }

    FeedSnapshot copy() throws JSONException {
        return new FeedSnapshot(new JSONObject(contents.toString()));
    }

    void put(String key, Object value) throws JSONException {
        contents.put(key, value == null ? JSONObject.NULL : value);
    }

    String encode() { return contents.toString(); }
}
