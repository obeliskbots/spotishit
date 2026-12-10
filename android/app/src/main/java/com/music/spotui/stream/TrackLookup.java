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

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Track metadata (title, artists, album, cover, length) read with the catalog's GraphQL
 * `getTrack` query. Used where the REST track lookup is not answered, for example when a Spotify
 * Connect command names a track that is not in Spotishit's queue. Call off the main thread.
 */
public final class TrackLookup {
    /** One track's metadata. */
    public static final class Track {
        public final String name;
        public final String artists;
        public final String album;
        public final String cover;
        public final int durationMs;
        public final boolean explicit;

        Track(String name, String artists, String album, String cover, int durationMs, boolean explicit) {
            this.name = name;
            this.artists = artists;
            this.album = album;
            this.cover = cover;
            this.durationMs = durationMs;
            this.explicit = explicit;
        }
    }

    private TrackLookup() {}

    /** The track's metadata, or null when it cannot be read. */
    public static Track find(String trackId) {
        try {
            JSONObject track = PlaybackGql.track(trackId);
            String name = track.optString("name", "");
            if (name.isEmpty()) { return null; }
            List<String> names = new ArrayList<>();
            addArtists(track.optJSONObject("artists"), names);
            addArtists(track.optJSONObject("firstArtist"), names);
            addArtists(track.optJSONObject("otherArtists"), names);
            JSONObject album = track.optJSONObject("albumOfTrack");
            JSONObject duration = track.optJSONObject("duration");
            JSONObject rating = track.optJSONObject("contentRating");
            return new Track(
                    name,
                    String.join(", ", names),
                    album == null ? "" : album.optString("name", ""),
                    PlaybackGql.image(album == null ? null : album.optJSONObject("coverArt"), 640),
                    duration == null ? 0 : (int) duration.optLong("totalMilliseconds", 0L),
                    rating != null && "EXPLICIT".equalsIgnoreCase(rating.optString("label", "")));
        } catch (Exception error) {
            return null;
        }
    }

    private static void addArtists(JSONObject holder, List<String> names) {
        JSONArray items = holder == null ? null : holder.optJSONArray("items");
        if (items == null) { return; }
        for (int i = 0; i < items.length(); i++) {
            JSONObject artist = items.optJSONObject(i);
            JSONObject profile = artist == null ? null : artist.optJSONObject("profile");
            String name = profile == null ? "" : profile.optString("name", "");
            if (!name.isEmpty() && !names.contains(name)) { names.add(name); }
        }
    }
}
