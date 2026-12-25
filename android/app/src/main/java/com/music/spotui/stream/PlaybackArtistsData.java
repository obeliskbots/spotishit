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

import android.util.Log;
import com.metrolist.spotify.models.SpotifyArtist;
import com.metrolist.spotify.models.SpotifyImage;
import com.metrolist.spotify.models.SpotifySimpleAlbum;
import com.metrolist.spotify.models.SpotifySimpleArtist;
import com.metrolist.spotify.models.SpotifyTrack;
import com.music.spotui.cache.RecentMap;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.play.SearchApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Looks up the artists and the album of a track in the catalog, and keeps the latest answers. */
final class PlaybackArtistsData {
    private static final String TRACK_URI = "spotify:track:";
    private static final int MAX_ARTISTS = 24;

    /** The answers by track. Guarded by itself. */
    private static final Map<String, List<Entry>> CACHE = new RecentMap<>(64);

    /** The addresses of pictures by artist. Guarded by itself. */
    private static final Map<String, String> PORTRAITS = new RecentMap<>(128);

    private PlaybackArtistsData() {}

    /** An artist or the album of a track, as the sheet "Artists &amp; release" lists it. */
    static final class Entry {
        static final String ARTIST = "Artist";

        final String id;
        final String name;
        /** What it is, as the sheet shows it: {@link #ARTIST}, "Album", "Single" or "EP". */
        final String kind;
        /** The names of an album's artists in one line; empty for an artist. */
        final String artists;
        /** The first of an album's artists, or null for an artist. */
        final Entry firstArtist;
        /** The address of the picture, or "" as long as none is known. */
        String image;

        Entry(String id, String name, String kind, String image, String artists) {
            this(id, name, kind, image, artists, null);
        }

        Entry(
                String id, String name, String kind, String image, String artists,
                Entry firstArtist) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.image = image;
            this.artists = artists;
            this.firstArtist = firstArtist;
        }

        boolean artist() {
            return ARTIST.equals(kind);
        }

