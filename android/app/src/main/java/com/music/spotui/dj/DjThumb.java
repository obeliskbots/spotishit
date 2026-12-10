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

final class DjThumb {
    final long ts;
    final String sid;
    final String artist;
    final boolean up;

    DjThumb(long ts, String sid, String artist, boolean up) {
        this.ts = ts;
        this.sid = sid == null ? "" : sid;
        this.artist = DjTrack.clean(artist);
        this.up = up;
    }

    String line() {
        return ts + "\t" + sid + "\t" + artist + "\t" + (up ? "1" : "-1");
    }

    static DjThumb parse(String line) {
        String[] p = line.split("\t", -1);
        if (p.length < 4 || !DjTrack.valid(p[1])) {
            return null;
        }
        try {
            return new DjThumb(Long.parseLong(p[0]), p[1], p[2], "1".equals(p[3]));
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
