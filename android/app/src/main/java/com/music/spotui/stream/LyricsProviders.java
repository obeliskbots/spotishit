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
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Framework component for lyrics providers. */
public final class LyricsProviders {
    private static final String TAG = "SpotishitLyricSources";
    private static final long HIT_TTL = 6L * 60 * 60 * 1000;
    private static final long MISS_TTL = 2L * 60 * 1000;
    private static final long TOLERANCE = 2500;
    /** How long line-timed lyrics are held back for sources that may have word timing. */
    private static final long LINE_WAIT_MS = 1500;
    /** How long {@link #fetch} waits for the sources; those still running then are asked for with {@link #later}. */
    private static final long FIRST_WAIT_MS = 5000;
    /**
     * Recent lookups with every result found. Each entry holds the full lyrics of up to four
     * providers (several hundred JSON objects), and lyrics are saved to storage once chosen, so
     * only the last few tracks are kept: enough for a lookup in progress, the timing check that
     * follows it and short-lived misses. 96 entries grew to about 20 MB in a long session.
     */
    private static final Map<String, Cached> RESULTS = lru(8);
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
        final java.util.List<JSONObject> found;
        Cached(JSONObject data, long at, java.util.List<JSONObject> found) { this.data = data; this.at = at; this.found = found; }
    }

    private static <V> Map<String, V> lru(final int size) {
        return java.util.Collections.synchronizedMap(new LinkedHashMap<String, V>(16, 0.75f, true) {
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) { return size() > size; }
        });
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

    private static final Map<String, Lookup> INFLIGHT = new java.util.HashMap<String, Lookup>();
    private static final java.util.concurrent.ThreadPoolExecutor SOURCES = new java.util.concurrent.ThreadPoolExecutor(0, 16, 20, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<Runnable>(), runnable -> {
                Thread thread = new Thread(runnable, "SpotishitLyricSource");
                thread.setDaemon(true);
                return thread;
            });

    interface Original { JSONObject get() throws Exception; }

    static final class Lookup {
        final String id;
        final long started = System.currentTimeMillis();
        JSONObject best;
        int bestSource = Integer.MAX_VALUE;
        int pending = 4;
        /** Whether a source could not be reached, so an empty result does not say that there are no lyrics. */
        boolean unreachable;
        final java.util.List<JSONObject> found = new java.util.ArrayList<JSONObject>();
        Lookup(String id) { this.id = id; }

        synchronized void offer(int source, JSONObject found, long length) {
            if (found != null && fits(found, length)) this.found.add(found);
            if (found != null && fits(found, length)) {
                int ours = rank(found), theirs = rank(best);
                if (better(found, best) || ours > 0 && ours == theirs && exact(found) == exact(best) && source < bestSource) {
                    best = found;
                    bestSource = source;
                }
            }
            notifyAll();
        }

        synchronized void finish() {
            pending--;
            if (pending == 0) {
                synchronized (INFLIGHT) {
                    // A lookup that was forgotten meanwhile (see forget) leaves nothing behind.
                    if (INFLIGHT.get(id) == this) {
                        if (best != null || !unreachable) RESULTS.put(id, new Cached(best, started, new java.util.ArrayList<JSONObject>(found)));
                        INFLIGHT.remove(id);
                    }
                }
                if (best != null) note(false, "Public lyrics track=" + id + " source=" + best.optString("source") + " mode=" + best.optString("mode") + " exact=" + exact(best) + " ms=" + (System.currentTimeMillis() - started));
            }
            notifyAll();
        }

        /**
         * The best lyrics found once every source answered, exact word timing was found, line
         * timing was found and {@code lineMs} passed, or {@code waitMs} passed.
         */
        synchronized JSONObject await(long lineMs, long waitMs) throws Exception {
            long asked = System.nanoTime() / 1_000_000L;
            while (pending > 0 && !(rank(best) >= 300 && exact(best))) {
                long limit = rank(best) >= 200 ? Math.min(lineMs, waitMs) : waitMs;
                long remaining = asked + limit - System.nanoTime() / 1_000_000L;
                if (remaining <= 0) break;
                wait(remaining);
            }
            return best == null ? null : new JSONObject(best.toString());
        }
    }

    public static boolean exact(JSONObject data) {
        return data != null && data.optBoolean("exactMatch");
    }

    public static boolean better(JSONObject candidate, JSONObject current) {
        int rank = rank(candidate), existing = rank(current);
        return rank > existing || rank > 0 && rank == existing && exact(candidate) && !exact(current);
    }

    /**
     * Every result the last lookup of [id] found, as timing references for
     * {@link com.music.spotui.lyrics.LyricsTiming#verify}. They count as votes rather than as the
     * recording's own timing, because several of them can copy the same source. Empty when the
     * track was not looked up recently.
     */
    public static java.util.List<com.music.spotui.lyrics.LyricsTiming.Reference> references(String id) {
        java.util.List<com.music.spotui.lyrics.LyricsTiming.Reference> out = new java.util.ArrayList<>();
        Cached cached = id == null ? null : RESULTS.get(id);
        if (cached == null || cached.found == null) return out;
        for (JSONObject data : cached.found) {
            try {
                out.add(new com.music.spotui.lyrics.LyricsTiming.Reference(new JSONObject(data.toString()), data.optString("source"), false));
            } catch (Exception ignored) { }
        }
        return out;
    }

    public static JSONObject fetch(String id, String title, String artist, String album, long duration) throws Exception {
        if (id == null || !id.matches("[A-Za-z0-9]{22}")) return null;
        Cached cached = RESULTS.get(id);
        if (cached != null && System.currentTimeMillis() - cached.at < (cached.data == null ? MISS_TTL : HIT_TTL)) {
            return cached.data == null ? null : new JSONObject(cached.data.toString());
        }
        return start(id, new Meta(title, artist, album, duration)).await(LINE_WAIT_MS, FIRST_WAIT_MS);
    }

    /** Forgets what the sources answered, also to lookups still running, so every song is asked for anew. */
    static void forget() {
        synchronized (INFLIGHT) {
            INFLIGHT.clear();
            RESULTS.clear();
        }
    }

    /** Whether sources asked by {@link #fetch} for this track have not answered yet. */
    public static boolean asking(String id) {
        synchronized (INFLIGHT) { return INFLIGHT.containsKey(id); }
    }

    /** Waits up to {@code waitMs} for the sources still running for this track and returns the best lyrics found so far. */
    public static JSONObject later(String id, long waitMs) throws Exception {
        Lookup lookup;
        synchronized (INFLIGHT) { lookup = INFLIGHT.get(id); }
        if (lookup != null) return lookup.await(waitMs, waitMs);
        Cached cached = RESULTS.get(id);
        return cached == null || cached.data == null ? null : new JSONObject(cached.data.toString());
    }

    private static Lookup start(String id, Meta meta) {
        final Lookup lookup;
        synchronized (INFLIGHT) {
            Lookup existing = INFLIGHT.get(id);
            if (existing != null) return existing;
            lookup = new Lookup(id);
            INFLIGHT.put(id, lookup);
        }
        // Sources matched by name, length and artist, each of which the listener can switch off.
        final java.util.List<Integer> extras = new java.util.ArrayList<Integer>();
        for (int i = 0; i < LyricsMoreSources.IDS.length; i++) if (LyricsMoreSources.enabled(LyricsMoreSources.IDS[i])) extras.add(i);
        synchronized (lookup) { lookup.pending += extras.size(); }
        run(lookup, 1, meta.duration, () -> amll(id));
        run(lookup, 0, meta.duration, () -> {
            String[] identity = identity(id);
            long duration = meta.duration > 0 ? meta.duration : parseLong(identity[1]);
            run(lookup, 2, duration, () -> unison(id, identity[0]));
            run(lookup, 3, duration, () -> lrcMux(meta, identity[0], duration));
            Meta known = new Meta(meta.title, meta.artist, meta.album, duration);
            for (int extra : extras) run(lookup, 4 + extra, duration, () -> LyricsMoreSources.fetch(extra, known, identity[0]));
            JSONObject found = lrcRed(identity[0], duration);
            if (found == null && identity[0] == null) {
                found = lrcRed(lrcRedMatch(meta), duration);
                if (found != null) found.put("exactMatch", false);
            }
            return found;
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
        catch (Throwable failure) {
            if (failure instanceof IOException) synchronized (lookup) { lookup.unreachable = true; }
            note(true, "source " + source + " unavailable " + failure.getClass().getSimpleName());
        }
        finally {
            try { lookup.offer(source, found, Math.max(0, duration)); }
            finally { lookup.finish(); }
        }
    }

    static void note(boolean warn, String text) {
        try { if (warn) Log.w(TAG, text); else Log.i(TAG, text); } catch (Throwable ignored) { }
    }

    public static JSONObject lrclibSearch(String title, String artist, long duration) throws Exception {
        if (title.trim().isEmpty() || artist.trim().isEmpty() || duration <= 0) return null;
        String body = http.get("https://lrclib.net/api/search?track_name=" + encode(title) + "&artist_name=" + encode(primaryArtist(artist)));
        if (body == null) return null;
        JSONArray results = new JSONArray(body);
        JSONObject best = null;
        double bestGap = Double.MAX_VALUE;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null || !sameTitle(item.optString("trackName"), title) || !sameArtist(item.optString("artistName"), artist)) continue;
            if (!com.music.spotui.lyrics.LyricsMatch.sameVersion(item.optString("trackName"), title)) continue;
            double seconds = item.optDouble("duration", 0);
            double gap = Math.abs(seconds - duration / 1000.0);
            if (!com.music.spotui.lyrics.LyricsMatch.sameLength(Math.round(seconds * 1000), duration)) continue;
            boolean synced = !text(item, "syncedLyrics").isEmpty();
            boolean bestSynced = best != null && !text(best, "syncedLyrics").isEmpty();
            if (text(item, "plainLyrics").isEmpty() && !synced) continue;
            if (best == null || synced && !bestSynced || synced == bestSynced && gap < bestGap) { best = item; bestGap = gap; }
        }
        if (best == null) return null;
        String synced = text(best, "syncedLyrics");
        JSONObject data = TtmlLyrics.parseLrc(synced.isEmpty() ? text(best, "plainLyrics") : synced, "LRCLIB");
        if (data == null) return null;
        JSONArray lines = data.getJSONArray("lines");
        JSONObject last = lines.getJSONObject(lines.length() - 1);
        if (last.optLong("start") > duration) return null;
        if (last.optLong("end") > duration) last.put("end", duration);
        return data.put("refDurationMs", Math.round(best.optDouble("duration", 0) * 1000));
    }

    /**
     * Line-timed lyrics from LRCLIB for a recording of [durationMs], for example an upload that
     * is longer than the catalog version. Only an entry within two seconds of that length, with
     * the same title, artist and version words, is returned. Used to measure how far the catalog
     * lyrics must move to follow the recording that is playing.
     */
    public static JSONObject lrclibRecording(String title, String artist, String album, long durationMs) throws Exception {
        if (title == null || title.trim().isEmpty() || artist == null || artist.trim().isEmpty() || durationMs <= 0) return null;
        String address = "https://lrclib.net/api/get?track_name=" + encode(title) + "&artist_name=" + encode(primaryArtist(artist))
                + "&duration=" + Math.round(durationMs / 1000.0);
        JSONObject chosen = null;
        String body = http.get(address);
        if (body != null) {
            JSONObject found = new JSONObject(body);
            if (recordingEntry(found, title, artist, durationMs)) chosen = found;
        }
        if (chosen == null) {
            String listing = http.get("https://lrclib.net/api/search?track_name=" + encode(title) + "&artist_name=" + encode(primaryArtist(artist)));
            JSONArray results = listing == null ? null : new JSONArray(listing);
            double bestGap = Double.MAX_VALUE;
            for (int i = 0; results != null && i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (!recordingEntry(item, title, artist, durationMs)) continue;
                double gap = Math.abs(item.optDouble("duration", 0) * 1000 - durationMs);
                if (gap < bestGap) { chosen = item; bestGap = gap; }
            }
        }
        if (chosen == null) return null;
        JSONObject data = TtmlLyrics.parseLrc(text(chosen, "syncedLyrics"), "LRCLIB");
        return data == null ? null : data.put("refDurationMs", Math.round(chosen.optDouble("duration", 0) * 1000));
    }

    private static boolean recordingEntry(JSONObject item, String title, String artist, long durationMs) {
        if (item == null || text(item, "syncedLyrics").isEmpty()) return false;
        if (!sameTitle(item.optString("trackName"), title) || !sameArtist(item.optString("artistName"), artist)) return false;
        if (!com.music.spotui.lyrics.LyricsMatch.sameVersion(item.optString("trackName"), title)) return false;
        return Math.abs(item.optDouble("duration", 0) * 1000 - durationMs) <= 2000;
    }

    private static String text(JSONObject data, String key) {
        return data.isNull(key) ? "" : data.optString(key).trim();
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
        return label(TtmlLyrics.parse(ttml).data, model ? "lrc.red (AI sync)" : "lrc.red", true)
                .put("sourceUrl", "https://lrc.red/s/" + isrc)
                .put("credits", song.optJSONArray("songwriters"));
    }

    static String lrcRedMatch(Meta meta) throws Exception {
        if (meta.title.isEmpty() || meta.artist.isEmpty() || meta.duration <= 0) return null;
        String body = http.get("https://lrc.red/search.json?q=" + encode(meta.title + " " + primaryArtist(meta.artist)));
        return body == null ? null : lrcRedMatch(meta, new JSONObject(body).optJSONArray("hits"));
    }

    static String lrcRedMatch(Meta meta, JSONArray hits) {
        if (hits == null || meta.duration <= 0) return null;
        String best = null;
        boolean bestAlbum = false;
        double bestGap = TOLERANCE;
        for (int i = 0; i < hits.length(); i++) {
            JSONObject hit = hits.optJSONObject(i);
            if (hit == null) continue;
            String isrc = hit.optString("isrc");
            if (!isrc.matches("[A-Z0-9]{12}") || !sameTitle(hit.optString("title"), meta.title)
                    || !sameArtist(hit.optString("artist"), meta.artist)) continue;
            double gap = Math.abs(hit.optDouble("duration") * 1000 - meta.duration);
            if (!Double.isFinite(gap) || gap > TOLERANCE) continue;
            boolean album = sameTitle(hit.optString("album"), meta.album);
            if (best == null || album && !bestAlbum || album == bestAlbum && gap < bestGap) {
                best = isrc;
                bestAlbum = album;
                bestGap = gap;
            }
        }
        return best;
    }

    static JSONObject amll(String id) throws Exception {
        String body = http.get("https://raw.githubusercontent.com/amll-dev/amll-ttml-db/refs/heads/main/spotify-lyrics/" + id + ".ttml");
        if (body == null || !body.contains("<tt")) return null;
        TtmlLyrics.Parsed parsed = TtmlLyrics.parse(body);
        if (!parsed.spotifyIds.isEmpty() && !parsed.spotifyIds.contains(id)) return null;
        return label(parsed.data, "AMLL TTML DB", true);
    }

    static JSONObject unison(String id, String isrc) throws Exception {
        String query = isrc == null ? "spotify=" + id : "isrc=" + isrc;
        String body = http.get("https://unison.boidu.dev/lyrics?" + query);
        if (body == null) return null;
        JSONObject response = new JSONObject(body);
        JSONObject data = response.optJSONObject("data");
        if (!response.optBoolean("success") || data == null || !"isrc".equals(data.optString("matchedBy"))) return null;
        if (isrc != null && !isrc.equalsIgnoreCase(data.optString("isrc"))) return null;
        String video = data.optString("videoId"), lyrics = data.optString("lyrics");
        if (!video.matches("[A-Za-z0-9_-]{11}") || lyrics.isEmpty()) return null;
        JSONObject parsed = "ttml".equals(data.optString("format")) ? TtmlLyrics.parse(lyrics).data : TtmlLyrics.parseLrc(lyrics, "Unison");
        if (parsed == null) return null;
        parsed.put("sourceUrl", "https://unison.boidu.dev/song/" + video);
        JSONObject submitter = data.optJSONObject("submitter");
        if (submitter != null) {
            parsed.put("submitterName", submitter.optString("displayName"));
            String key = submitter.optString("keyId");
            if (key.matches("[a-f0-9]{64}")) parsed.put("submitterUrl", "https://unison.boidu.dev/curator/" + key);
        }
        return label(parsed, "Unison", true);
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
            if (!com.music.spotui.lyrics.LyricsMatch.sameVersion(track.optString("title"), meta.title)) return null;
            long theirs = Math.round(track.optDouble("duration", 0) * 1000);
            // A name match without a known length can be any version of the song.
            if (!com.music.spotui.lyrics.LyricsMatch.sameLength(theirs, duration)) return null;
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

    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern BRACKETED_FEATURE = Pattern.compile("[(\\[](?:feat|ft|with)\\.?\\s[^)\\]]*[)\\]]");
    private static final Pattern TRAILING_FEATURE = Pattern.compile("\\s-\\s(?:feat|ft)\\.?\\s.*$");
    private static final Pattern AND = Pattern.compile("\\band\\b");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    static String normalize(String value) {
        if (value == null) return "";
        String text = ACCENTS.matcher(Normalizer.normalize(value, Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);
        text = TRAILING_FEATURE.matcher(BRACKETED_FEATURE.matcher(text).replaceAll(" ")).replaceAll(" ");
        text = AND.matcher(text.replace('&', ' ')).replaceAll(" ");
        return NON_WORD.matcher(text).replaceAll(" ").trim();
    }

    static boolean sameTitle(String theirs, String ours) {
        String a = normalize(theirs), b = normalize(ours);
        return !a.isEmpty() && a.equals(b);
    }

    static boolean sameArtist(String theirs, String ours) {
        String candidate = normalize(theirs);
        if (!candidate.isEmpty() && candidate.equals(normalize(ours))) return true;
        for (String part : theirs.split(",\\s*|\\s+&\\s+|\\s+feat\\.?\\s+")) {
            if (!part.trim().isEmpty() && normalize(part).equals(normalize(primaryArtist(ours)))) return true;
        }
        return false;
    }

    private static String primaryArtist(String artist) {
        return artist.split(",", 2)[0].trim();
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }

    static String get(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        // Long enough for a slow connection or VPN; await() does not hold back lyrics for it.
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(15_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "Spotishit/2.0 (https://github.com/obeliskbots/spotishit; obelisk.bots@gmail.com)");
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
