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
import android.util.Log;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

final class SmartPicker {
    private static final String TAG = "SmartPicker";
    private static final int WINDOW = 3;
    private static final int SEEDS = 3;
    private static final long COOLDOWN_MS = 5000;
    private static final long POOL_TTL_MS = 10L * 60 * 1000;
    private static final double LAMBDA = 0.35;
    private static final Random RANDOM = new Random();
    private static final Set<String> PICKS = new HashSet<String>();
    private static final Map<String, Object[]> POOLS = new HashMap<String, Object[]>();
    private static volatile boolean busy;
    private static long lastRun;

    private SmartPicker() {
    }

    static void reset() {
        synchronized (PICKS) {
            PICKS.clear();
        }
    }

    static void kick(final Object state) {
        if (busy || !LocalShuffle.smart()) {
            return;
        }
        List<Object> queue = LocalShuffle.queue(state);
        if (queue == null || queue.isEmpty()) {
            return;
        }
        int at = LocalShuffle.indexOf(queue, LocalShuffle.songId(state));
        if (at < 0) {
            return;
        }
        for (int i = at + 1; i < queue.size() && i <= at + WINDOW; i++) {
            Song song = Song.of(queue.get(i));
            if (song != null && picked(song.sid)) {
                return;
            }
        }
        long now = System.currentTimeMillis();
        if (now - lastRun < COOLDOWN_MS) {
            return;
        }
        lastRun = now;
        busy = true;
        Thread thread = new Thread(new Runnable() {
            public void run() {
                try {
                    fill(state);
                } catch (Throwable error) {
                    Log.w(TAG, "fill failed: " + error);
                } finally {
                    busy = false;
                }
            }
        }, "NbPlay-smart");
        thread.setDaemon(true);
        thread.start();
    }

    private static boolean picked(String sid) {
        synchronized (PICKS) {
            return PICKS.contains(sid);
        }
    }

