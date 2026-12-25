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

/** What shuffle, smart picks and the play history read of a queue song. */
final class Song {
    final SongsModel model;
    final int id;
    final String sid;
    final String title;
    final String artist;
    final String album;
    final long durMs;

    private Song(SongsModel model) {
        this.model = model;
        this.id = model.getId();
        this.sid = model.getSpotifyTrackId();
        this.title = model.getTitle();
        this.artist = model.getSinger();
        this.album = model.getAlbum();
        this.durMs = model.getDurationMs();
    }

    static Song of(SongsModel model) {
        return model == null ? null : new Song(model);
    }

    String lead() {
        int comma = artist.indexOf(',');
        return (comma < 0 ? artist : artist.substring(0, comma)).trim().toLowerCase();
    }

    boolean spotify() {
        return sid.length() == 22;
    }
}
