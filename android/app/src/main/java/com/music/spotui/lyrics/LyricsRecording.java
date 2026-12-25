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

package com.music.spotui.lyrics;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.stream.LyricsProviders;
import com.music.spotui.threads.Workers;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.json.JSONObject;

/**
 * Checks that the lyrics fit the recording that is actually playing.
 *
 * Lyrics are timed against the catalog version of a track. A source found by search (a video
 * upload, for example) can be a different recording with a longer intro or an extra ending, and
 * is accepted for playback when its length is within a margin of the catalog's. When the playing
 * length differs from the catalog length by more than a second or two, this looks for line-timed
 * lyrics made for a recording of the playing length and measures how far the lyrics must move
 * to follow it. When none exist, the result says the timing may differ so the lyrics view can
 * offer the per-song timing controls.
 */
public final class LyricsRecording {
    private LyricsRecording() { }

    /** How the lyrics relate to the playing recording. */
    public static final class Fit {
        /** "match", "aligned" (moved by [slope] and [interceptMs]) or "differs". */
        public final String state;
        public final double slope, interceptMs;
        public final long deltaMs;

        Fit(String state, double slope, double interceptMs, long deltaMs) {
            this.state = state;
            this.slope = slope;
            this.interceptMs = interceptMs;
            this.deltaMs = deltaMs;
        }
    }

    /** Receives a result on the main thread. */
    public interface Done { void done(Fit fit); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Workers.single("SpotishitLyricsRecording");
    private static final Map<String, Fit> CACHE = java.util.Collections.synchronizedMap(new LinkedHashMap<String, Fit>(16, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Fit> eldest) { return size() > 64; }
    });

    /** Length difference below which two recordings are taken to be the same. */
    static long allowance(long catalogMs) {
        return Math.max(1800, Math.round(catalogMs * 0.012));
    }

    /** The decision that needs no lookup, or null when a lookup is needed. */
    static Fit quick(JSONObject data, long catalogMs, long playingMs) {
        if (data == null || playingMs <= 0) return new Fit("", 1, 0, 0);
        long reference = data.optLong("refDurationMs", 0);
        if (reference > 0 && Math.abs(reference - playingMs) <= 2000) return new Fit("match", 1, 0, playingMs - reference);
        if (catalogMs <= 0) return new Fit("", 1, 0, 0);
        long delta = playingMs - catalogMs;
        if (Math.abs(delta) <= allowance(catalogMs)) return new Fit("match", 1, 0, delta);
        return null;
    }

    /**
     * Checks [data] against a playing length of [playingMs] for a catalog length of [catalogMs]
     * and calls [done] on the main thread. Results are kept for the session.
     */
    public static void check(String track, String title, String artist, String album, long catalogMs, long playingMs, JSONObject data, Done done) {
        Fit immediate = quick(data, catalogMs, playingMs);
        if (immediate != null) {
            done.done(immediate);
            return;
        }
        String key = track + "|" + playingMs / 1000 + "|" + data.optString("source") + "|" + data.optLong("savedAt");
        Fit known = CACHE.get(key);
        if (known != null) {
            done.done(known);
            return;
        }
        final long delta = playingMs - catalogMs;
        WORK.execute(() -> {
            Fit fit = new Fit("differs", 1, 0, delta);
            try {
                JSONObject recording = LyricsProviders.lrclibRecording(title, artist, album, playingMs);
                LyricsTiming.Fit measured = recording == null ? null : LyricsTiming.align(data, recording);
                if (measured != null && measured.matched >= 4 && measured.matched >= Math.ceil(measured.lines * 0.2) && measured.spreadMs <= 450) {
                    fit = new Fit("aligned", measured.slope, measured.interceptMs, delta);
                }
                Log.i("SpicyLyrics", "Recording check " + track + " catalog=" + catalogMs + " playing=" + playingMs + " state=" + fit.state
                        + (measured == null ? "" : " " + measured));
            } catch (Throwable error) {
                Log.w("SpicyLyrics", "Recording check failed: " + error.getClass().getSimpleName());
            }
            CACHE.put(key, fit);
            Fit result = fit;
            MAIN.post(() -> done.done(result));
        });
    }
}
