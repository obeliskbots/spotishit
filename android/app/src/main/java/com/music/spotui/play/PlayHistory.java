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

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PlayHistory {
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
    private static final List<Entry> ENTRIES = new ArrayList<Entry>();
    private static boolean loaded;
    private static File file;
    private static Entry current;
    private static long currentStartedAt;
    private static boolean sampler;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable SAMPLE = new Runnable() {
        public void run() {
            synchronized (LOCK) {
                if (current == null) {
                    sampler = false;
                    return;
                }
            }
            sample();
            MAIN.postDelayed(this, 3000);
        }
    };

    private PlayHistory() {
    }

    private static void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        Context context = Refl.app();
        if (context == null) {
            return;
        }
        File dir = new File(context.getFilesDir(), "nbplay");
        dir.mkdirs();
        file = new File(dir, "history.tsv");
        if (!file.isFile()) {
            return;
        }
        try {
            BufferedReader reader = new BufferedReader(new FileReader(file));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] p = line.split("\t", -1);
                    if (p.length < 8) {
                        continue;
                    }
                    Entry e = new Entry();
                    e.ts = Long.parseLong(p[0]);
                    e.sid = p[1];
                    e.id = Integer.parseInt(p[2]);
                    e.durMs = Long.parseLong(p[3]);
                    e.playedMs = Long.parseLong(p[4]);
                    e.title = p[5];
                    e.artist = p[6];
                    e.album = p[7];
                    ENTRIES.add(e);
                }
            } finally {
                reader.close();
            }
        } catch (Throwable error) {
        }
        while (ENTRIES.size() > KEEP) {
            ENTRIES.remove(0);
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static String line(Entry e) {
        return e.ts + "\t" + e.sid + "\t" + e.id + "\t" + e.durMs + "\t" + e.playedMs + "\t" + clean(e.title) + "\t" + clean(e.artist) + "\t" + clean(e.album) + "\n";
    }

    private static void append(Entry e) {
        if (file == null) {
            return;
        }
        try {
            FileWriter writer = new FileWriter(file, true);
            try {
                writer.write(line(e));
            } finally {
                writer.close();
            }
        } catch (Throwable error) {
        }
        if (ENTRIES.size() > KEEP + 500) {
            while (ENTRIES.size() > KEEP) {
                ENTRIES.remove(0);
            }
            rewrite();
        }
    }

    private static void rewrite() {
        if (file == null) {
            return;
        }
        try {
            FileWriter writer = new FileWriter(file, false);
            try {
                for (Entry e : ENTRIES) {
                    writer.write(line(e));
                }
            } finally {
                writer.close();
            }
        } catch (Throwable error) {
        }
    }

    private static void finish() {
        Entry e = current;
        current = null;
        if (e == null) {
            return;
        }
        long wall = SystemClock.elapsedRealtime() - currentStartedAt;
        if (e.playedMs <= 0) {
            e.playedMs = Math.min(wall, e.durMs > 0 ? e.durMs : wall);
        }
        if (e.playedMs < 3000) {
            return;
        }
        ENTRIES.add(e);
        append(e);
    }

    static void started(Song song) {
        synchronized (LOCK) {
            load();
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
            Object player = Refl.staticField("com.music.spotui.di.SongPlayer", "INSTANCE");
            if (player == null) {
                return;
            }
            Object position = Refl.call(player, "getCurrentPosition");
            Object duration = Refl.call(player, "getDuration");
            synchronized (LOCK) {
                Entry e = current;
                if (e == null || !(position instanceof Number)) {
                    return;
                }
                long pos = ((Number) position).longValue();
                long dur = duration instanceof Number ? ((Number) duration).longValue() : 0;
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
            load();
            for (Entry e : ENTRIES) {
                double decay = Math.pow(0.5, (double) (now - e.ts) / HALF_LIFE_MS);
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
            load();
            int from = Math.max(0, ENTRIES.size() - max);
            return new ArrayList<Entry>(ENTRIES.subList(from, ENTRIES.size()));
        }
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
