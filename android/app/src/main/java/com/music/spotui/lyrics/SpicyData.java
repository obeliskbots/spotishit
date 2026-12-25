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

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;
import com.music.spotui.data.entity.SongsModel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Finds the synced lyrics of a song and keeps them.
 *
 * <p>Lyrics come from the listener's own files, from what was saved earlier and from several
 * sources on the network, the best of which wins. Each song has at most one lookup at a time,
 * however many views ask for it (see {@link LyricsLookup}); {@link LyricsSearch} does its work.
 */
public final class SpicyData {
    static final String LOG_TAG = "SpicyLyrics";

    static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(
            2, 2, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(24));

    static {
        WORK.allowCoreThreadTimeOut(true);
    }

    /**
     * When Try again was last used, on the {@link #stamp} clock; lyrics looked up before it are
     * looked up again.
     */
    private static volatile long forceAfter;

    /** The last value of {@link #stamp}. Guarded by {@code SpicyData.class}. */
    private static long lastStamp;

    static final Handler MAIN = new Handler(Looper.getMainLooper());

    /**
     * Lyrics kept in memory: the playing song and the few around it. A parsed lyric file takes
     * several times its text size in memory, and measuring each entry meant writing it out as text
     * again, so the cache counts entries instead; older entries are read back from the files
     * written below when they are asked for again.
     */
    static final LruCache<String, JSONObject> MEMORY = new LruCache<String, JSONObject>(4);

    /** Frees the lyrics kept in memory; they stay on the disk. */
    public static void trim() {
        MEMORY.evictAll();
    }

    /** Receives lyrics, source status, and cache information. */
    public interface Callback {
        void done(JSONObject data, String status, boolean cached);

        /**
         * Like {@link #done(JSONObject, String, boolean)}, with {@code incomplete} true when a
         * lyrics extension was left out of the lookup that produced this answer (see {@link
         * LyricsSearch#askExtensions}), so a lyrics view in front can look once more.
         */
        default void done(JSONObject data, String status, boolean cached, boolean incomplete) {
            done(data, status, cached);
        }

        /**
         * Saved lyrics shown while a lookup is still running. The lookup's own answer follows
         * through {@code done} when the lyrics changed, and always when these were incomplete.
         */
        default void preview(JSONObject data, boolean incomplete) {
            done(data, "", true, incomplete);
        }
    }

    /**
     * Whether stored lyrics were found while a lyrics extension was left out (marked {@code
     * pluginPending}).
     */
    static boolean incomplete(JSONObject data) {
        return data != null && data.optBoolean("pluginPending");
    }

    /**
     * A clock in milliseconds that never returns the same value twice, so Try again and the start
     * of a lookup are always ordered.
     */
    static synchronized long stamp() {
        lastStamp = Math.max(System.currentTimeMillis(), lastStamp + 1);
        return lastStamp;
    }

    /**
     * Looks up the lyrics of {@code value}, a {@link SongsModel}, so they are saved before they are
     * needed.
     */
    public static void prefetch(Context context, Object value) {
        if (context == null || !(value instanceof SongsModel)) return;
        SongsModel song = (SongsModel) value;
        request(
                context, PlayingTrack.songId(song), song.getTitle(), song.getSinger(),
                song.getAlbum(), song.getDurationMs(), song.getUrl(), null);
    }

