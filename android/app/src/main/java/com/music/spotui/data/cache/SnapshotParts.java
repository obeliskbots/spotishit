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

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * How the parts of the offline catalog ({@link FeedSnapshotCache}) are named: one file per category
 * and one per saved track list, each of which names the account and list it was written for.
 */
final class SnapshotParts {
    static final String[] CATEGORIES =
            {"home", "albums", "artists", "library", "followedArtists", "account", "likedSongs"};

    static final String HEADERS = "playlists";
    static final String LIKED = "likedSongs";
    static final String LIBRARY = "library";

    /** The file name of the part that holds the list stored under [partKey]. */
    static String partName(String partKey) {
        if (partKey.startsWith("playlist:")) return "s-" + SnapshotFiles.sha1(partKey.substring("playlist:".length())) + ".json";
        return "c-" + partKey + ".json";
    }

    static String playlistKey(String playlistId) {
        return "playlist:" + playlistId;
    }

    /** True when a part named [name] may hold the list stored under [key]. */
    static boolean keyMatchesName(String name, String key) {
        if (name.startsWith("c-")) return name.equals("c-" + key + ".json");
        if (name.startsWith("s-") && key.startsWith("playlist:")) {
            return name.equals("s-" + SnapshotFiles.sha1(key.substring("playlist:".length())) + ".json");
        }
        return false;
    }

    /**
     * The account and key a part was written for, or null when the part is damaged. A read error
     * that may be temporary is thrown.
     */
    static String[] partHeader(File file) throws IOException {
        String name = file.getName();
        try (Reader reader = SnapshotFiles.reader(file)) {
            if (name.startsWith("s-") || name.equals("c-" + LIKED + ".json")) {
                SongListJson.Part part = SongListJson.read(reader);
                return isBlank(part.account) ? null : new String[]{part.account, part.key};
            }
            JSONObject part = new JSONObject(new JSONTokener(SnapshotFiles.readAll(reader)));
            if (part.optInt("format") != FeedSnapshotCache.FORMAT) return null;
            String account = part.optString("account");
            String key = part.optString("key");
            return isBlank(account) || isBlank(key) ? null : new String[]{account, key};
        } catch (SecurityException denied) {
            // A permission error says nothing about the contents, so the part is not set aside.
            throw new IOException(denied);
        } catch (SongListJson.Malformed | JSONException | RuntimeException damaged) {
            return null;
        }
    }

    /**
     * True when the login folder [login] holds a stored catalog in at least one language: at
     * least one stored list or other part. A folder left empty by a failed first write, or one
     * that holds only the index written before its first part, does not count.
     */
    static boolean isPopulated(File login) {
        File[] variants = login.listFiles(file -> file.isDirectory() && !isUnfinished(file.getName()));
        if (variants == null) return false;
        for (File variant : variants) {
            if (isPopulatedVariant(variant)) return true;
        }
        return false;
    }

    /** True when the language folder [variant] holds at least one part. */
    private static boolean isPopulatedVariant(File variant) {
        String[] stored = new File(variant, "parts").list((dir, name) ->
                (name.startsWith("c-") || name.startsWith("s-")) && name.endsWith(".json"));
        return stored != null && stored.length > 0;
    }

    static boolean isUnfinished(String name) {
        return name.endsWith(".tmp") || name.endsWith(".gone");
    }

    static boolean isBlank(String value) {
        return value == null || kotlin.text.StringsKt.isBlank(value);
    }
}
