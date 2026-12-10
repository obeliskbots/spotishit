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
import android.util.Log;
import com.music.spotui.lyrics.TtmlLyrics;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for lyrics providers. */
public final class LyricsProviders {
    private static final String TAG = "SpotishitLyricSources";
    private static final long HIT_TTL = 6L * 60 * 60 * 1000;
    private static final long MISS_TTL = 2L * 60 * 60 * 1000;
    private static final long TOLERANCE = 2500;
    private static final Map<String, Meta> META = lru(96);
    private static final Map<String, Cached> RESULTS = lru(96);
    private static final Map<String, String[]> IDENTITY = lru(256);
    static volatile Http http = LyricsProviders::get;

    private LyricsProviders() { }

    interface Http { String get(String url) throws IOException; }

    static final class Meta {
        final String title, artist, album;
        final long duration;
        Meta(String title, String artist, String album, long duration) {
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.album = album == null ? "" : album;
            this.duration = Math.max(0, duration);
        }
    }

    private static final class Cached {
        final JSONObject data;
        final long at;
        Cached(JSONObject data, long at) { this.data = data; this.at = at; }
    }

    private static <V> Map<String, V> lru(final int size) {
        return java.util.Collections.synchronizedMap(new LinkedHashMap<String, V>(16, 0.75f, true) {
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) { return size() > size; }
        });
    }

    public static void remember(String id, String title, String artist, String album, long duration) {
        if (id == null || !id.matches("[A-Za-z0-9]{22}") || title == null || title.trim().isEmpty()) return;
        Meta previous = META.get(id);
        if (duration <= 0 && previous != null) duration = previous.duration;
        META.put(id, new Meta(title, artist, album, duration));
        BY_NAME.put(nameKey(title, artist), id);
    }

    public static void refreshStale(Context context, String id) {
        try {
            java.io.File file = new java.io.File(new java.io.File(context.getFilesDir(), "spicy-lyrics"), id + ".json");
            if (!file.isFile()) return;
            android.util.AtomicFile atomic = new android.util.AtomicFile(file);
            JSONObject data = new JSONObject(new String(atomic.readFully(), StandardCharsets.UTF_8));
            long now = System.currentTimeMillis();
            if (!staleForExtras(data, now)) return;
            data.put("extraCheckedAt", now).put("lookupAfter", 0);
            java.io.FileOutputStream output = atomic.startWrite();
            try { output.write(data.toString().getBytes(StandardCharsets.UTF_8)); atomic.finishWrite(output); }
            catch (IOException error) { atomic.failWrite(output); throw error; }
            com.music.spotui.lyrics.SpicyData.trim();
            Log.i(TAG, "cached " + data.optString("mode") + " lyrics from " + data.optString("source") + " queued for extra sources track=" + id);
        } catch (Throwable error) {
            Log.w(TAG, "cache refresh skipped " + error.getClass().getSimpleName());
        }
    }

    static boolean staleForExtras(JSONObject data, long now) {
        if (data == null || data.optBoolean("imported") || rank(data) >= 300) return false;
        if (now - data.optLong("extraCheckedAt", 0) < HIT_TTL) return false;
        return data.optLong("lookupAfter", 0) > now;
    }

    static int rank(JSONObject data) {
        if (!TtmlLyrics.usable(data)) return 0;
        String mode = data.optString("mode");
        if (mode.equals("Syllable")) {
            JSONArray lines = data.optJSONArray("lines");
            for (int i = 0; lines != null && i < lines.length(); i++) {
                JSONArray words = lines.optJSONObject(i) == null ? null : lines.optJSONObject(i).optJSONArray("words");
                if (words != null && words.length() > 0) return 300;
            }
            return 200;
        }
        return mode.equals("Line") ? 200 : 100;
    }

    public static JSONObject after(Context context, String id, JSONObject spicy, Throwable error) throws Exception {
        if (spicy != null && rank(spicy) >= 300) return spicy;
        JSONObject extra = null;
        try { extra = fetch(context, id, spicy == null ? 0 : rank(spicy)); }
        catch (Throwable failure) { Log.w(TAG, "extra lyric sources failed " + failure.getClass().getSimpleName()); }
        long now = System.currentTimeMillis();
        if (extra != null && (spicy == null || rank(extra) > rank(spicy))) return extra.put("extraCheckedAt", now);
        if (spicy != null) return spicy.put("extraCheckedAt", now);
        if (error instanceof Exception) throw (Exception) error;
        if (error instanceof Error) throw (Error) error;
        return null;
    }

    static volatile long grace = 900;
    static volatile long held = 1200;
    static volatile long cap = 14000;
    private static final Map<String, Lookup> INFLIGHT = new java.util.HashMap<String, Lookup>();
    private static final java.util.concurrent.ThreadPoolExecutor SOURCES = new java.util.concurrent.ThreadPoolExecutor(0, 16, 20, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<Runnable>(), runnable -> {
                Thread thread = new Thread(runnable, "SpotishitLyricSource");
                thread.setDaemon(true);
                return thread;
            });
    private static volatile Context app;
    private static volatile boolean widened;

    static final class Lookup {
        final String id;
        final long started = System.currentTimeMillis();
        JSONObject best;
        int bestSource = Integer.MAX_VALUE;
        long firstUsable;
        int pending = 4;
        boolean returned;
        Lookup(String id) { this.id = id; }

        synchronized void offer(int source, JSONObject found, long length) {
            if (found != null && fits(found, length)) {
                int ours = rank(found), theirs = rank(best);
                if (ours > 0 && (ours > theirs || ours == theirs && source < bestSource)) {
                    if (best == null) firstUsable = System.currentTimeMillis();
                    boolean late = returned && ours > theirs;
                    best = found;
                    bestSource = source;
                    if (late) upgradeLater(id);
                }
            }
            notifyAll();
        }

        synchronized void finish() {
            pending--;
            if (pending == 0) {
                RESULTS.put(id, new Cached(best, started));
                synchronized (INFLIGHT) { if (INFLIGHT.get(id) == this) INFLIGHT.remove(id); }
                if (best != null) note(false, "extra lyrics track=" + id + " source=" + best.optString("source") + " mode=" + best.optString("mode") + " exact=" + best.optBoolean("exactMatch") + " ms=" + (System.currentTimeMillis() - started));
            }
            notifyAll();
        }

        synchronized JSONObject await(int have, long limit) throws Exception {
            long called = System.currentTimeMillis();
            while (true) {
                long now = System.currentTimeMillis();
                if (rank(best) >= 300 || pending <= 0) break;
                long wait;
                if (have > 0) wait = called + held - now;
                else if (best != null) wait = firstUsable + grace - now;
                else wait = called + limit - now;
                if (wait <= 0) break;
                wait(wait);
            }
            returned = true;
            note(false, "extra lookup track=" + id + " waited=" + (System.currentTimeMillis() - called) + "ms age=" + (System.currentTimeMillis() - started) + "ms pending=" + pending + " rank=" + rank(best));
            return best == null ? null : new JSONObject(best.toString());
        }
    }

    public static void prewarm(Context context, String id) {
        try {
            if (context != null) app = context.getApplicationContext();
            widen();
            if (id == null || !id.matches("[A-Za-z0-9]{22}")) return;
            Cached cached = RESULTS.get(id);
            long now = System.currentTimeMillis();
            if (cached != null && now - cached.at < (cached.data == null ? MISS_TTL : HIT_TTL)) return;
            if (context != null) {
                java.io.File file = new java.io.File(new java.io.File(context.getFilesDir(), "spicy-lyrics"), id + ".json");
                if (file.isFile()) {
                    JSONObject saved = new JSONObject(new String(new android.util.AtomicFile(file).readFully(), StandardCharsets.UTF_8));
                    if (rank(saved) >= 300 || saved.optLong("lookupAfter", 0) > now) return;
                }
            }
            start(id);
        } catch (Throwable error) {
            note(true, "lyric prewarm skipped " + error.getClass().getSimpleName());
        }
    }

    static void widen() {
        if (widened) return;
        widened = true;
        try {
            java.lang.reflect.Field field = com.music.spotui.lyrics.SpicyData.class.getDeclaredField("WORK");
            field.setAccessible(true);
            java.util.concurrent.ThreadPoolExecutor work = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
            if (work.getMaximumPoolSize() < 4) {
                work.setMaximumPoolSize(4);
                work.setCorePoolSize(4);
            }
            note(false, "lyric workers=" + work.getMaximumPoolSize());
        } catch (Throwable error) {
            note(true, "lyric pool unchanged " + error.getClass().getSimpleName());
        }
    }

    static void upgradeLater(String id) {
        Context context = app;
        if (context == null) return;
        try {
            java.io.File file = new java.io.File(new java.io.File(context.getFilesDir(), "spicy-lyrics"), id + ".json");
            if (!file.isFile()) return;
            android.util.AtomicFile atomic = new android.util.AtomicFile(file);
            JSONObject data = new JSONObject(new String(atomic.readFully(), StandardCharsets.UTF_8));
            if (rank(data) >= 300) return;
            data.put("lookupAfter", 0);
            java.io.FileOutputStream output = atomic.startWrite();
            try { output.write(data.toString().getBytes(StandardCharsets.UTF_8)); atomic.finishWrite(output); }
            catch (IOException error) { atomic.failWrite(output); throw error; }
            com.music.spotui.lyrics.SpicyData.trim();
            note(false, "better lyrics arrived late; next open upgrades track=" + id);
        } catch (Throwable error) {
            note(true, "late upgrade skipped " + error.getClass().getSimpleName());
        }
    }

    static Lookup start(String id) {
        final Lookup lookup;
        synchronized (INFLIGHT) {
            Lookup existing = INFLIGHT.get(id);
            if (existing != null) return existing;
            lookup = new Lookup(id);
            INFLIGHT.put(id, lookup);
        }
        final Meta meta = META.get(id);
        final long known = meta != null && meta.duration > 0 ? meta.duration : 0;
        final java.util.concurrent.CountDownLatch identified = new java.util.concurrent.CountDownLatch(1);
        final String[][] identity = {{null, null}};
        try {
            SOURCES.execute(() -> {
                try { identity[0] = identity(id); } catch (Throwable ignored) { } finally { identified.countDown(); }
                String isrc = identity[0][0];
                long duration = known > 0 ? known : parseLong(identity[0][1]);
                run(lookup, 0, duration, () -> lrcRed(isrc, duration));
                run(lookup, 2, duration, () -> meta == null ? null : unison(meta, isrc, duration));
                attempt(lookup, 3, duration, () -> meta == null ? null : lrcMux(meta, isrc, duration));
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            synchronized (INFLIGHT) { INFLIGHT.remove(id); }
            note(true, "lyric sources busy; serial fallback");
            return null;
        }
        run(lookup, 1, -1, () -> {
            long duration = known;
            if (duration <= 0) {
                identified.await(10, java.util.concurrent.TimeUnit.SECONDS);
                duration = parseLong(identity[0][1]);
            }
            JSONObject found = amll(id, duration);
            return found != null && fits(found, duration) ? found : null;
        });
        return lookup;
    }

    private static void run(Lookup lookup, int source, long duration, Original task) {
        try { SOURCES.execute(() -> attempt(lookup, source, duration, task)); }
        catch (java.util.concurrent.RejectedExecutionException error) { attempt(lookup, source, duration, task); }
    }

    private static void attempt(Lookup lookup, int source, long duration, Original task) {
        JSONObject found = null;
        try { found = task.get(); }
        catch (Throwable failure) { note(true, "source " + source + " unavailable " + failure.getClass().getSimpleName()); }
        finally {
            try { lookup.offer(source, found, Math.max(0, duration)); }
            finally { lookup.finish(); }
        }
    }

    static void note(boolean warn, String text) {
        try { if (warn) Log.w(TAG, text); else Log.i(TAG, text); } catch (Throwable ignored) { }
    }

    static JSONObject fetch(Context context, String id) throws Exception {
        return fetch(context, id, 0);
    }

    static JSONObject fetch(Context context, String id, int have) throws Exception {
        if (id == null || !id.matches("[A-Za-z0-9]{22}")) return null;
        if (context != null) app = context.getApplicationContext();
        long now = System.currentTimeMillis();
        Cached cached = RESULTS.get(id);
        if (cached != null && now - cached.at < (cached.data == null ? MISS_TTL : HIT_TTL)) return cached.data == null ? null : new JSONObject(cached.data.toString());
        Lookup lookup = start(id);
        if (lookup != null) return lookup.await(have, cap);
        return serial(id);
    }

    private static final Map<String, String> BY_NAME = lru(256);

    static String nameKey(String title, String artist) {
        return normalize(title == null ? "" : title) + "|" + normalize(artist == null ? "" : artist);
    }

    static JSONObject known(String title, String artist) {
        try {
            String id = BY_NAME.get(nameKey(title, artist));
            if (id == null) return null;
            Cached cached = RESULTS.get(id);
            long now = System.currentTimeMillis();
            if (cached != null && now - cached.at < (cached.data == null ? MISS_TTL : HIT_TTL)) return cached.data == null ? null : new JSONObject(cached.data.toString()).put("extraCheckedAt", now);
            Lookup lookup;
            synchronized (INFLIGHT) { lookup = INFLIGHT.get(id); }
            if (lookup == null) return null;
            JSONObject found = lookup.await(0, 3000);
            return found == null ? null : found.put("extraCheckedAt", now);
        } catch (Throwable error) {
            note(true, "extra lyric reuse skipped " + error.getClass().getSimpleName());
            return null;
        }
    }

    static JSONObject serial(String id) throws Exception {
        long now = System.currentTimeMillis();
        Meta meta = META.get(id);
        String[] identity = identity(id);
        String isrc = identity[0];
        long duration = meta != null && meta.duration > 0 ? meta.duration : parseLong(identity[1]);
        JSONObject best = null;
        for (int source = 0; source < 4 && rank(best) < 300; source++) {
            JSONObject found = null;
            try {
                if (source == 0) found = lrcRed(isrc, duration);
                else if (source == 1) found = amll(id, duration);
                else if (source == 2 && meta != null) found = unison(meta, isrc, duration);
                else if (source == 3 && meta != null) found = lrcMux(meta, isrc, duration);
            } catch (Throwable failure) {
                Log.w(TAG, "source " + source + " unavailable " + failure.getClass().getSimpleName());
            }
            if (found != null && fits(found, duration) && rank(found) > rank(best)) best = found;
        }
        RESULTS.put(id, new Cached(best, now));
        return best == null ? null : new JSONObject(best.toString());
    }

    interface Original { JSONObject get() throws Exception; }

    public static JSONObject lrclib(String title, String artist, String album, long duration) throws Exception {
        JSONObject reused = known(title, artist);
        if (reused != null) return reused;
        java.lang.reflect.Method method = com.music.spotui.lyrics.SpicyData.class.getDeclaredMethod("lrclib", String.class, String.class, String.class, long.class);
        method.setAccessible(true);
        java.lang.reflect.Field retry = com.music.spotui.lyrics.SpicyData.class.getDeclaredField("serviceRetry");
        retry.setAccessible(true);
        Original original = () -> {
            long before = retry.getLong(null);
            try { return (JSONObject) method.invoke(null, title, artist, album, duration); }
            catch (java.lang.reflect.InvocationTargetException error) {
                Throwable cause = error.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw error;
            } finally {
                retry.setLong(null, before);
            }
        };
        return lrclibGuarded(original, title, artist, duration, 700);
    }

    static JSONObject lrclibGuarded(Original original, String title, String artist, long duration, long pause) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try { return original.get(); }
            catch (Exception error) {
                last = error;
                if (!busy(error)) break;
                if (attempt == 0 && pause > 0) Thread.sleep(pause);
            }
        }
        try {
            JSONObject searched = lrclibSearch(title, artist, duration);
            if (searched != null) return searched;
        } catch (Exception error) {
            if (!busy(error) && !busy(last)) throw last;
        }
        if (busy(last)) {
            try { Log.w(TAG, "LRCLIB busy; treated as no lyrics " + last.getMessage()); } catch (Throwable ignored) { }
            return null;
        }
        throw last;
    }

    static boolean busy(Throwable error) {
        if (error == null) return false;
        if (error instanceof java.net.SocketTimeoutException) return true;
        String message = String.valueOf(error.getMessage());
        return message.matches(".*HTTP (429|5\\d\\d).*");
    }

    static JSONObject lrclibSearch(String title, String artist, long duration) throws Exception {
        String body = http.get("https://lrclib.net/api/search?track_name=" + encode(title) + "&artist_name=" + encode(artist.split(",")[0].trim()));
        if (body == null) return null;
        JSONArray results = new JSONArray(body);
        JSONObject best = null;
        double bestGap = Double.MAX_VALUE;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null || !sameTitle(item.optString("trackName"), title) || !sameArtist(item.optString("artistName"), artist)) continue;
            double seconds = item.optDouble("duration", 0);
            double gap = duration > 0 ? Math.abs(seconds - duration / 1000.0) : 0;
            if (duration > 0 && (seconds <= 0 || gap > 4)) continue;
            boolean synced = !item.optString("syncedLyrics").trim().isEmpty();
            boolean bestSynced = best != null && !best.optString("syncedLyrics").trim().isEmpty();
            if (item.optString("plainLyrics").trim().isEmpty() && !synced) continue;
            if (best == null || synced && !bestSynced || synced == bestSynced && gap < bestGap) { best = item; bestGap = gap; }
        }
        if (best == null) return null;
        String synced = best.optString("syncedLyrics");
        JSONObject data = TtmlLyrics.parseLrc(synced.trim().isEmpty() ? best.optString("plainLyrics") : synced, "LRCLIB");
        return data == null || !fits(data, duration) ? null : data.put("source", "LRCLIB");
    }

    static boolean fits(JSONObject data, long duration) {
        return duration <= 0 || TtmlLyrics.lastEnd(data) <= duration + TOLERANCE;
    }

    private static long parseLong(String value) {
        try { return value == null ? 0 : Long.parseLong(value); } catch (NumberFormatException error) { return 0; }
    }

    static String cachedIsrc(String id) {
        if (id == null || id.isEmpty()) return "";
        String[] cached = IDENTITY.get(id);
        if (cached == null || cached.length == 0 || cached[0] == null) return "";
        return DownloadRecognitionRules.normalizeIsrc(cached[0]);
    }

    static String[] identity(String id) {
        String[] cached = IDENTITY.get(id);
        if (cached != null) return cached;
        String[] result = {null, null};
        try {
            String bearer = NbStream.bearer();
            if (bearer != null && !bearer.isEmpty()) {
                JSONObject metadata = new JSONObject(Drmare.metadata(Drmare.gid(id), bearer));
                result = identityFrom(metadata);
                IDENTITY.put(id, result);
            }
        } catch (Throwable error) {
            Log.w(TAG, "Spotify ISRC lookup failed " + error.getClass().getSimpleName());
        }
        return result;
    }

    static String[] identityFrom(JSONObject metadata) {
        String isrc = null;
        JSONArray external = metadata.optJSONArray("external_id");
        for (int i = 0; external != null && i < external.length(); i++) {
            JSONObject entry = external.optJSONObject(i);
            if (entry != null && "isrc".equalsIgnoreCase(entry.optString("type")) && entry.optString("id").matches("[A-Za-z0-9]{12}")) isrc = entry.optString("id").toUpperCase(Locale.ROOT);
        }
        long duration = metadata.optLong("duration");
        return new String[]{isrc, duration > 0 ? String.valueOf(duration) : null};
    }

    static JSONObject label(JSONObject data, String source, boolean exact) throws Exception {
        if (data == null) return null;
        return data.put("source", source).put("provider", source).put("exactMatch", exact);
    }

    static JSONObject lrcRed(String isrc, long duration) throws Exception {
        if (isrc == null) return null;
        String body = http.get("https://lrc.red/s/" + isrc + ".song.json");
        if (body == null) return null;
        JSONObject song = new JSONObject(body);
        if (!isrc.equalsIgnoreCase(song.optString("id", isrc))) return null;
        String ttml = song.optString("source");
        if (ttml.isEmpty() || !ttml.contains("<tt")) return null;
        double seconds = song.optDouble("duration", 0);
        if (duration > 0 && seconds > 0 && Math.abs(seconds * 1000 - duration) > TOLERANCE) return null;
        boolean model = song.optBoolean("byModel") || "true".equalsIgnoreCase(song.optString("byModel"));
        return label(TtmlLyrics.parse(ttml).data, model ? "lrc.red (AI sync)" : "Apple Music via lrc.red", true);
    }

    static JSONObject amll(String id, long duration) throws Exception {
        String body = http.get("https://raw.githubusercontent.com/amll-dev/amll-ttml-db/refs/heads/main/spotify-lyrics/" + id + ".ttml");
        if (body == null || !body.contains("<tt")) return null;
        TtmlLyrics.Parsed parsed = TtmlLyrics.parse(body);
        if (!parsed.spotifyIds.isEmpty() && !parsed.spotifyIds.contains(id)) return null;
        return label(parsed.data, "AMLL TTML DB", true);
    }

    static JSONObject unison(Meta meta, String isrc, long duration) throws Exception {
        String body = http.get("https://unison.boidu.dev/lyrics/search?q=" + encode(meta.artist.split(",")[0].trim() + " " + meta.title));
        if (body == null) return null;
        JSONArray results = new JSONObject(body).optJSONArray("data");
        String chosen = null;
        boolean exact = false;
        for (int i = 0; results != null && i < results.length() && chosen == null; i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String theirIsrc = item.optString("isrc");
            if (isrc != null && isrc.equalsIgnoreCase(theirIsrc)) { chosen = item.optString("id"); exact = true; continue; }
            if (isrc != null && !theirIsrc.isEmpty()) continue;
            if (!sameTitle(item.optString("song"), meta.title) || !sameArtist(item.optString("artist"), meta.artist)) continue;
            long theirs = Math.round(item.optDouble("duration", 0) * 1000);
            if (duration > 0 && (theirs <= 0 || Math.abs(theirs - duration) > 3000)) continue;
            chosen = item.optString("id");
        }
        if (chosen == null || !chosen.matches("[A-Za-z0-9_-]{1,64}")) return null;
        String detail = http.get("https://unison.boidu.dev/lyrics/" + chosen);
        if (detail == null) return null;
        JSONObject data = new JSONObject(detail).optJSONObject("data");
        if (data == null) return null;
        String lyrics = data.optString("lyrics");
        if (lyrics.isEmpty()) return null;
        String format = data.optString("format").toLowerCase(Locale.ROOT);
        JSONObject parsed = format.equals("ttml") || lyrics.contains("<tt") ? TtmlLyrics.parse(lyrics).data : TtmlLyrics.parseLrc(lyrics, "Unison");
        return label(parsed, "Unison", exact);
    }

    static JSONObject lrcMux(Meta meta, String isrc, long duration) throws Exception {
        String url = "https://api.lrcmux.dev/get?artist=" + encode(meta.artist.split(",")[0].trim()) + "&title=" + encode(meta.title)
                + (duration > 0 ? "&duration=" + Math.round(duration / 1000.0) : "") + "&format=json&level=word";
        String body = http.get(url);
        if (body == null) return null;
        JSONObject root = new JSONObject(body);
        JSONObject track = root.optJSONObject("track");
        if (track == null) return null;
        String theirIsrc = track.optString("isrc");
        boolean exact = isrc != null && isrc.equalsIgnoreCase(theirIsrc);
        if (!exact) {
            if (isrc != null && !theirIsrc.isEmpty()) return null;
            if (!sameTitle(track.optString("title"), meta.title) || !sameArtist(track.optString("artist"), meta.artist)) return null;
            long theirs = Math.round(track.optDouble("duration", 0) * 1000);
            if (duration > 0 && (theirs <= 0 || Math.abs(theirs - duration) > 3000)) return null;
        }
        JSONArray lines = root.optJSONArray("lines");
        if (lines == null || lines.length() == 0) return null;
        double max = 0;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line != null) max = Math.max(max, Math.max(line.optDouble("start", 0), line.optDouble("end", 0)));
        }
        double scale = max > 1000 ? 1 : 1000;
        JSONArray normalized = new JSONArray();
        boolean words = false;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            JSONArray timed = line.optJSONArray("words");
            StringBuilder text = new StringBuilder();
            JSONArray parts = new JSONArray();
            if (timed != null) for (int w = 0; w < timed.length(); w++) {
                JSONObject word = timed.optJSONObject(w);
                if (word == null || word.optString("text").trim().isEmpty() || !word.has("start")) continue;
                String raw = word.optString("text");
                if (text.length() > 0) text.append(' ');
                int from = text.length();
                text.append(raw.trim());
                long start = Math.round(word.optDouble("start") * scale), end = Math.round(word.optDouble("end", word.optDouble("start")) * scale);
                parts.put(new JSONObject().put("from", from).put("to", text.length()).put("romanFrom", from).put("romanTo", text.length()).put("start", start).put("end", Math.max(start, end)));
            }
            if (parts.length() == 0) { text.setLength(0); text.append(line.optString("text").trim()); }
            else words = true;
            if (text.length() == 0 || !line.has("start")) continue;
            long start = Math.round(line.optDouble("start") * scale), end = Math.round(line.optDouble("end", line.optDouble("start")) * scale);
            normalized.put(new JSONObject().put("text", text.toString()).put("roman", text.toString()).put("start", start).put("end", Math.max(start, end)).put("words", parts).put("opposite", false));
        }
        if (normalized.length() == 0) return null;
        if (!words) for (int i = 0; i < normalized.length(); i++) normalized.getJSONObject(i).put("words", new JSONArray());
        JSONObject origin = root.optJSONObject("meta") == null ? null : root.optJSONObject("meta").optJSONObject("source");
        String name = origin == null || origin.optString("name").isEmpty() ? "LRCMux" : "LRCMux · " + origin.optString("name");
        return label(new JSONObject().put("mode", words ? "Syllable" : "Line").put("lines", normalized), name, exact);
    }

    static String normalize(String value) {
        if (value == null) return "";
        String text = Normalizer.normalize(value, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
        text = text.replaceAll("[(\\[](?:feat|ft|with)\\.?\\s[^)\\]]*[)\\]]", " ").replaceAll("\\s-\\s(?:feat|ft)\\.?\\s.*$", " ");
        text = text.replace('&', ' ').replaceAll("\\band\\b", " ");
        return text.replaceAll("[^\\p{L}\\p{N}]+", " ").trim().replaceAll("\\s+", " ");
    }

    static boolean sameTitle(String theirs, String ours) {
        String a = normalize(theirs), b = normalize(ours);
        return !a.isEmpty() && a.equals(b);
    }

    static boolean sameArtist(String theirs, String ours) {
        String candidate = normalize(theirs);
        if (candidate.isEmpty()) return false;
        for (String part : ours.split(",|\\s&\\s|\\sfeat\\.?\\s|\\sx\\s")) {
            String artist = normalize(part);
            if (!artist.isEmpty() && (candidate.equals(artist) || (" " + candidate + " ").contains(" " + artist + " ") || (" " + artist + " ").contains(" " + candidate + " "))) return true;
        }
        return false;
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }

    static String get(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "Spotishit/1.8.506 (lyrics)");
        connection.setRequestProperty("Accept", "application/json, application/ttml+xml, text/plain");
        try {
            int code = connection.getResponseCode();
            if (code == 404 || code == 204) return null;
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > TtmlLyrics.MAX_CHARS) throw new IOException("Response too large");
                    output.write(buffer, 0, count);
                }
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }
}
