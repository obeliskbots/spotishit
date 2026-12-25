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
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.Log;
import com.music.spotui.local.LocalLibraryStore;
import com.music.spotui.local.PlaylistFiles;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.LyricsProviders;
import com.music.spotui.stream.PluginLyricsBridge;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The work of one {@link LyricsLookup}: the saved file and local lyrics first (shown at once), then
 * the sources in order while the lyrics found so far can be improved. The fields hold the best
 * lyrics so far, so they are answered also when a later step fails.
 */
final class LyricsSearch {
    /** How long a song without any lyrics is not looked up again. */
    private static final long MISS_MS = 60_000L;

    /**
     * How long the public sources may take before the extensions and the later sources are asked.
     */
    private static final long SOURCES_WAIT_MS = 5000L;

    /** How long a lookup waits altogether for public sources on a slow connection. */
    private static final long SOURCES_LATE_MS = 20_000L;

    /** When a lookup that found nothing started: on the clock of Try again, and since boot. */
    private record Miss(long startedAt, long elapsed) {}

    /** When songs without any lyrics were last looked up. Guarded by itself. */
    private static final Map<String, Miss> MISSES = new HashMap<String, Miss>();

    /** Whether the file left by an earlier build (extension lyrics misses) has been removed. */
    private static volatile boolean oldMissesRemoved;

    /**
     * Marks on the {@link SpicyCatalog#quality} scale: a time for each line, and for each word.
     */
    private static final int LINE_TIMES = 200;

    private static final int WORD_TIMES = 300;

    private final LyricsLookup lookup;
    private final LyricsLookup.Request request;
    private final Context context;
    private final String key;
    private final String spotifyId;

    /** The lyrics that were in memory when the lookup started. */
    private final JSONObject memory;

    private JSONObject data;

    /** Whether {@link #data} was saved or lies on the phone, and whether it changed. */
    private boolean cached;

    private boolean updated;

    /** Whether a lyrics extension was left out. */
    private boolean omitted;

    private String status = "";

    /** When the public sources were asked. */
    private long askedAt;

    LyricsSearch(LyricsLookup lookup) {
        this.lookup = lookup;
        request = lookup.request;
        context = request.context;
        key = request.key;
        spotifyId = request.spotifyId;
        memory = SpicyData.remembered(key);
        data = memory;
        cached = data != null;
    }

    void run() {
        try {
            removeOldMisses(context);
            AtomicFile file = file();
            if (data == null) readSaved(file);
            JSONObject before = data;
            readLocal();
            if (data != null && data != memory) showSaved();
            boolean online = SpicyData.sources.online(context);
            long now = SpicyData.stamp();
            if (online) {
                askSources(now);
            } else if (data == null) {
                status = Lang.t("Check your connection, then try again.");
            }
            if (data != null && online) correctAndRomanize(now);
            store(file, before, now);
        } catch (Throwable error) {
            status = Lang.t("Lyrics source unavailable");
            SpicyData.warn("Load failed", error);
        }
        answer();
    }

    private void answer() {
        // An answer without lyrics is incomplete when this lookup left an extension out.
        boolean partial = data != null ? SpicyData.incomplete(data) : omitted;
        // Those that saw a saved copy are answered only when it changed.
        boolean changed = updated || data == null || !status.isEmpty() || partial;
        List<SpicyData.Callback> waiters = LyricsLookup.finish(lookup, changed);
        if (data == null && status.isEmpty()) {
            status = Lang.t("No lyrics for this song yet");
        }
        for (SpicyData.Callback waiter : waiters) {
            SpicyData.deliver(waiter, data, status, cached, partial);
        }
    }

    private int quality() {
        return SpicyCatalog.quality(data);
    }

    private void use(JSONObject found) {
        data = found;
        cached = false;
        updated = true;
    }

    private void useIfBetter(JSONObject found) {
        if (LyricsProviders.better(found, data)) use(found);
    }

