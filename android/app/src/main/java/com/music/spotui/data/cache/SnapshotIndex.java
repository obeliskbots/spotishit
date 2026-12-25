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

import java.util.Iterator;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Changes to the index of one account folder of the offline catalog ({@link FeedSnapshotCache}),
 * which holds the refresh times, signatures and incomplete marks of its lists. An index in use is
 * never changed in place; a copy takes its place once it is written.
 */
final class SnapshotIndex {
    /**
     * Index entry naming the lists stored while they were still loading, with their row counts (see
     * {@link FeedSnapshotCache#saveSongs}).
     */
    static final String INCOMPLETE = "incompleteLists";

    static final String[] PLAYLIST_META =
            {"playlistUpdatedAtMs", "playlistFullyRefreshedAtMs", "playlistSignatures"};

    /** True when [owner] records the list under [partKey] as written while it was still loading. */
    static boolean isIncomplete(JSONObject owner, String partKey) {
        JSONObject flags = owner == null ? null : owner.optJSONObject(INCOMPLETE);
        return flags != null && flags.has(partKey);
    }

    /** Sets the refresh time and signature of the list under [partKey] in [updated] to none. */
    static void clearFreshness(JSONObject updated, String partKey) throws JSONException {
        if (partKey.equals(SnapshotParts.LIKED)) {
            updated.put("likedSongsUpdatedAtMs", 0L);
            updated.put("likedSongsSignature", "");
        } else {
            String playlistId = partKey.substring("playlist:".length());
            putNested(updated, "playlistUpdatedAtMs", playlistId, 0L);
            putNested(updated, "playlistFullyRefreshedAtMs", playlistId, 0L);
            putNested(updated, "playlistSignatures", playlistId, "");
        }
    }

    static JSONObject newIndex(String accountKey) throws JSONException {
        JSONObject created = new JSONObject();
        created.put("format", FeedSnapshotCache.FORMAT);
        created.put("accountKey", accountKey);
        created.put("likedSongsUpdatedAtMs", 0L);
        created.put("likedSongsSignature", "");
        created.put("playlistUpdatedAtMs", new JSONObject());
        created.put("playlistFullyRefreshedAtMs", new JSONObject());
        created.put("playlistSignatures", new JSONObject());
        return created;
    }

    /** A new object holding the same top-level values; nested values are shared, never changed. */
    static JSONObject shallowCopy(JSONObject source) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            copy.put(key, source.get(key));
        }
        return copy;
    }

    static void putNested(JSONObject owner, String name, String key, Object value) throws JSONException {
        JSONObject current = owner.optJSONObject(name);
        JSONObject updated = current == null ? new JSONObject() : shallowCopy(current);
        updated.put(key, value);
        owner.put(name, updated);
    }

    static void removeNested(JSONObject owner, String name, String key) throws JSONException {
        JSONObject current = owner.optJSONObject(name);
        if (current == null || !current.has(key)) return;
        JSONObject updated = shallowCopy(current);
        updated.remove(key);
        owner.put(name, updated);
    }
}
