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

import com.music.spotui.di.SongPlayer;
import com.music.spotui.AppContext;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the local listening history that smart shuffle reads: which Spotify tracks were played,
 * and for how long.
 */
public final class PlayHistory {
    static final class Entry {
        long ts;
        String sid;
        int id;
        long durMs;
        long playedMs;
        String title;
        String artist;
        String album;
    }

    private static final int KEEP = 3000;
    private static final long HALF_LIFE_MS = 30L * 24 * 3600 * 1000;
    private static final Object LOCK = new Object();
    private static File file;
    /** Lines in the history file, or -1 until they are counted. Guarded by LOCK. */
    private static int fileLines = -1;
    /**
     * The entries read for the last smart-shuffle query. Held weakly, so the history is not
     * resident between queries; a query that follows soon after reuses it. Guarded by LOCK.
     */
    private static WeakReference<List<Entry>> readCache = new WeakReference<List<Entry>>(null);
    private static Entry current;
    private static long currentStartedAt;
    /** Whether [current] played or was asked to play since it became the current song. Guarded by LOCK. */
    private static boolean currentPlayed;
    private static boolean sampler;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /**
     * Whether audio plays or the player is asked to play (a start that is still buffering).
     * Replaced in tests.
     */
    static java.util.function.BooleanSupplier active = PlayHistory::playingOrAsked;

    private static final Runnable SAMPLE = new Runnable() {
        public void run() {
            synchronized (LOCK) {
                if (current == null) {
                    sampler = false;
                    return;
                }
            }
            sample();
            // While nothing plays and nothing is asked to play the position cannot move, so no
            // sample is planned; playbackChanged plans one again.
            if (!active.getAsBoolean()) {
                synchronized (LOCK) {
                    sampler = false;
                }
                return;
            }
            synchronized (LOCK) {
                currentPlayed = true;
            }
            MAIN.postDelayed(this, 3000);
        }
    };

    /**
     * Called when the shared playing state changes. Plans a sample again for the current entry
     * when sampling had stopped while playback was paused. Safe to call from any thread.
     */
    public static void playbackChanged() {
        MAIN.post(new Runnable() {
            public void run() {
                synchronized (LOCK) {
                    if (current == null || sampler) {
                        return;
                    }
                    sampler = true;
                }
                MAIN.post(SAMPLE);
            }
        });
    }

    /**
     * Drops planned samples and the current entry. For tests, whose shared main looper is emptied
     * between tests while this class keeps its state.
     */
    static void resetForTest() {
        MAIN.removeCallbacks(SAMPLE);
        synchronized (LOCK) {
            sampler = false;
            current = null;
            file = null;
            fileLines = -1;
            readCache = new WeakReference<List<Entry>>(null);
        }
    }

    /** True while samples are planned. For tests. */
    static boolean sampling() {
        synchronized (LOCK) {
            return sampler;
        }
    }

    private static boolean playingOrAsked() {
        try {
            com.music.spotui.di.SongPlayer player = com.music.spotui.di.SongPlayer.INSTANCE;
            if (player.isPlaying()) {
                return true;
            }
            com.music.spotui.di.CurrentSongState state = player.currentState();
            return state != null && Boolean.TRUE.equals(state.getPlayingState().getValue());
        } catch (Throwable error) {
            return false;
        }
    }

    private PlayHistory() {
    }

    /** The history file, or null when no application context exists yet. Holds LOCK. */
    private static File file() {
        if (file != null) {
            return file;
        }
        Context context = AppContext.get();
        if (context == null) {
            return null;
        }
        File dir = new File(context.getFilesDir(), "nbplay");
        dir.mkdirs();
        file = new File(dir, "history.tsv");
        return file;
    }

    /** Parses one history line, or returns null for a line that is incomplete or damaged. */
    private static Entry parse(String line) {
        String[] p = line.split("\t", -1);
        if (p.length < 8) {
            return null;
        }
        try {
            Entry e = new Entry();
            e.ts = Long.parseLong(p[0]);
            e.sid = p[1];
            e.id = Integer.parseInt(p[2]);
            e.durMs = Long.parseLong(p[3]);
            e.playedMs = Long.parseLong(p[4]);
            e.title = p[5];
            e.artist = p[6];
            e.album = p[7];
            return e;
        } catch (NumberFormatException damaged) {
            return null;
        }
    }

