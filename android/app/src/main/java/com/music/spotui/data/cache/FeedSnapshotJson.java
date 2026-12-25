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

import com.music.spotui.data.entity.AccountModel;
import com.music.spotui.data.entity.AlbumsModel;
import com.music.spotui.data.entity.ArtistsModel;
import com.music.spotui.data.entity.HomeFeedModel;
import com.music.spotui.data.entity.HomeItem;
import com.music.spotui.data.entity.HomeSection;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.data.entity.SongsModel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class FeedSnapshotJson {
    interface Codec<T> {
        T decode(Object value) throws JSONException;
        Object encode(T value) throws JSONException;
    }

    static <T> Codec<List<T>> list(Codec<T> entries) {
        return new Codec<>() {
            @Override public List<T> decode(Object value) throws JSONException {
                JSONArray array = (JSONArray) value;
                List<T> result = new ArrayList<>(array.length());
                for (int i = 0; i < array.length(); i++) result.add(entries.decode(array.get(i)));
                return result;
            }

            @Override public JSONArray encode(List<T> values) throws JSONException {
                JSONArray array = new JSONArray();
                for (T value : values) array.put(entries.encode(value));
                return array;
            }
        };
    }

    static final Codec<AccountModel> ACCOUNT = new Codec<>() {
        @Override public AccountModel decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            return new AccountModel(item.optString("name"), item.optString("email"), item.optString("imageUrl"),
                    item.optString("plan"));
        }

        @Override public JSONObject encode(AccountModel item) throws JSONException {
            return new JSONObject()
                    .put("name", item.getName())
                    .put("email", item.getEmail())
                    .put("imageUrl", item.getImageUrl())
                    .put("plan", item.getPlan());
        }
    };

    static final Codec<AlbumsModel> ALBUM = new Codec<>() {
        @Override public AlbumsModel decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            return new AlbumsModel(item.getInt("id"), text(item, "artists"), text(item, "coverUri"),
                    text(item, "name"), text(item, "time"), item.optString("type"), item.optString("ownerImageUri"),
                    item.optInt("trackCount"), item.optBoolean("collaborative"), item.optString("descriptionHtml"),
                    item.optString("spotifyId"), item.optString("role"));
        }

        @Override public JSONObject encode(AlbumsModel item) throws JSONException {
            JSONObject fields = new JSONObject()
                    .put("id", item.getId())
                    .put("artists", item.getArtists())
                    .put("coverUri", item.getCoverUri())
                    .put("name", item.getName())
                    .put("time", item.getTime())
                    .put("type", item.getType());
            return fields.put("descriptionHtml", item.getDescriptionHtml()).put("trackCount", item.getTrackCount())
                    .put("collaborative", item.getCollaborative()).put("ownerImageUri", item.getOwnerImageUri())
                    .put("spotifyId", item.getSpotifyId()).put("role", item.getRole());
        }
    };

    static final Codec<ArtistsModel> ARTIST = new Codec<>() {
        @Override public ArtistsModel decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            return new ArtistsModel(text(item, "name"), text(item, "coverUri"), item.optString("id"));
        }

        @Override public JSONObject encode(ArtistsModel item) throws JSONException {
            return new JSONObject()
                    .put("name", item.getName())
                    .put("coverUri", item.getCoverUri())
                    .put("id", item.getId());
        }
    };

    static final Codec<LibraryEntry> LIBRARY = new Codec<>() {
        @Override public LibraryEntry decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            return new LibraryEntry(text(item, "spotifyId"), text(item, "name"), text(item, "subtitle"),
                    text(item, "coverUri"), item.getBoolean("isPlaylist"), item.optString("artists"),
                    item.optString("firstArtist"), item.optString("firstArtistId"));
        }

        @Override public JSONObject encode(LibraryEntry item) throws JSONException {
            return new JSONObject()
                    .put("spotifyId", item.getSpotifyId())
                    .put("name", item.getName())
                    .put("subtitle", item.getSubtitle())
                    .put("coverUri", item.getCoverUri())
                    .put("isPlaylist", item.isPlaylist())
                    .put("artists", item.getArtists())
                    .put("firstArtist", item.getFirstArtist())
                    .put("firstArtistId", item.getFirstArtistId());
        }
    };

    static final Codec<SongsModel> SONG = new Codec<>() {
        @Override public SongsModel decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            Long addedAt = item.isNull("addedAt") ? null : Long.valueOf(item.getLong("addedAt"));
            Boolean playable = item.isNull("spotifyPlayable") ? null : Boolean.valueOf(item.getBoolean("spotifyPlayable"));
            return new SongsModel(item.getInt("id"), text(item, "title"), text(item, "album"),
                    text(item, "singer"), text(item, "coverUri"), text(item, "url"),
                    item.optString("spotifyTrackId"), item.optBoolean("explicit"), item.optInt("durationMs"),
                    addedAt, playable);
        }

        @Override public JSONObject encode(SongsModel item) throws JSONException {
            JSONObject json = new JSONObject()
                    .put("id", item.getId())
                    .put("title", item.getTitle())
                    .put("album", item.getAlbum())
                    .put("singer", item.getSinger())
                    .put("coverUri", item.getCoverUri())
                    .put("url", item.getUrl())
                    .put("spotifyTrackId", item.getSpotifyTrackId())
                    .put("explicit", item.getExplicit())
                    .put("durationMs", item.getDurationMs());
            // The date is written only when it is known, so older snapshots and other sources
            // keep their previous shape.
            if (item.getAddedAt() != null) {
                json.put("addedAt", item.getAddedAt().longValue());
            }
            // The playability answer is kept only when the catalog stated it.
            if (item.getSpotifyPlayable() != null) {
                json.put("spotifyPlayable", item.getSpotifyPlayable().booleanValue());
            }
            return json;
        }
    };

    static final Codec<List<SongsModel>> SONGS = list(SONG);

    private static final Codec<HomeItem> HOME_ITEM = new Codec<>() {
        @Override public HomeItem decode(Object value) throws JSONException {
            JSONObject item = (JSONObject) value;
            String name = text(item, "name");
            String image = text(item, "imageUrl");
            return switch (text(item, "kind")) {
                case "album" -> new HomeItem.Album(name, image, text(item, "subtitle"), item.optString("artists"), item.optString("id"));
                case "artist" -> new HomeItem.Artist(name, image, item.optString("id"));
                case "playlist" -> new HomeItem.Playlist(name, image, text(item, "subtitle"), item.optString("id"));
                case "liked" -> HomeItem.LikedSongs.INSTANCE;
                default -> throw new JSONException("Unrecognized home item kind");
            };
        }

        @Override public JSONObject encode(HomeItem value) throws JSONException {
            JSONObject item = new JSONObject().put("name", value.getName()).put("imageUrl", value.getImageUrl());
            if (value instanceof HomeItem.Album album) {
                return item.put("kind", "album").put("subtitle", album.getSubtitle()).put("artists", album.getArtists())
                        .put("id", album.getId());
            }
            if (value instanceof HomeItem.Artist artist) {
                return item.put("kind", "artist").put("id", artist.getId());
            }
            if (value instanceof HomeItem.Playlist playlist) {
                return item.put("kind", "playlist").put("subtitle", playlist.getSubtitle()).put("id", playlist.getId());
            }
            if (value instanceof HomeItem.LikedSongs) {
                return item.put("kind", "liked");
            }
            throw new JSONException("Unrecognized home item type");
        }
    };

    private static final Codec<List<HomeItem>> HOME_ITEMS = list(HOME_ITEM);
    private static final Codec<List<HomeSection>> SECTIONS = list(new Codec<HomeSection>() {
        @Override public HomeSection decode(Object value) throws JSONException {
            JSONObject section = (JSONObject) value;
            return new HomeSection(text(section, "title"), HOME_ITEMS.decode(section.getJSONArray("items")));
        }

        @Override public JSONObject encode(HomeSection section) throws JSONException {
            return new JSONObject().put("title", section.getTitle()).put("items", HOME_ITEMS.encode(section.getItems()));
        }
    });

    static final Codec<HomeFeedModel> HOME = new Codec<>() {
        @Override public HomeFeedModel decode(Object value) throws JSONException {
            JSONObject home = (JSONObject) value;
            return new HomeFeedModel(home.optString("greeting"),
                    home.has("sections") ? SECTIONS.decode(home.getJSONArray("sections")) : List.of());
        }

        @Override public JSONObject encode(HomeFeedModel home) throws JSONException {
            return new JSONObject().put("greeting", home.getGreeting()).put("sections", SECTIONS.encode(home.getSections()));
        }
    };

    private FeedSnapshotJson() { }

    static void validate(FeedSnapshot snapshot) throws JSONException {
        validate(snapshot.get("home"), HOME);
        validate(snapshot.get("albums"), list(ALBUM));
        validate(snapshot.get("artists"), list(ARTIST));
        validate(snapshot.get("library"), list(LIBRARY));
        validate(snapshot.get("followedArtists"), list(ARTIST));
        validate(snapshot.get("account"), ACCOUNT);
        validate(snapshot.get("likedSongs"), SONGS);
        validateEntries(snapshot.get("playlists"), ALBUM);
        validateEntries(snapshot.get("playlistSongs"), SONGS);
    }

    private static String text(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (value instanceof String text) return text;
        throw new JSONException("Expected string for " + key);
    }

    private static void validate(Object value, Codec<?> codec) throws JSONException {
        if (value != null && value != JSONObject.NULL) codec.decode(value);
    }

    private static void validateEntries(Object value, Codec<?> codec) throws JSONException {
        if (value == null) return;
        JSONObject entries = (JSONObject) value;
        Iterator<String> keys = entries.keys();
        while (keys.hasNext()) codec.decode(entries.get(keys.next()));
    }
}
