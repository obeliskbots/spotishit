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

final class DjPlay {
    static final int SOURCE_HISTORY = 0;
    static final int SOURCE_DJ = 1;

    final long ts;
    final String sid;
    final long durMs;
    final long playedMs;
    final String title;
    final String artist;
    final String album;
    final int source;
    final String lane;

    DjPlay(long ts, String sid, long durMs, long playedMs, String title, String artist, String album, int source, String lane) {
        this.ts = ts;
        this.sid = sid == null ? "" : sid;
        this.durMs = Math.max(0, durMs);
        this.playedMs = Math.max(0, playedMs);
        this.title = DjTrack.clean(title);
        this.artist = DjTrack.clean(artist);
        this.album = DjTrack.clean(album);
        this.source = source;
        this.lane = lane == null ? "" : lane;
    }

    double fraction() {
        if (durMs > 0) {
            return Math.min(1.0, (double) playedMs / (double) durMs);
        }
        return playedMs >= 150000 ? 1.0 : (double) playedMs / 200000.0;
    }

    boolean completed() {
        return fraction() >= 0.85 || (durMs > 0 && durMs - playedMs < 10000 && playedMs > 30000);
    }

    boolean quickSkip() {
        return playedMs < 12000 || (fraction() < 0.08 && playedMs < 25000);
    }

    boolean skip() {
        return !completed() && (quickSkip() || (playedMs < 35000 && fraction() < 0.4));
    }

    double weight() {
        if (completed()) {
            return 1.0;
        }
        if (quickSkip()) {
            return playedMs < 4000 ? -0.6 : -1.15;
        }
        if (skip()) {
            return -0.65;
        }
        double f = fraction();
        if (f < 0.5) {
            return -0.15 + 0.6 * f;
        }
        return 0.15 + 0.75 * (f - 0.5) / 0.35;
    }

    String lead() {
        return DjTrack.leadOf(artist);
    }

    DjTrack track() {
        return new DjTrack(sid, title, artist, album, "", (int) Math.min(Integer.MAX_VALUE, durMs), false);
    }

    String line() {
        return ts + "\t" + sid + "\t" + durMs + "\t" + playedMs + "\t" + title + "\t" + artist + "\t" + album + "\t" + lane;
    }

    static DjPlay parseDj(String line) {
        String[] p = line.split("\t", -1);
        if (p.length < 8) {
            return null;
        }
        try {
            return new DjPlay(Long.parseLong(p[0]), p[1], Long.parseLong(p[2]), Long.parseLong(p[3]), p[4], p[5], p[6], SOURCE_DJ, p[7]);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    static DjPlay parseHistory(String line) {
        String[] p = line.split("\t", -1);
        if (p.length < 8) {
            return null;
        }
        try {
            return new DjPlay(Long.parseLong(p[0]), p[1], Long.parseLong(p[3]), Long.parseLong(p[4]), p[5], p[6], p[7], SOURCE_HISTORY, "");
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
