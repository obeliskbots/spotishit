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
