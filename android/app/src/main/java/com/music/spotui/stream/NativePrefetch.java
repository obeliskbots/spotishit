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

package com.music.spotui.stream;

import android.content.Context;
import android.os.Looper;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Framework component for native prefetch. */
public final class NativePrefetch {
    private static final LinkedHashMap<String, Intro> INTROS = new LinkedHashMap<>(48, .75f, true);
    private static final Map<Object, Intro> SESSIONS = new IdentityHashMap<>();
    private static final LinkedBlockingDeque<Runnable> QUEUE = new LinkedBlockingDeque<>(64);
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, QUEUE,
            task -> { Thread t = new Thread(task, "Spotishit-intro"); t.setDaemon(true); return t; },
            (task, executor) -> { QUEUE.pollLast(); QUEUE.offerFirst(task); });
    private static volatile Context app;
    private static volatile long browsing;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Object, Long> ROWS = new IdentityHashMap<>();
    private static final ArrayList<Object> VISIBLE = new ArrayList<>();
    private static final Runnable SETTLED = NativePrefetch::settled;
    private NativePrefetch() { }

    static final class Park extends Error { }
    private static final class Intro {
        final Context context;
        final Object song;
        final String query, account, bearer;
        final long created = SystemClock.elapsedRealtime();
        volatile Object session, resolved;
        volatile boolean parked, full, resumed, finished, cancelled, backup;
        volatile Runnable task, expiry;
        Intro(Context context, Object song, String query) throws Exception {
            this.context = context; this.song = song; this.query = query;
            account = account(); bearer = NbStream.bearer();
        }
        boolean current() { return account.equals(account()) && !NbStream.bearer().isEmpty(); }
    }

    static String account() {
        try { return String.valueOf(PlaybackAccounts.browserContext()); }
        catch (Throwable ignored) { return ""; }
    }

    static boolean enabled(Context context) {
        try {
            return context != null && !PlaybackOfflineNetwork.offline()
                    && Boolean.TRUE.equals(PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "isPreloadEnabled", context))
                    && Boolean.TRUE.equals(PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "isSpotifyPlaybackCacheEnabled", context))
                    && (!PlaybackAccounts.configured() || PlaybackAccounts.fresh()) && !NbStream.bearer().isEmpty();
        } catch (Throwable ignored) { return false; }
    }

    public static void row(Object song) {
        if (app == null) {
            try { app = com.music.spotui.MyApplication.Companion.getInstance(); } catch (Throwable ignored) {}
        }
        Context context = app;
        if (context == null || Looper.myLooper() != Looper.getMainLooper() || !com.music.spotui.lyrics.SpicyPerformance.analyze()) return;
        long now = SystemClock.elapsedRealtime();
        browsing = now;
        Long previous = ROWS.get(song);
        if (previous != null && now - previous < 30000L) return;
        if (ROWS.size() > 96) ROWS.clear();
        ROWS.put(song, now);
        VISIBLE.remove(song);
        VISIBLE.add(song);
        while (VISIBLE.size() > 12) VISIBLE.remove(0);
        MAIN.removeCallbacks(SETTLED);
        MAIN.postDelayed(SETTLED, 350L);
    }

    private static void settled() {
        if (VISIBLE.isEmpty() || !com.music.spotui.lyrics.SpicyPerformance.analyze()) { VISIBLE.clear(); return; }
        List<Object> rows = new ArrayList<>(VISIBLE);
        VISIBLE.clear();
        offer(rows, app, false);
    }

    public static void offer(List<?> songs, Context context, boolean urgent) {
        if (context == null || songs == null) return;
        app = context.getApplicationContext(); browsing = SystemClock.elapsedRealtime();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            List<?> copy = new ArrayList<>(songs.subList(0, Math.min(songs.size(), urgent ? 10 : 24)));
            Context application = app;
            WORK.execute(() -> offer(copy, application, urgent));
            return;
        }
        if (!PlaybackStart.shouldSuppressExtensionPrefetch(context)) {
            ProviderBridge.current().prefetch(songs, context, urgent);
        }
        if (!enabled(context)) return;
        // Intros for rows on screen are speculative: they wait while the screen is off or the
        // device saves energy or data, and fewer rows are prepared on a metered network.
        if (!urgent && !com.music.spotui.cache.BackgroundBudget.allows(context, com.music.spotui.cache.BackgroundBudget.Work.VISIBLE)) return;
        int count = Math.min(songs.size(), urgent ? 10 : com.music.spotui.cache.BackgroundBudget.visibleRows(context, 24));
        for (int step = 0; step < count; step++) {
            int i = urgent ? count - 1 - step : step;
            try {
                Object owner = PlaybackReflect.owner("com.music.spotui.di.SongPlayer");
                Object song = songs.get(i);
                if (song instanceof String) song = PlaybackReflect.call(owner, "songForQuery", song);
                if (song == null || !DownloadReuse.text(song, "getSpotifyTrackId").matches("[A-Za-z0-9]{22}")) continue;
                String query = DownloadReuse.text(song, "getUrl");
                String key = account() + ":" + query;
                Intro intro;
                List<Intro> expired = new ArrayList<>();
                synchronized (INTROS) {
                    intro = INTROS.get(key);
                    if (intro != null && intro.current() && SystemClock.elapsedRealtime() - intro.created < 300000L) continue;
                    if (intro != null) expired.add(intro);
                    intro = new Intro(app, song, query);
                    INTROS.put(key, intro);
                    while (INTROS.size() > 32) {
                        String oldest = INTROS.keySet().iterator().next();
                        expired.add(INTROS.remove(oldest));
                    }
                }
                for (Intro old : expired) drop(old);
                Intro work = intro;
                intro.expiry = () -> drop(work);
                MAIN.postDelayed(intro.expiry, 300000L);
                Runnable task = () -> prepare(work);
                intro.task = task;
                if (urgent && WORK.getPoolSize() >= 3 && QUEUE.offerFirst(task)) continue;
                WORK.execute(task);
            } catch (Throwable error) { Log.i("SpotishitIntro", "offer " + error.getClass().getSimpleName()); }
        }
    }

    static boolean begin(Context context, String query, Object song, long token) {
        try {
            if (noKey(context, DownloadReuse.text(song, "getSpotifyTrackId"))) {
                Log.i("SpotishitIntro", "skip stream engine; no key remembered for " + DownloadReuse.text(song, "getSpotifyTrackId"));
                return false;
            }
            return ProviderBridge.current().begin("noteburner", context, query, song, token);
        }
        catch (Throwable error) { return false; }
    }

    private static final String NO_KEY = "spotishit_stream_no_key";
    private static final long NO_KEY_MS = 24L * 60 * 60 * 1000;

    static boolean noKey(Context context, String id) {
        try {
            if (context == null || id == null || !id.matches("[A-Za-z0-9]{22}")
                    || !context.getSharedPreferences("spotify_protected", 0).getBoolean("enabled", true)) return false;
            long at = context.getSharedPreferences(NO_KEY, 0).getLong(id, 0L);
            return at > 0 && System.currentTimeMillis() - at < NO_KEY_MS;
        } catch (Throwable ignored) { return false; }
    }

    public static void flush(Object session) {
        try {
            Object output = PlaybackReflect.field(session, "output");
            if (output instanceof java.io.RandomAccessFile) ((java.io.RandomAccessFile) output).getFD().sync();
        } catch (Throwable ignored) { }
    }

    static void warmDrm() {
        // Disabled: visible-row prefetch must not trigger Widevine DRM session warmup.
    }

    public static void streamFailed(Object session) {
        try {
            if (!Boolean.TRUE.equals(PlaybackReflect.field(session, "keyProblem"))) return;
            String id = String.valueOf(PlaybackReflect.field(session, "trackId"));
            Context context = (Context) PlaybackReflect.field(session, "context");
            if (context == null || !id.matches("[A-Za-z0-9]{22}")) return;
            android.content.SharedPreferences prefs = context.getSharedPreferences(NO_KEY, 0);
            long now = System.currentTimeMillis();
            android.content.SharedPreferences.Editor edit = prefs.edit();
            Map<String, ?> all = prefs.getAll();
            for (Map.Entry<String, ?> entry : all.entrySet())
                if (!(entry.getValue() instanceof Long) || now - (Long) entry.getValue() >= NO_KEY_MS) edit.remove(entry.getKey());
            edit.putLong(id, now).apply();
            warmDrm();
            Log.i("SpotishitIntro", "remembered no stream key for " + id);
        } catch (Throwable ignored) { }
    }

    private static void prepare(Intro intro) {
        try {
            if (intro.cancelled || !intro.current() || !enabled(intro.context)) return;
            Object owner = PlaybackReflect.owner("com.music.spotui.di.SongPlayer");
            String downloaded = (String) PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "downloadedPathForQuery", intro.context, intro.query);
            if (downloaded != null && !downloaded.isEmpty()) { intro.finished = true; return; }
            String local = (String) PlaybackReflect.call(owner, "spotifyCachedPlaybackPath", intro.context, intro.song);
            if (local != null && !local.isEmpty()) { intro.finished = true; return; }
            ProviderBridge provider = ProviderBridge.current();
            Object existing = provider.intro(intro.query);
            if (existing != null) {
                intro.finished = ((Number) PlaybackReflect.field(existing, "state")).intValue() != 3;
                return;
            }
            String id = DownloadReuse.text(intro.song, "getSpotifyTrackId");
            if (noKey(intro.context, id)) { warmDrm(); return; }
            Object session = provider.prepareIntro(intro.context, intro.query, intro.song);
            if (session == null) return;
            intro.session = session;
            synchronized (INTROS) { SESSIONS.put(session, intro); }
            ((Runnable) session).run();
            if (intro.parked) Log.i("SpotishitIntro", "ready track=" + DownloadReuse.text(intro.song, "getSpotifyTrackId")
                    + " bytes=" + PlaybackReflect.call(session, "written"));
        } catch (Throwable error) { Log.i("SpotishitIntro", "prepare " + error.getClass().getSimpleName()); }
        finally {
            if (!intro.parked || intro.cancelled) forget(intro);
        }
    }

    public static void remember(Object session, Object resolved) {
        synchronized (INTROS) { Intro intro = SESSIONS.get(session); if (intro != null) { intro.resolved = resolved; intro.backup = false; } }
    }

    public static void rememberBackup(Object session, Object resolved) {
        synchronized (INTROS) { Intro intro = SESSIONS.get(session); if (intro != null) { intro.resolved = resolved; intro.backup = true; } }
    }

    public static void checkpoint(Object session) {
        Intro intro;
        synchronized (INTROS) { intro = SESSIONS.get(session); }
        if (intro == null || intro.full) return;
        try {
            if (!intro.current()) { intro.parked = true; throw new Park(); }
            if (Boolean.TRUE.equals(PlaybackReflect.field(session, "play"))
                    || Boolean.TRUE.equals(PlaybackReflect.call(session, "promoteIsRequested"))) { intro.full = true; return; }
            if (Boolean.TRUE.equals(PlaybackReflect.field(session, "readyFired"))
                    && ((Number) PlaybackReflect.call(session, "written")).longValue() >= 512L * 1024) {
                synchronized (INTROS) {
                    if (!intro.full) { intro.parked = true; throw new Park(); }
                }
            }
        } catch (Park parked) { throw parked; }
        catch (Exception ignored) { }
    }

    public static boolean parked(Object session, Throwable error) {
        Intro intro;
        synchronized (INTROS) { intro = SESSIONS.get(session); }
        if (!(error instanceof Park) && (intro == null || !intro.cancelled)) return false;
        if (intro != null && (intro.cancelled || !intro.current())) {
            drop(intro);
            try { PlaybackReflect.call(session, "discard"); } catch (Exception ignored) { }
            synchronized (INTROS) { SESSIONS.remove(session); }
        }
        return true;
    }

    public static void completed(Object session) {
        Intro intro;
        synchronized (INTROS) {
            intro = SESSIONS.remove(session);
            if (intro != null) intro.finished = true;
        }
        forget(intro);
    }

    public static boolean autoDownload(Context context, Object session) {
        try { return Boolean.TRUE.equals(PlaybackReflect.field(session, "play"))
                && context.getSharedPreferences("settings_prefs", 0).getBoolean("auto_download_after_play_enabled", false); }
        catch (Exception ignored) { return false; }
    }

    public static void upcoming(Object session) {
        try { PlaybackStart.selected((Context) PlaybackReflect.field(session, "context"), String.valueOf(PlaybackReflect.field(session, "query"))); }
        catch (Exception ignored) { }
    }

    private static Class<?> playerType;
    /** Resolves the player class once; the label and claim paths run while a screen composes. */
    private static Class<?> player() throws ClassNotFoundException {
        if (playerType == null) playerType = Class.forName("com.music.spotui.di.SongPlayer");
        return playerType;
    }

    public static void claim(String query) {
        try {
            Object session = ProviderBridge.current().intro((String) query);
            if (session == null || ((Number) PlaybackReflect.field(session, "state")).intValue() == 3) return;
            long token = ((Number) PlaybackReflect.field(player(), "currentRequestToken")).longValue();
            for (String name : new String[]{"play", "token", "startedToken"}) {
                java.lang.reflect.Field field = session.getClass().getDeclaredField(name); field.setAccessible(true);
                field.set(session, name.equals("play") ? Boolean.TRUE : Long.valueOf(token));
            }
            consume(session);
        } catch (Exception error) { Log.i("SpotishitIntro", "claim " + error.getClass().getSimpleName()); }
    }

    public static String label(String source) {
        if (!"Spotify".equals(source)) return null;
        try {
            if (ProviderBridge.current().browserActive()) return null;
            if (CrossfadeStart.nativeOwns()) return "Spotify";
            Class<?> owner = player();
            Object query = PlaybackReflect.field(owner, "currentRequest");
            long token = ((Number) PlaybackReflect.field(owner, "currentRequestToken")).longValue();
            Object session = ProviderBridge.current().intro((String) query);
            return session != null && token > 0 && token == ((Number) PlaybackReflect.field(session, "token")).longValue()
                    && Boolean.TRUE.equals(PlaybackReflect.field(session, "play"))
                    && ((Number) PlaybackReflect.field(session, "state")).intValue() != 3 ? "Spotify" : null;
        } catch (Exception ignored) { return null; }
    }

    public static void consume(Object session) {
        Intro intro;
        synchronized (INTROS) {
            intro = SESSIONS.get(session);
            if (intro == null || intro.cancelled || intro.resumed || !intro.current()) return;
            intro.full = true;
            if (!intro.parked) return;
            intro.resumed = true;
        }
        Thread thread = new Thread(() -> {
            try {
                if (!intro.current()) { drop(intro); return; }
                if (intro.resolved == null) ((Runnable) session).run();
                else {
                    if (intro.backup) {
                        if (!Boolean.TRUE.equals(PlaybackReflect.call(session, "transferWithRetry", intro.resolved, PlaybackReflect.call(session, "total"))))
                            throw new java.io.IOException("stream continuation failed");
                    } else PlaybackReflect.call(session, "transferAll", intro.resolved);
                    PlaybackReflect.call(session, "finish");
                }
            } catch (Throwable error) {
                try { PlaybackReflect.call(session, "fail", error); } catch (Exception ignored) { }
            } finally { forget(intro); }
        }, "Spotishit-intro-continue");
        thread.setDaemon(true); thread.start();
    }

    static String path(Context context, Object song) throws Exception {
        Object owner = PlaybackReflect.owner("com.music.spotui.di.SongPlayer");
        String path = (String) PlaybackReflect.call(owner, "spotifyCachedPlaybackPath", context, song);
        if (path != null && !path.isEmpty()) return path;
        offer(Collections.singletonList(song), context, true);
        String query = DownloadReuse.text(song, "getUrl");
        long until = SystemClock.elapsedRealtime() + 10000L;
        while (SystemClock.elapsedRealtime() < until) {
            Object session = ProviderBridge.current().intro((String) query);
            if (session != null) {
                int state = ((Number) PlaybackReflect.field(session, "state")).intValue();
                if (state == 3) return null;
                if (state == 1 || state == 2) {
                    consume(session);
                    return ((File) PlaybackReflect.call(session, "currentFile")).toURI().toString();
                }
            } else if (ProviderBridge.current().introUnavailable(query)) return null;
            Thread.sleep(25);
        }
        return null;
    }

    public static void pruned(File file) {
        if (file == null || file.exists()) return;
        boolean removed = ProviderBridge.current().pruneIntro(file);
        if (removed && !com.music.spotui.lyrics.SpicyPerformance.analyze())
            MAIN.post(com.music.spotui.lyrics.BackgroundMemory::schedule);
    }
    private static void forget(Intro intro) {
        if (intro == null) return;
        boolean removed;
        synchronized (INTROS) {
            removed = INTROS.values().removeIf(value -> value == intro);
            if (intro.session != null) removed |= SESSIONS.remove(intro.session, intro);
        }
        if (intro.expiry != null) MAIN.removeCallbacks(intro.expiry);
        if (removed && !com.music.spotui.lyrics.SpicyPerformance.analyze())
            MAIN.post(com.music.spotui.lyrics.BackgroundMemory::schedule);
    }
    private static void drop(Intro intro) {
        if (intro == null || intro.full && !intro.finished) return;
        if (intro.finished) { forget(intro); return; }
        intro.cancelled = true;
        if (intro.task != null) QUEUE.remove(intro.task);
        if (intro.session == null) { forget(intro); return; }
        try {
            Object session = intro.session;
            PlaybackReflect.call(session, "cancel");
            ProviderBridge.current().discardIntro(intro.query, session);
            if (intro.parked) {
                PlaybackReflect.call(session, "discard");
                forget(intro);
            }
        } catch (Throwable ignored) { }
    }
}