        /** The row of this album in Your Library. */
        LibraryEntry libraryEntry() {
            return new LibraryEntry(
                    id, name, "Album • " + artists, image, false, artists,
                    firstArtist == null ? "" : firstArtist.name,
                    firstArtist == null ? "" : firstArtist.id);
        }
    }

    /** Whether [id] has the form of a catalog id. */
    static boolean isId(String id) {
        return id != null && id.matches("[A-Za-z0-9]{22}");
    }

    /** The id of [item], from its field "id" or else from its address; "" without either. */
    static String idOf(JSONObject item, String kind) {
        String id = item.optString("id", "");
        return isId(id) ? id : PlaybackGql.id(item.optString("uri", ""), kind);
    }

    /**
     * The catalog id of a song: [spotifyTrackId] when it is one, or else the id in [url], which may
     * go on with "|" and search words or with "?" and parameters. Returns "" when there is none.
     */
    static String extractTrackId(String spotifyTrackId, String url) {
        if (isId(spotifyTrackId)) {
            return spotifyTrackId;
        }
        if (url == null || !url.startsWith(TRACK_URI)) {
            return "";
        }
        String id = before('?', before('|', url.substring(TRACK_URI.length())));
        return isId(id) ? id : "";
    }

    private static String before(char end, String text) {
        int cut = text.indexOf(end);
        return cut < 0 ? text : text.substring(0, cut);
    }

    /** The token for requests to the catalog. Throws when there is none. */
    static String token() {
        String token = SearchApi.token();
        if (token == null || token.isEmpty()) {
            throw new IllegalStateException("Catalog token unavailable");
        }
        return token;
    }

    /** The artists' names in one line, without empty ones. */
    static String names(List<SpotifySimpleArtist> artists) {
        List<String> names = new ArrayList<>();
        for (SpotifySimpleArtist artist : artists) {
            if (!artist.getName().isEmpty()) {
                names.add(artist.getName());
            }
        }
        return String.join(", ", names);
    }

    /**
     * The artists of a track and then its album. The list belongs to the caller, who may set the
     * pictures in it.
     */
    static List<Entry> load(String trackId) throws Exception {
        if (!isId(trackId)) {
            throw new IllegalArgumentException("Track identity unavailable");
        }
        // Without a token there is no answer, not even a kept one.
        token();
        List<Entry> cached;
        synchronized (CACHE) {
            cached = CACHE.get(trackId);
        }
        if (cached != null) {
            return copy(cached);
        }
        List<Entry> entries = request(trackId);
        synchronized (CACHE) {
            CACHE.put(trackId, copy(entries));
        }
        return entries;
    }

    private static List<Entry> copy(List<Entry> entries) {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries) {
            result.add(new Entry(entry.id, entry.name, entry.kind, entry.image, entry.artists,
                    entry.firstArtist));
        }
        return result;
    }

    /** Asks for the track's page, and for its plain metadata when that gives no answer. */
    private static List<Entry> request(String trackId) throws Exception {
        Throwable first;
        try {
            List<Entry> entries = parsePage(PlaybackGql.track(trackId));
            if (!entries.isEmpty()) {
                return entries;
            }
            first = new IllegalStateException("No artist metadata");
        } catch (Throwable error) {
            first = error;
        }
        try {
            SpotifyTrack track = CatalogReads.track(trackId);
            if (track == null) {
                throw new IllegalStateException("Track metadata unavailable");
            }
            return parseMetadata(track);
        } catch (Throwable error) {
            Log.w(
                    "SpotishitArtists",
                    "artist lookup failed track="
                            + trackId
                            + " gql="
                            + describe(first)
                            + " rest="
                            + describe(error));
            throw error instanceof Exception known ? known : new IllegalStateException(error);
        }
    }

    /** Reads the answer of {@link PlaybackGql#track}. Empty when it names no artist or album. */
    static List<Entry> parsePage(JSONObject track) {
        ArtistList artists = new ArtistList();
        for (String group : new String[] {"firstArtist", "otherArtists"}) {
            JSONArray items = PlaybackGql.items(track, group);
            for (int i = 0; i < items.length(); i++) {
                JSONObject artist = items.optJSONObject(i);
                if (artist == null) {
                    continue;
                }
                JSONObject visuals = artist.optJSONObject("visuals");
                JSONObject avatar = visuals == null ? null : visuals.optJSONObject("avatarImage");
                artists.add(
                        idOf(artist, "artist"),
                        PlaybackGql.text(artist.optJSONObject("profile"), "name"),
                        PlaybackGql.image(avatar, 300));
            }
        }
        JSONObject album = track.optJSONObject("albumOfTrack");
        String albumId = album == null ? "" : idOf(album, "album");
        if (albumId.isEmpty()) {
            return artists.entries();
        }
        String kind = albumKind(album.optString("type", ""));
        String cover = PlaybackGql.image(album.optJSONObject("coverArt"), 300);
        return artists.withAlbum(albumId, PlaybackGql.text(album, "name"), kind, cover);
    }

    /** What the sheet calls an album of [type]. */
    private static String albumKind(String type) {
        if ("single".equalsIgnoreCase(type)) {
            return "Single";
        }
        return "ep".equalsIgnoreCase(type) ? "EP" : "Album";
    }

    private static List<Entry> parseMetadata(SpotifyTrack track) {
        ArtistList artists = new ArtistList();
        for (SpotifySimpleArtist artist : track.getArtists()) {
            artists.add(artist.getId(), artist.getName(), "");
        }
        SpotifySimpleAlbum album = track.getAlbum();
        List<Entry> result;
        if (album != null && isId(album.getId())) {
            String kind = albumKind(album.getAlbumType());
            String cover = firstImage(album.getImages());
            result = artists.withAlbum(album.getId(), album.getName(), kind, cover);
        } else {
            result = artists.entries();
        }
        if (result.isEmpty()) {
            throw new IllegalStateException("No artist metadata");
        }
        return result;
    }

    /** The artists of one track: each once, in their order. */
    private static final class ArtistList {
        private final Map<String, Entry> artists = new LinkedHashMap<>();

        void add(String id, String name, String image) {
            if (isId(id) && !name.isEmpty() && artists.size() < MAX_ARTISTS) {
                artists.putIfAbsent(id, new Entry(id, name, Entry.ARTIST, image, ""));
            }
        }

        List<Entry> entries() {
            return new ArrayList<>(artists.values());
        }

        /** The artists and, as the last entry, their album. */
        List<Entry> withAlbum(String id, String name, String kind, String cover) {
            List<String> names = new ArrayList<>();
            for (Entry artist : artists.values()) {
                names.add(artist.name);
            }
            List<Entry> result = entries();
            Entry first = result.isEmpty() ? null : result.get(0);
            result.add(new Entry(id, name, kind, cover, String.join(", ", names), first));
            return result;
        }
    }

    private static String firstImage(List<SpotifyImage> images) {
        return images.isEmpty() ? "" : images.get(0).getUrl();
    }

    /** Asks for the picture of an artist whose entry came without one, and sets it there. */
    static void portrait(Entry entry) {
        if (!entry.artist() || !entry.image.isEmpty()) {
            return;
        }
        synchronized (PORTRAITS) {
            String known = PORTRAITS.get(entry.id);
            if (known != null) {
                entry.image = known;
                return;
            }
        }
        SpotifyArtist artist = CatalogReads.artist(entry.id);
        entry.image = artist == null ? "" : firstImage(artist.getImages());
        if (!entry.image.isEmpty()) {
            synchronized (PORTRAITS) {
                PORTRAITS.put(entry.id, entry.image);
            }
        }
    }

    /** An error for the log: its class and the start of its message, without long tokens. */
    static String describe(Throwable error) {
        if (error == null) {
            return "none";
        }
        String kind = error.getClass().getSimpleName();
        if (error.getMessage() == null || error.getMessage().isEmpty()) {
            return kind;
        }
        String message = error.getMessage().replaceAll("[A-Za-z0-9_-]{40,}", "…");
        return kind + ":" + (message.length() > 80 ? message.substring(0, 80) : message);
    }
}
