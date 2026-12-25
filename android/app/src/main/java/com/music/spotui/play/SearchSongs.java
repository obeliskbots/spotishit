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

package com.music.spotui.play;

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.RecentItem;
import com.music.spotui.di.SongPlayer;

/** Turns search results and recent searches into songs for the player, and songs into recents. */
final class SearchSongs {
    private static final String EPISODE = "episode:";
    private static final int MAX_TITLE = 128;

    private SearchSongs() {}

    static boolean isEpisode(RecentItem recent) {
        return recent.getSongUrl().startsWith(EPISODE);
    }

    /** The number by which the queue and Liked Songs know a result, or 0 for other kinds. */
    static int idOf(SearchApi.Hit hit) {
        return switch (hit.type) {
            case SearchApi.TRACK -> stableId("track:" + hit.id);
            case SearchApi.EPISODE -> stableId(EPISODE + hit.id);
            default -> 0;
        };
    }

    private static int stableId(String key) {
        return key.hashCode() & Integer.MAX_VALUE;
    }

    /** The song or episode [hit] for the player. */
    static SongsModel of(SearchApi.Hit hit) {
        if (hit.type == SearchApi.EPISODE) {
            String show = hit.album.isEmpty() ? "Podcast" : hit.album;
            return new SongsModel(
                    idOf(hit),
                    hit.title,
                    show,
                    show,
                    orEmpty(hit.image),
                    EPISODE + hit.id,
                    "",
                    false,
                    0);
        }
        String title =
                hit.title.length() > MAX_TITLE ? hit.title.substring(0, MAX_TITLE) : hit.title;
        return new SongsModel(
                stableId("track:" + hit.id),
                title,
                orEmpty(hit.album),
                orEmpty(hit.artists),
                orEmpty(hit.image),
                playQuery(hit.id, hit.title, hit.artists),
                orEmpty(hit.id),
                hit.explicit,
                hit.durationMs);
    }

    /** The song or episode of a recent search for the player. */
    static SongsModel of(RecentItem recent) {
        String url = recent.getSongUrl();
        String trackId = recent.getSpotifyTrackId();
        boolean incomplete = !isBlank(trackId) && !url.startsWith("spotify:track:");
        if (isBlank(url) || incomplete) {
            url = playQuery(trackId, recent.getName(), recent.getSinger());
        }
        return new SongsModel(
                recent.getSongId(),
                recent.getName(),
                recent.getSongAlbum(),
                recent.getSinger(),
                recent.getImage(),
                url,
                trackId,
                recent.getExplicit(),
                recent.getDurationMs());
    }

    private static String playQuery(String id, String title, String artists) {
        return SongPlayer.INSTANCE.buildSpotifyPlayQuery(
                orEmpty(id), orEmpty(title), orEmpty(artists));
    }

    /** The recent search for a song or episode that was chosen. */
    static RecentItem recent(SongsModel song) {
        String trackId = song.getSpotifyTrackId();
        return new RecentItem(
                "song",
                isBlank(trackId) ? song.getUrl() : trackId,
                song.getTitle(),
                song.getSinger(),
                song.getCoverUri(),
                song.getId(),
                song.getAlbum(),
                song.getUrl(),
                trackId,
                song.getExplicit(),
                song.getDurationMs());
    }

    /** The recent search for an artist, album, playlist or podcast, which [type] names. */
    static RecentItem recent(String type, String key, String name, String detail, String image) {
        return new RecentItem(
                type,
                orEmpty(key),
                orEmpty(name),
                orEmpty(detail),
                orEmpty(image),
                0,
                "",
                "",
                "",
                false,
                0);
    }

    static boolean isBlank(String value) {
        return value.trim().isEmpty();
    }

    static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