    private static Set<Integer> liked() {
        Set<Integer> out = new HashSet<Integer>();
        Context context = Refl.app();
        if (context == null) {
            return out;
        }
        for (String key : context.getSharedPreferences("LikedSongs", 0).getAll().keySet()) {
            try {
                out.add(Integer.valueOf(Integer.parseInt(key)));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static List<String> seeds(Song now) {
        List<String> out = new ArrayList<String>();
        Set<String> artists = new HashSet<String>();
        if (now != null && now.spotify()) {
            out.add(now.sid);
            artists.add(now.lead());
        }
        Set<Integer> likedIds = liked();
        List<PlayHistory.Entry> recent = PlayHistory.recent(60);
        List<PlayHistory.Entry> ranked = new ArrayList<PlayHistory.Entry>();
        for (int i = recent.size() - 1; i >= 0; i--) {
            PlayHistory.Entry e = recent.get(i);
            if (PlayHistory.weight(e) > 0.5 || likedIds.contains(e.id)) {
                ranked.add(e);
            }
        }
        for (PlayHistory.Entry e : ranked) {
            if (out.size() >= SEEDS) {
                break;
            }
            String lead = PlayHistory.lead(e.artist);
            if (!out.contains(e.sid) && artists.add(lead)) {
                out.add(e.sid);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> radio(String seed) {
        long now = System.currentTimeMillis();
        synchronized (POOLS) {
            Object[] cached = POOLS.get(seed);
            if (cached != null && now - (Long) cached[0] < POOL_TTL_MS) {
                return (List<Object>) cached[1];
            }
        }
        Object service = LikeBus.service();
        Object repository = service == null ? null : Refl.call(service, "getRepository");
        if (repository == null) {
            return new ArrayList<Object>();
        }
        List<String> one = new ArrayList<String>();
        one.add(seed);
        Object result = Refl.suspend(repository, "provideRecommendations", one, 20000);
        List<Object> list = result instanceof List ? new ArrayList<Object>((List<Object>) result) : new ArrayList<Object>();
        synchronized (POOLS) {
            POOLS.put(seed, new Object[] {Long.valueOf(now), list});
        }
        return list;
    }

    private static final class Candidate {
        Song song;
        double score;
    }

    private static void fill(Object state) {
        List<Object> queue = LocalShuffle.queue(state);
        int currentId = LocalShuffle.songId(state);
        if (queue == null) {
            return;
        }
        int at = LocalShuffle.indexOf(queue, currentId);
        Song now = at >= 0 ? Song.of(queue.get(at)) : null;
        Map<String, Double> affinity = PlayHistory.artistAffinity(liked());
        Set<String> blocked = PlayHistory.recentSids(80);
        for (Object item : queue) {
            Song song = Song.of(item);
            if (song != null) {
                blocked.add(song.sid);
            }
        }
        double top = 1.0;
        for (Double value : affinity.values()) {
            top = Math.max(top, value);
        }
        Map<String, Candidate> pool = new LinkedHashMap<String, Candidate>();
        for (String seed : seeds(now)) {
            List<Object> radio = radio(seed);
            int total = Math.max(1, radio.size());
            for (int i = 0; i < radio.size(); i++) {
                Song song = Song.of(radio.get(i));
                if (song == null || !song.spotify() || blocked.contains(song.sid) || pool.containsKey(song.sid)) {
                    continue;
                }
                Double like = affinity.get(song.lead());
                double taste = like == null ? 0.0 : Math.max(-1.0, Math.min(1.0, like / top));
                if (taste < -0.6) {
                    continue;
                }
                double rank = 1.0 - (double) i / (double) total;
                Candidate c = new Candidate();
                c.song = song;
                c.score = 0.40 * taste + 0.30 * rank + 0.20 * (like == null ? 0.5 : 0.0) + 0.10 * RANDOM.nextDouble();
                pool.put(song.sid, c);
            }
        }
        if (pool.isEmpty()) {
            Log.i(TAG, "no candidates");
            return;
        }
        int need = 1;
        List<Candidate> picked = new ArrayList<Candidate>();
        List<Candidate> left = new ArrayList<Candidate>(pool.values());
        while (picked.size() < need && !left.isEmpty()) {
            Candidate best = null;
            double bestValue = -1e9;
            for (Candidate c : left) {
                double sim = 0.0;
                for (Candidate p : picked) {
                    if (p.song.lead().equals(c.song.lead())) {
                        sim = 1.0;
                    }
                }
                if (now != null && now.lead().equals(c.song.lead())) {
                    sim = Math.max(sim, 0.7);
                }
                double value = c.score - LAMBDA * sim;
                if (value > bestValue) {
                    bestValue = value;
                    best = c;
                }
            }
            picked.add(best);
            left.remove(best);
        }
        List<Object> current = LocalShuffle.queue(state);
        if (current == null || !LocalShuffle.owns(state)) {
            return;
        }
        int index = LocalShuffle.indexOf(current, LocalShuffle.songId(state));
        if (index < 0) {
            return;
        }
        List<Object> next = new ArrayList<Object>(current);
        int slot = Math.min(next.size(), index + 3);
        for (Candidate c : picked) {
            Song before = slot - 1 >= 0 && slot - 1 < next.size() ? Song.of(next.get(slot - 1)) : null;
            Song after = slot < next.size() ? Song.of(next.get(slot)) : null;
            if ((before != null && before.lead().equals(c.song.lead())) || (after != null && after.lead().equals(c.song.lead()))) {
                slot = Math.min(next.size(), slot + 1);
            }
            next.add(slot, c.song.model);
            synchronized (PICKS) {
                PICKS.add(c.song.sid);
            }
            Log.i(TAG, "inserted " + c.song.title + " - " + c.song.artist + " at " + slot + " score=" + c.score);
            slot = Math.min(next.size(), slot + 3);
        }
        LocalShuffle.adopt(next);
        LocalShuffle.setQueue(state, next);
        LocalShuffle.setIndex(state, LocalShuffle.indexOf(next, LocalShuffle.songId(state)));
    }
}
