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

import com.music.spotui.audiobook.FreeAudiobooks;
import com.music.spotui.data.entity.SongsModel;
import java.util.Locale;
import java.util.Objects;

/** The keys under which settings of a song and of its album are saved. */
final class SongTag {
    /** The track key prefix of podcast episodes. */
    static final String EPISODE = "episode:";

    /** The track key prefix of free audiobooks, which follow the podcast speed rules. */
    static final String AUDIOBOOK = "audiobook:";

    final String track;
    final String album;

    SongTag(String track, String album) {
        this.track = track;
        this.album = album;
    }

    boolean same(SongTag other) {
        return other != null
                && Objects.equals(track, other.track)
                && Objects.equals(album, other.album);
    }

    /**
     * The keys under which settings of [song] are stored, or null when it is not a song with a key.
     */
    static SongTag of(Object song) {
        if (!(song instanceof SongsModel model)) return null;
        // Podcast episodes are keyed by their episode id, which keeps their speed apart from music.
        // A free audiobook is keyed by its recording, so one speed holds for the whole book.
        String url = model.getUrl();
        String track = FreeAudiobooks.bookKey(url);
        if (track == null && url.startsWith(EPISODE)) track = url;
        if (track == null) {
            track = trackKey(model.getSpotifyTrackId(), model.getTitle(), model.getSinger());
        }
        if (track == null) return null;
        return new SongTag(track, albumKey(model.getAlbum(), model.getSinger()));
    }

    /** The key of the song that [tag] names, or null. */
    static String trackOf(SongTag tag) {
        return tag == null ? null : tag.track;
    }

    /** The key of a song: its [id], or its title and artist when it has none. */
    static String trackKey(String id, String title, String singer) {
        if (id != null && !id.trim().isEmpty() && !"null".equals(id)) return id.trim();
        if (title == null || title.trim().isEmpty()) return null;
        return "x:"
                + title.trim().toLowerCase(Locale.ROOT)
                + "|"
                + lead(singer).toLowerCase(Locale.ROOT);
    }

    static String albumKey(String album, String singer) {
        if (album == null || album.trim().isEmpty() || "null".equals(album)) return null;
        return album.trim().toLowerCase(Locale.ROOT) + "|" + lead(singer).toLowerCase(Locale.ROOT);
    }

    /** The first artist of [singer], which may name several. */
    static String lead(String singer) {
        if (singer == null) return "";
        String first = singer.trim();
        for (String separator : new String[] {",", " & ", " feat", " ft.", " x ", ";"}) {
            int at = first.toLowerCase(Locale.ROOT).indexOf(separator);
            if (at > 0) first = first.substring(0, at);
        }
        return first.trim();
    }

    /** Whether [track] is spoken word: a podcast episode or an audiobook. */
    static boolean isSpoken(String track) {
        return track != null && (track.startsWith(EPISODE) || track.startsWith(AUDIOBOOK));
    }
}