    private AtomicFile file() throws IOException {
        File directory = new File(context.getFilesDir(), "spicy-lyrics");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Storage unavailable");
        }
        return new AtomicFile(new File(directory, key + ".json"));
    }

    private void readSaved(AtomicFile file) {
        try {
            JSONObject saved =
                    new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            dropOriginal(saved);
            if (SpicyCatalog.expired(saved, System.currentTimeMillis())) {
                file.delete();
                return;
            }
            int schema = saved.optInt("schema");
            String track = saved.optString("trackId");
            // Without a connection nothing can take the place of the saved lyrics.
            if (!SpicyData.sources.allowed(saved) && SpicyData.sources.online(context)) return;
            if (schema >= 1
                    && schema <= 2
                    && key.equals(saved.optString("key"))
                    && SpicyCatalog.quality(saved) > 0
                    && (track.isEmpty() || track.equals(spotifyId))) {
                data = saved;
                cached = true;
            }
        } catch (Throwable ignored) {
            // There is no file yet, or it cannot be read; the sources are asked then.
        }
    }

    /**
     * Files of earlier versions hold the source's whole answer. Only who made the lyrics is
     * kept of it.
     */
    private static void dropOriginal(JSONObject saved) throws Exception {
        JSONObject original = saved.optJSONObject("original");
        if (original == null) return;
        JSONObject body = original.optJSONObject("Body");
        if (body != null && saved.optJSONObject("attribution") == null) {
            boolean uploaded = body.has("TTMLUploadMetadata");
            saved.put(
                    "attribution",
                    body.opt(uploaded ? "TTMLUploadMetadata" : "UploadAttribution"));
        }
        saved.remove("original");
    }

    /**
     * Takes lyrics from the app's own collection or from a file beside the song when they are
     * better.
     */
    private void readLocal() throws Exception {
        JSONObject local = SpicyCatalog.local(context, spotifyId);
        // Lyrics beside the listener's own file go before equally good ones saved earlier,
        // also when the file was added or corrected after those were saved.
        boolean beside = false;
        if (local == null) {
            String ownCopy = PlaylistFiles.address(context, request.songUrl);
            String lrc = LocalLibraryStore.readSiblingLrc(
                    ownCopy != null ? ownCopy : request.songUrl);
            if (lrc != null && !lrc.trim().isEmpty()) {
                local = TtmlLyrics.parseLrc(lrc, "Local LRC", LyricsText.offsetMs(lrc));
                beside = local != null && !SpicyCatalog.sameLines(local, data);
            }
        }
        if (local == null || SpicyCatalog.quality(local) < quality()) return;
        if (SpicyCatalog.quality(local) == quality()
                && !beside
                && data.optInt("providerVersion") >= SpicyCatalog.LOOKUP_VERSION) {
            return;
        }
        data = local;
        cached = true;
        updated = true;
        Log.i(
                SpicyData.LOG_TAG,
                "Imported desktop sync " + key + " mode=" + data.optString("mode"));
    }

    /**
     * Shows the saved copy at once. Only a complete copy counts as an answer; a callback that
     * saw an incomplete one still gets the lookup's own answer.
     */
    private void showSaved() throws Exception {
        JSONObject preview = new JSONObject(data.toString());
        SpicyData.MEMORY.put(key, preview);
        boolean complete = !SpicyData.incomplete(preview);
        List<SpicyData.Callback> waiters;
        synchronized (LyricsLookup.PENDING) {
            waiters = unanswered();
            if (complete) lookup.answered.addAll(waiters);
        }
        for (SpicyData.Callback waiter : waiters) SpicyData.preview(waiter, preview);
    }

    /** The callbacks that have no complete lyrics yet. Holds {@link LyricsLookup#PENDING}. */
    private List<SpicyData.Callback> unanswered() {
        List<SpicyData.Callback> unanswered = new ArrayList<>();
        for (SpicyData.Callback waiter : lookup.waiters) {
            if (!lookup.answered.contains(waiter)) unanswered.add(waiter);
        }
        return unanswered;
    }

    private void askSources(long now) throws Exception {
        // Lyrics found while an extension was left out are looked up once more in front, or
        // for a saved file; the marker itself decides how good lyrics must be to skip them.
        boolean marked = SpicyData.incomplete(data);
        boolean saving;
        synchronized (LyricsLookup.PENDING) {
            saving = lookup.saving;
        }
        boolean due = SpicyCatalog.needsLookup(data, now, SpicyData.retriedAt())
                || SpicyData.extensionsLeftOut(data, saving);
        if (!due || missedLately()) return;

        askedAt = SystemClock.elapsedRealtime();
        long catalogRetryAt = askCatalog(now);
        askPublicSources();
        // The extensions are asked when the lyrics found so far have no line timing, or, for
        // lyrics found while one was left out, no word timing.
        askExtensions(marked ? WORD_TIMES : LINE_TIMES);
        askSpotify();
        askLrclib();
        awaitLateSources();
        if (data != null) {
            long lookupAfter =
                    catalogRetryAt == 0 ? SpicyCatalog.lookupAfter(data, now) : catalogRetryAt;
            data.put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
                    .put("lookupAt", now)
                    .put("lookupAfter", lookupAfter);
            mark(marked);
        } else if (!omitted) {
            // A lookup that left an extension out does not hold the track back afterwards.
            rememberMiss();
        }
    }

    /**
     * Whether the song had no lyrics a moment ago, in a lookup that started after Try again.
     */
    private boolean missedLately() {
        Miss miss;
        synchronized (MISSES) {
            miss = MISSES.get(key);
        }
        return miss != null
                && SystemClock.elapsedRealtime() - miss.elapsed <= MISS_MS
                && miss.startedAt >= SpicyData.retriedAt();
    }

    /**
     * Notes the lookup's start, the time that Try again is compared with in {@link
     * LyricsLookup#join}.
     */
    private void rememberMiss() {
        Miss miss;
        synchronized (LyricsLookup.PENDING) {
            miss = new Miss(lookup.startedAt, lookup.startedElapsed);
        }
        synchronized (MISSES) {
            if (MISSES.size() >= 128) MISSES.clear();
            MISSES.put(key, miss);
        }
    }

    /**
     * Notes in the lyrics that an extension was left out. The note is removed once word timing
     * won or every extension was asked.
     */
    private void mark(boolean marked) throws Exception {
        if (omitted) {
            if (!marked) updated = true;
            data.put("pluginPending", true);
        } else if (data.remove("pluginPending") != null) {
            updated = true;
        }
    }

    /**
     * Asks the Spicy Lyrics catalog. Returns when it may be asked again after a failure, or 0.
     */
    private long askCatalog(long now) {
        String clientKey = spotifyId.isEmpty() ? "" : SpicyData.sources.clientKey(context);
        if (clientKey.isEmpty()) return 0;
        long retryAt = SpicyCatalog.retryAt();
        if (now < retryAt) return retryAt;
        try {
            JSONObject found = SpicyData.sources.catalog(spotifyId, clientKey);
            if (found != null && SpicyCatalog.quality(found) >= quality()) use(found);
            return 0;
        } catch (Exception error) {
            status = error instanceof SpicyCatalog.HttpError
                    ? error.getMessage()
                    : "Spicy Lyrics lookup failed: " + error.getClass().getSimpleName();
            Log.w(SpicyData.LOG_TAG, status);
            return System.currentTimeMillis() + SpicyCatalog.RETRY_DELAY_MS;
        }
    }

    private void askPublicSources() {
        if (spotifyId.isEmpty() || quality() >= WORD_TIMES) return;
        try {
            askedAt = SystemClock.elapsedRealtime();
            useIfBetter(
                    SpicyData.sources.providers(
                            spotifyId, request.title, request.artist, request.album,
                            request.lookupDuration));
            awaitSources(askedAt + SOURCES_WAIT_MS, false);
        } catch (Exception error) {
            SpicyData.warn("Public lyrics lookup failed", error);
        }
    }

    private void awaitLateSources() {
        if (spotifyId.isEmpty() || quality() >= WORD_TIMES) return;
        try {
            awaitSources(askedAt + SOURCES_LATE_MS, true);
        } catch (Exception error) {
            SpicyData.warn("Late lyrics failed", error);
        }
    }

    /**
     * Waits until {@code until} for public sources that have not answered yet and takes the
     * best lyrics. Line-timed lyrics found so far are shown meanwhile. A {@code late} wait ends
     * early for another song's lookup and with any word timing.
     */
    private void awaitSources(long until, boolean late) throws Exception {
        JSONObject best = data;
        JSONObject shown = null;
        while (SpicyData.sources.asking(spotifyId)
                && (SpicyCatalog.quality(best) < WORD_TIMES
                        || !late && !LyricsProviders.exact(best))) {
            long left = until - SystemClock.elapsedRealtime();
            if (left <= 0 || late && !SpicyData.WORK.getQueue().isEmpty()) break;
            if (shown != best && SpicyCatalog.quality(best) >= LINE_TIMES) {
                shown = best;
                showEarly(best);
            }
            JSONObject found = SpicyData.sources.later(spotifyId, Math.min(left, 500L));
            if (LyricsProviders.better(found, best)) best = found;
        }
        if (best != data) use(best);
    }

    /** Shows lyrics marked as incomplete, because this lookup's own answer follows. */
    private void showEarly(JSONObject best) throws Exception {
        JSONObject early = new JSONObject(best.toString());
        List<SpicyData.Callback> waiters;
        synchronized (LyricsLookup.PENDING) {
            waiters = unanswered();
        }
        for (SpicyData.Callback waiter : waiters) {
            SpicyData.MAIN.post(() -> waiter.preview(early, true));
        }
    }

    /**
     * Asks the enabled lyrics providers when the lyrics found so far are below {@code limit} on
     * the {@link SpicyCatalog#quality} scale. While the app is not in front an extension is
     * asked only if its process is already running: the widget and the lock screen ask for
     * lyrics after every track change, and starting an extension's process for them costs about
     * 15 to 20 MB for a minute. A lookup for a saved file ({@link LyricsLookup#saving}) may start
     * them. The app's state is read here, when the extensions are about to be asked. An
     * extension left out this way makes the answer incomplete (see {@link SpicyData#incomplete}).
     */
    private void askExtensions(int limit) {
        if (quality() >= limit || !SpicyData.sources.hasExtensions()) return;
        List<String> leftOut = Collections.synchronizedList(new ArrayList<>());
        try {
            // Decided under the lock, so a request that may start extensions either reaches
            // this lookup before the decision or waits for the next one (see join()).
            boolean start;
            synchronized (LyricsLookup.PENDING) {
                start = SpicyData.sources.front() || lookup.saving;
                lookup.withoutStarting = !start;
            }
            useIfBetter(
                    SpicyData.sources.extensions(
                            spotifyId, request.title, request.artist, request.album,
                            request.lookupDuration, start, leftOut));
        } catch (Exception error) {
            SpicyData.warn("Plugin lyrics lookup failed", error);
        }
        omitted = !leftOut.isEmpty();
        if (omitted) {
            Log.i(SpicyData.LOG_TAG, "Lyrics extensions left out of a background lookup " + key);
        }
    }

    private void askSpotify() {
        if (spotifyId.isEmpty() || quality() >= WORD_TIMES) return;
        if (quality() >= LINE_TIMES && LyricsProviders.exact(data)) return;
        try {
            useIfBetter(SpicyData.sources.spotify(context, spotifyId));
        } catch (Exception error) {
            SpicyData.warn("Spotify lookup failed", error);
        }
    }

    private void askLrclib() {
        if (quality() >= LINE_TIMES) return;
        try {
            JSONObject found = SpicyData.sources.lrclib(
                    request.title, request.artist, request.album, request.lookupDuration);
            if (found != null && (data == null || LyricsProviders.better(found, data))) {
                use(found);
            }
        } catch (Exception error) {
            SpicyData.warn("LRCLIB lookup failed", error);
        }
    }

    private void correctAndRomanize(long now) throws Exception {
        if (!spotifyId.isEmpty() && LyricsTimingCheck.due(data, now)) {
            JSONObject corrected =
                    LyricsTimingCheck.check(context, spotifyId, data, now);
            if (corrected != null) {
                data = corrected;
                updated = true;
            }
        }
        JSONObject romanized = PluginLyricsBridge.romanize(
                data, spotifyId, request.title, request.artist, request.album,
                request.lookupDuration);
        if (romanized != null) {
            data = romanized;
            updated = true;
        }
    }

    private void store(AtomicFile file, JSONObject before, long now) throws Exception {
        if (data == null || quality() <= 0) {
            data = null;
            return;
        }
        data.put("schema", 2)
                .put("key", key)
                .put("trackId", spotifyId)
                .put("title", request.title)
                .put("artist", request.artist)
                .put("album", request.album);
        if (updated || !data.has("savedAt")) data.put("savedAt", now);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(data.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (Throwable error) {
            if (output != null) file.failWrite(output);
            data.put("unsaved", true);
            status = "Lyrics loaded · couldn’t save offline";
        }
        data = new JSONObject(data.toString());
        SpicyData.MEMORY.put(key, data);
        Log.i(SpicyData.LOG_TAG, "Ready " + key + " " + summary(data));
        if (LyricsProviders.better(data, before)) {
            SpicyData.sources.surfaces(context, spotifyId, request.title, request.artist);
        }
    }

    /** Removes once the per-extension lyrics misses that an earlier build kept in a file. */
    private static void removeOldMisses(Context context) {
        if (oldMissesRemoved) return;
        oldMissesRemoved = true;
        File directory = new File(context.getFilesDir(), "spicy-lyrics");
        new File(directory, "plugin-misses.tsv").delete();
        new File(directory, "plugin-misses.tsv.bak").delete();
    }

    /** What {@code data} consists of, for the log. */
    private static String summary(JSONObject data) {
        int words = 0;
        int backing = 0;
        int opposing = 0;
        JSONArray lines = data.optJSONArray("lines");
        if (lines != null) {
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.optJSONObject(i);
                if (line == null) continue;
                JSONArray timed = line.optJSONArray("words");
                words += timed == null ? 0 : timed.length();
                opposing += line.optBoolean("opposite") ? 1 : 0;
                JSONArray backgrounds = line.optJSONArray("background");
                backing += backgrounds == null ? 0 : backgrounds.length();
                if (backgrounds != null) {
                    for (int b = 0; b < backgrounds.length(); b++) {
                        JSONObject background = backgrounds.optJSONObject(b);
                        JSONArray backgroundWords =
                                background == null ? null : background.optJSONArray("words");
                        words += backgroundWords == null ? 0 : backgroundWords.length();
                    }
                }
            }
        }
        return "mode="
                + data.optString("mode")
                + " source="
                + data.optString("source")
                + " leads="
                + (lines == null ? 0 : lines.length())
                + " backing="
                + backing
                + " opposing="
                + opposing
                + " syllables="
                + words;
    }

    /** Forgets which songs had no lyrics, for Try again. */
    static void forgetMisses() {
        synchronized (MISSES) {
            MISSES.clear();
        }
    }
}
