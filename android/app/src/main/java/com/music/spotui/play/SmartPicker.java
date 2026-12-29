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
import android.util.Log;
import com.music.spotui.AppContext;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.stream.PlaybackQueue;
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
    // A pick can land four rows ahead when it is moved past a song by the same artist.
    private static final int WINDOW = 4;
    private static final int SEEDS = 3;
    private static final long COOLDOWN_MS = 5000;
    private static final long POOL_TTL_MS = 10L * 60 * 1000;
    private static final double LAMBDA = 0.35;
    private static final Random RANDOM = new Random();
    private static final Set<String> PICKS = new HashSet<String>();
    private static final Map<String, Pool> POOLS = new HashMap<String, Pool>();
    private static volatile boolean busy;
    /** When songs were looked for last, in milliseconds since the phone was started. */
    private static long lastRun = -COOLDOWN_MS;

    private SmartPicker() {
    }

    static void reset() {
        synchronized (PICKS) {
            PICKS.clear();
        }
    }

    /** Takes the songs of a restored [queue] that the order [before] shuffling does not hold as picks. */
    static void restored(List<SongsModel> queue, List<SongsModel> before) {
        Set<Integer> own = new HashSet<Integer>();
        for (SongsModel item : before) {
            own.add(item.getId());
        }
        synchronized (PICKS) {
            for (SongsModel item : queue) {
                if (!own.contains(item.getId())) {
                    PICKS.add(item.getSpotifyTrackId());
                }
            }
        }
    }

    static void kick(final CurrentSongState state) {
        if (busy || !LocalShuffle.smart() || PlaybackQueue.active(state)) {
            return;
        }
        List<SongsModel> queue = LocalShuffle.queue(state);
        if (queue.isEmpty()) {
            return;
        }
        // The selected copy of the playing song, when the queue holds it more than once. The
        // queue, the song, its row and the listener's list choice are read here, on the main
        // thread, together; the picks are inserted only while all of them are unchanged.
        final List<SongsModel> origin = queue;
        final int currentId = LocalShuffle.songId(state);
        final int at = LocalShuffle.indexFor(state, queue, currentId);
        final long choice = state.latestUserChoice();
        if (at < 0) {
            return;
        }
        for (int i = at + 1; i < queue.size() && i <= at + WINDOW; i++) {
            Song song = Song.of(queue.get(i));
            if (song != null && picked(song.sid)) {
                return;
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastRun < COOLDOWN_MS) {
            return;
        }
        lastRun = now;
        busy = true;
        Thread thread = new Thread(new Runnable() {
            public void run() {
                try {
                    fill(state, origin, currentId, at, choice);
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

    /** True when [item] is in the queue because Smart Shuffle put it there. */
    static boolean picked(SongsModel item) {
        Song song = Song.of(item);
        return song != null && picked(song.sid);
    }

    private static boolean picked(String sid) {
        synchronized (PICKS) {
            return PICKS.contains(sid);
        }
    }

    private static Set<Integer> liked() {
        Set<Integer> out = new HashSet<Integer>();
        Context context = AppContext.get();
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

    static List<SongsModel> radio(String seed) {
        long now = SystemClock.elapsedRealtime();
        synchronized (POOLS) {
            POOLS.values().removeIf(pool -> now - pool.at >= POOL_TTL_MS);
            Pool cached = POOLS.get(seed);
            if (cached != null) {
                return cached.songs;
            }
        }
        List<SongsModel> songs = ListEnd.recommendationsBlocking(seed);
        // An empty answer is also what a lost connection gives, so the next song asks again.
        if (!songs.isEmpty()) {
            synchronized (POOLS) {
                POOLS.put(seed, new Pool(now, songs));
            }
        }
        return songs;
    }

    /** The recommendations for one seed song and when they were read. */
    private static final class Pool {
        final long at;
        final List<SongsModel> songs;

        Pool(long at, List<SongsModel> songs) {
            this.at = at;
            this.songs = songs;
        }
    }

    static final class Candidate {
        Song song;
        double score;
    }

    private static void fill(final CurrentSongState state, final List<SongsModel> queue, final int currentId, final int at,
            final long choice) {
        Song now = at >= 0 ? Song.of(queue.get(at)) : null;
        Map<String, Double> affinity = PlayHistory.artistAffinity(liked());
        Set<String> blocked = PlayHistory.recentSids(80);
        for (SongsModel item : queue) {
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
            List<SongsModel> radio = radio(seed);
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
        // The queue is changed on the main thread, like every other queue change, after checking
        // that the picks still apply: the same queue, still owned by the shuffle tracker, the
        // same selected row (the picks were made for that song) and Smart Shuffle still on.
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            public void run() {
                insert(state, queue, currentId, at, choice, picked);
            }
        });
    }

    static void insert(CurrentSongState state, List<SongsModel> origin, int songId, int row, long choice, List<Candidate> picked) {
        if (!LocalShuffle.smart()) {
            return;
        }
        // A list the listener chose since the picks were requested (the same list started again,
        // or a list that is still loading) makes them stale even when the queue looks the same.
        if (!state.isLatestUserChoice(choice)) {
            return;
        }
        List<SongsModel> current = LocalShuffle.queue(state);
        if (current != origin || !LocalShuffle.owns(state)) {
            return;
        }
        int index = LocalShuffle.indexFor(state, current, LocalShuffle.songId(state));
        if (index < 0 || LocalShuffle.songId(state) != songId || index != row) {
            return;
        }
        List<SongsModel> next = new ArrayList<SongsModel>(current);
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
        // Every pick goes after the selected song, so the selected copy keeps its index.
        LocalShuffle.publish(state, next, index, true);
    }
}
