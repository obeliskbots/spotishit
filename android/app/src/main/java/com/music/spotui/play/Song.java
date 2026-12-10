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

final class Song {
    final Object model;
    final int id;
    final String sid;
    final String title;
    final String artist;
    final String album;
    final long durMs;

    private Song(Object model) {
        this.model = model;
        this.id = num(Refl.call(model, "getId"));
        this.sid = str(Refl.call(model, "getSpotifyTrackId"));
        this.title = str(Refl.call(model, "getTitle"));
        this.artist = str(Refl.call(model, "getSinger"));
        this.album = str(Refl.call(model, "getAlbum"));
        this.durMs = num(Refl.call(model, "getDurationMs"));
    }

    static Song of(Object model) {
        return model == null ? null : new Song(model);
    }

    String lead() {
        int comma = artist.indexOf(',');
        return (comma < 0 ? artist : artist.substring(0, comma)).trim().toLowerCase();
    }

    boolean spotify() {
        return sid.length() == 22;
    }

    private static int num(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
