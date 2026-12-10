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

package com.music.spotui.dj;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A catalog track as the DJ and the playlist builder handle it. */
public final class DjTrack {
    final String sid;
    final String title;
    final String artist;
    final String album;
    final String cover;
    final int durMs;
    final boolean explicit;
    private String lead;

    DjTrack(String sid, String title, String artist, String album, String cover, int durMs, boolean explicit) {
        this.sid = sid == null ? "" : sid;
        this.title = clean(title);
        this.artist = clean(artist);
        this.album = clean(album);
        this.cover = clean(cover);
        this.durMs = Math.max(0, durMs);
        this.explicit = explicit;
    }

    static String clean(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }

    static boolean valid(String sid) {
        if (sid == null || sid.length() != 22) {
            return false;
        }
        for (int i = 0; i < sid.length(); i++) {
            char c = sid.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) {
                return false;
            }
        }
        return true;
    }

    boolean usable() {
        return valid(sid) && title.length() > 0;
    }

    String lead() {
        String value = lead;
        if (value == null) {
            value = leadOf(artist);
            lead = value;
        }
        return value;
    }

    static String leadOf(String artist) {
        if (artist == null) {
            return "";
        }
        int comma = artist.indexOf(',');
        String first = comma < 0 ? artist : artist.substring(0, comma);
        return first.trim().toLowerCase(Locale.ROOT);
    }

    List<String> artists() {
        List<String> out = new ArrayList<String>();
        for (String part : artist.split(",")) {
            String name = part.trim().toLowerCase(Locale.ROOT);
            if (name.length() > 0 && !out.contains(name)) {
                out.add(name);
            }
        }
        return out;
    }

    String leadDisplay() {
        int comma = artist.indexOf(',');
        return (comma < 0 ? artist : artist.substring(0, comma)).trim();
    }

    String line() {
        return sid + "\t" + title + "\t" + artist + "\t" + album + "\t" + cover + "\t" + durMs + "\t" + (explicit ? 1 : 0);
    }

    static DjTrack parse(String line) {
        String[] p = line.split("\t", -1);
        if (p.length < 7 || !valid(p[0])) {
            return null;
        }
        try {
            return new DjTrack(p[0], p[1], p[2], p[3], p[4], Integer.parseInt(p[5]), "1".equals(p[6]));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    DjTrack merge(DjTrack other) {
        if (other == null) {
            return this;
        }
        return new DjTrack(sid, title.length() > 0 ? title : other.title, artist.length() > 0 ? artist : other.artist,
                album.length() > 0 ? album : other.album, cover.length() > 0 ? cover : other.cover,
                durMs > 0 ? durMs : other.durMs, explicit || other.explicit);
    }

    String label() {
        return title + " by " + leadDisplay();
    }
}