    /**
     * Looks up the lyrics of a song being saved and waits up to 35 s for them, so they can be
     * written into the file. Saving is something the listener asked for, so this lookup may start a
     * lyrics extension's process even while the app is hidden. It waits for the lookup's own
     * answer, or for a saved copy that no extension was left out of.
     */
    public static void awaitDownload(Context context, SongsModel song) {
        if (context == null || song == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            prefetch(context, song);
            return;
        }
        final CountDownLatch complete = new CountDownLatch(1);
        request(
                context, PlayingTrack.songId(song), song.getTitle(), song.getSinger(),
                song.getAlbum(), 0, song.getUrl(), true,
                new Callback() {
                    public void done(JSONObject data, String status, boolean cached) {
                        complete.countDown();
                    }

                    public void preview(JSONObject data, boolean incomplete) {
                        if (!incomplete) complete.countDown();
                    }
                });
        try {
            complete.await(35, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The name under which lyrics are kept: the catalog id, or a hash of the metadata without one.
     */
    private static String key(String id, String title, String artist, String album, long duration) {
        if (!id.isEmpty()) return id;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(
                            (title + "|" + artist + "|" + album + "|" + duration / 1000)
                                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("meta-");
            for (byte value : bytes) out.append(String.format(Locale.ROOT, "%02x", value));
            return out.toString();
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    /**
     * Looks up the lyrics of a song. {@code callback} is called on the main thread, at once with
     * lyrics that are saved.
     */
    public static void request(
            Context raw, final String track, final String title, final String artist,
            final String album, final long duration, Callback callback) {
        request(
                raw, track, title, artist, album, duration, selectedUrl(track, title, artist),
                callback);
    }

    private static void request(
            Context raw, final String track, final String title, final String artist,
            final String album, final long duration, final String songUrl, Callback callback) {
        request(raw, track, title, artist, album, duration, songUrl, false, callback);
    }

    private static void request(
            Context raw, final String track, final String title, final String artist,
            final String album, final long duration, final String songUrl, final boolean saving,
            Callback callback) {
        final Context context = raw.getApplicationContext();
        final String spotifyId = PlayingTrack.id(track);
        // A song without a catalog id is keyed by its metadata. When it is the selected song, its
        // album and length are used whoever asks, so the lyrics view, the widget (which knows no
        // album) and the lock screen share one key and one lookup.
        String keyAlbum = album == null ? "" : album;
        long keyDuration = duration;
        if (spotifyId.isEmpty()) {
            SongsModel song = sources.selectedSong();
            if (song != null && PlayingTrack.names(song, title, artist)) {
                keyAlbum = song.getAlbum();
                if (song.getDurationMs() > 0) keyDuration = song.getDurationMs();
            }
        }
        final String key = key(spotifyId, title, artist, keyAlbum, keyDuration);
        // The catalog length can be missing; the player's length of the same track is then the
        // only way to tell the versions of a song apart in name-based lookups.
        final long lookupDuration =
                keyDuration > 0 ? keyDuration : PlayingTrack.liveDuration(spotifyId);
        if (title.trim().isEmpty()) {
            deliver(callback, null, "Choose a track to see its lyrics", false, false);
            return;
        }
        JSONObject memory = remembered(key);
        if (memory != null
                && !SpicyCatalog.needsLookup(memory, System.currentTimeMillis(), forceAfter)
                && !extensionsLeftOut(memory, saving)) {
            deliver(callback, memory, "", true, incomplete(memory));
            return;
        }
        if (memory != null) preview(callback, memory);
        LyricsLookup lookup = LyricsLookup.join(
                new LyricsLookup.Request(
                        context, spotifyId, title, artist, keyAlbum, keyDuration, lookupDuration,
                        songUrl, key),
                callback, memory != null && !incomplete(memory), saving);
        if (lookup != null) start(lookup);
    }

    /**
     * The address of the selected song when it is the requested one, else an empty string; read
     * when the request is made, so a lookup that starts later does not take another song's file.
     */
    private static String selectedUrl(String track, String title, String artist) {
        SongsModel song = PlayingTrack.selectedSong();
        if (song == null) return "";
        String id = PlayingTrack.id(track == null ? "" : track);
        boolean same = id.isEmpty()
                ? PlayingTrack.names(song, title, artist)
                : id.equals(PlayingTrack.songId(song));
        return same ? song.getUrl() : "";
    }

    /**
     * Whether stored lyrics should be looked up again now because a lookup left a lyrics extension
     * out: true when the app is in front, or for a saved file ({@code saving}), so the lookup can
     * ask every extension. While the app is hidden the marker stays and does not make a lookup due.
     */
    static boolean extensionsLeftOut(JSONObject data, boolean saving) {
        return incomplete(data) && (saving || sources.front());
    }

    /** The lyrics of {@code key} kept in memory, unless they have expired. */
    static JSONObject remembered(String key) {
        JSONObject data = MEMORY.get(key);
        return SpicyCatalog.expired(data, System.currentTimeMillis()) || !sources.allowed(data)
                ? null
                : data;
    }

    /**
     * Starts {@code lookup} on the lookup workers; when they are full, every one of its callbacks
     * is told to try again.
     */
    private static void start(LyricsLookup lookup) {
        synchronized (LyricsLookup.PENDING) {
            lookup.startedAt = stamp();
            lookup.startedElapsed = SystemClock.elapsedRealtime();
        }
        try {
            WORK.execute(() -> run(lookup));
        } catch (RejectedExecutionException busy) {
            for (Callback waiter : LyricsLookup.finish(lookup, true)) {
                deliver(waiter, null, "Lyrics are busy. Tap Retry in a moment.", false, false);
            }
            startNext(lookup);
        }
    }

    /** Starts the lookup that waited for {@code lookup}, which has ended. */
    private static void startNext(LyricsLookup lookup) {
        LyricsLookup next;
        synchronized (LyricsLookup.PENDING) {
            next = lookup.next;
        }
        if (next != null) start(next);
    }

    /**
     * Runs {@code lookup}, answers every callback that waits for it and starts the lookup queued
     * after it.
     */
    private static void run(LyricsLookup lookup) {
        JSONObject imported = imported(lookup.request);
        if (imported != null) {
            for (Callback waiter : LyricsLookup.finish(lookup, true)) {
                deliver(waiter, imported, "", true, false);
            }
        } else {
            new LyricsSearch(lookup).run();
        }
        startNext(lookup);
    }

    /**
     * The lyrics that the listener imported for this track, which win over every source. They are
     * read on the lookup worker, not on the thread that asked.
     */
    private static JSONObject imported(LyricsLookup.Request request) {
        if (request.spotifyId.isEmpty()) return null;
        try {
            return sources.imported(request.context, request.spotifyId);
        } catch (Throwable error) {
            warn("Imported lyrics skipped", error);
            return null;
        }
    }

    static void warn(String message, Throwable error) {
        Log.w(LOG_TAG, message + ": " + error.getClass().getSimpleName());
    }

    /** Replaced in tests. */
    static volatile LyricsSources sources = new LyricsSources();

    /**
     * Try again: lyrics looked up before now are looked up again, and a request made from now on
     * does not join a lookup that started before (it waits for a fresh one queued after it).
     * Lookups already running still finish and save what they found.
     */
    public static void retry() {
        forceAfter = stamp();
        MEMORY.evictAll();
        LyricsSearch.forgetMisses();
    }

    /** When {@link #retry} was last called; a view that looked its lyrics up before asks again. */
    static long retriedAt() {
        return forceAfter;
    }

    /** Whether the lyrics that are shown should be looked up again now. */
    public static boolean needsRefresh(JSONObject data) {
        return data != null
                && (SpicyCatalog.needsLookup(data, System.currentTimeMillis(), forceAfter)
                        || extensionsLeftOut(data, false));
    }

    static void deliver(
            Callback callback, JSONObject data, String status, boolean cached, boolean incomplete) {
        if (callback != null) MAIN.post(() -> callback.done(data, status, cached, incomplete));
    }

    static void preview(Callback callback, JSONObject data) {
        boolean incomplete = incomplete(data);
        if (callback != null) MAIN.post(() -> callback.preview(data, incomplete));
    }
}