    /**
     * Reads the newest [KEEP] entries of the history file and records its line count. A damaged
     * line is skipped, so the entries after it are still read. Holds LOCK.
     */
    private static List<Entry> read() {
        List<Entry> out = new ArrayList<Entry>();
        File f = file();
        if (f == null || !f.isFile()) {
            fileLines = 0;
            return out;
        }
        int lines = 0;
        try {
            BufferedReader reader = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines++;
                    Entry e = parse(line);
                    if (e != null) {
                        out.add(e);
                    }
                }
            } finally {
                reader.close();
            }
            fileLines = lines;
        } catch (Throwable error) {
            fileLines = -1;
        }
        if (out.size() > KEEP) {
            out.subList(0, out.size() - KEEP).clear();
        }
        return out;
    }

    /** The entries for a smart-shuffle query, read from the file unless a recent read is held. */
    private static List<Entry> entries() {
        List<Entry> list = readCache.get();
        if (list == null) {
            list = read();
            readCache = new WeakReference<List<Entry>>(list);
        }
        return list;
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static String line(Entry e) {
        return e.ts + "\t" + e.sid + "\t" + e.id + "\t" + e.durMs + "\t" + e.playedMs + "\t" + clean(e.title) + "\t" + clean(e.artist) + "\t" + clean(e.album) + "\n";
    }

    /**
     * Adds a finished play to the end of the history file without reading the file. Once the file
     * holds more than [KEEP] + 500 lines it is rewritten with the newest [KEEP] entries.
     */
    static void record(Entry e) {
        synchronized (LOCK) {
            File f = file();
            if (f == null) {
                return;
            }
            List<Entry> held = readCache.get();
            if (held != null) {
                held.add(e);
            }
            if (fileLines < 0) {
                fileLines = countLines(f);
            }
            try {
                FileWriter writer = new FileWriter(f, true);
                try {
                    writer.write(line(e));
                } finally {
                    writer.close();
                }
                if (fileLines >= 0) {
                    fileLines++;
                }
            } catch (Throwable error) {
                fileLines = -1;
            }
            if (fileLines > KEEP + 500) {
                rewrite(read());
            }
        }
    }

    /** Counts the lines of [f], or returns -1 when it cannot be read. */
    private static int countLines(File f) {
        if (!f.isFile()) {
            return 0;
        }
        try {
            BufferedReader reader = new BufferedReader(new FileReader(f));
            try {
                int lines = 0;
                while (reader.readLine() != null) {
                    lines++;
                }
                return lines;
            } finally {
                reader.close();
            }
        } catch (Throwable error) {
            return -1;
        }
    }

    /**
     * Replaces the history file with [entries] and keeps them as the held read. The new file is
     * written aside and renamed, so a write that is cut off leaves the earlier history. Holds LOCK.
     */
    private static void rewrite(List<Entry> entries) {
        File f = file();
        if (f == null) {
            return;
        }
        try {
            File temporary = new File(f.getPath() + ".tmp");
            FileWriter writer = new FileWriter(temporary, false);
            try {
                for (Entry e : entries) {
                    writer.write(line(e));
                }
            } finally {
                writer.close();
            }
            if (!temporary.renameTo(f)) {
                f.delete();
                temporary.renameTo(f);
            }
            fileLines = entries.size();
        } catch (Throwable error) {
            fileLines = -1;
        }
        readCache = new WeakReference<List<Entry>>(entries);
    }

    private static void finish() {
        Entry e = current;
        current = null;
        if (e == null) {
            return;
        }
        long wall = SystemClock.elapsedRealtime() - currentStartedAt;
        if (e.playedMs <= 0) {
            if (!currentPlayed) {
                // Only selected, such as the first song after the end of a list: not a play.
                return;
            }
            e.playedMs = Math.min(wall, e.durMs > 0 ? e.durMs : wall);
        }
        if (e.playedMs < 3000) {
            return;
        }
        record(e);
    }

    static void started(Song song) {
        synchronized (LOCK) {
            finish();
            if (song == null || !song.spotify()) {
                return;
            }
            Entry e = new Entry();
            e.ts = System.currentTimeMillis();
            e.sid = song.sid;
            e.id = song.id;
            e.durMs = song.durMs;
            e.title = song.title;
            e.artist = song.artist;
            e.album = song.album;
            current = e;
            currentPlayed = false;
            currentStartedAt = SystemClock.elapsedRealtime();
            startSampler();
        }
    }

    private static void startSampler() {
        if (sampler) {
            return;
        }
        sampler = true;
        MAIN.postDelayed(SAMPLE, 3000);
    }

    private static void sample() {
        try {
            long pos = SongPlayer.INSTANCE.getCurrentPosition();
            long dur = SongPlayer.INSTANCE.getDuration();
            synchronized (LOCK) {
                Entry e = current;
                if (e == null) {
                    return;
                }
                if (dur > 0 && e.durMs <= 0) {
                    e.durMs = dur;
                }
                long cap = e.durMs > 0 ? e.durMs + 2000 : Long.MAX_VALUE;
                boolean fresh = SystemClock.elapsedRealtime() - currentStartedAt < 2500;
                if (pos > e.playedMs && pos <= cap && (!fresh || pos < 2500)) {
                    e.playedMs = pos;
                }
            }
        } catch (Throwable error) {
        }
    }

    static double weight(Entry e) {
        double fraction = e.durMs > 0 ? (double) e.playedMs / (double) e.durMs : (e.playedMs > 90000 ? 1.0 : 0.3);
        if (fraction >= 0.85 || (e.durMs > 0 && e.durMs - e.playedMs < 8000)) {
            return 1.0;
        }
        if (e.playedMs < 10000) {
            return -1.0;
        }
        if (e.playedMs < 30000 && fraction < 0.5) {
            return -0.6;
        }
        return 0.3 + 0.4 * Math.min(1.0, fraction);
    }

    static String lead(String artist) {
        int comma = artist.indexOf(',');
        return (comma < 0 ? artist : artist.substring(0, comma)).trim().toLowerCase();
    }

    static Map<String, Double> artistAffinity(Set<Integer> likedIds) {
        Map<String, Double> map = new HashMap<String, Double>();
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            for (Entry e : entries()) {
                // Plays of a time when the clock was ahead count as new ones.
                double decay = Math.pow(0.5, (double) Math.max(0L, now - e.ts) / HALF_LIFE_MS);
                double w = weight(e) * decay;
                if (likedIds.contains(e.id)) {
                    w += 1.5 * decay;
                }
                String lead = lead(e.artist);
                Double prev = map.get(lead);
                map.put(lead, (prev == null ? 0.0 : prev) + w);
            }
        }
        return map;
    }

    static List<Entry> recent(int max) {
        synchronized (LOCK) {
            List<Entry> list = entries();
            int from = Math.max(0, list.size() - max);
            return new ArrayList<Entry>(list.subList(from, list.size()));
        }
    }

    /**
     * The catalog ids of the songs played most recently, newest first and each once, starting
     * with the song playing now. At most {@code max} ids are returned. Used by the Recently played
     * list of the Add to this playlist page.
     */
    public static List<String> recentTrackIds(int max) {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        Entry now = current;
        if (now != null && now.sid != null && now.sid.length() == 22 && seen.add(now.sid)) {
            out.add(now.sid);
        }
        List<Entry> list = recent(Math.max(max * 4, 200));
        for (int i = list.size() - 1; i >= 0 && out.size() < max; i--) {
            String sid = list.get(i).sid;
            if (sid != null && sid.length() == 22 && seen.add(sid)) {
                out.add(sid);
            }
        }
        return out;
    }

    static Set<String> recentSids(int max) {
        Set<String> out = new HashSet<String>();
        for (Entry e : recent(max)) {
            out.add(e.sid);
        }
        Entry now = current;
        if (now != null) {
            out.add(now.sid);
        }
        return out;
    }
}
