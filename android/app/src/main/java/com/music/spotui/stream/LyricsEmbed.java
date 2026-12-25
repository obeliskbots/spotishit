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
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.lyrics.LyricsImport;
import com.music.spotui.lyrics.PlayingTrack;
import com.music.spotui.lyrics.SpicyData;
import com.music.spotui.lyrics.TtmlLyrics;
import com.music.spotui.threads.Workers;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import kotlin.Pair;
import org.json.JSONObject;

/** Framework component for lyrics embed. */
public final class LyricsEmbed {
    private static final String TAG = "SpotishitLyrics";
    private static final ExecutorService WORK = Workers.single("Spotishit-lyrics-embed");

    /** True on a thread that is re-saving files with new lyrics, so those saves queue no further lookups. */
    private static final ThreadLocal<Boolean> REFRESHING = new ThreadLocal<>();

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long CLOSED_CHECK_MS = 30_000L;

    /** The tracks whose saved file is updated once no player has it open; see {@link #whenClosed}. */
    private static final Set<String> WAITING = ConcurrentHashMap.newKeySet();

    private LyricsEmbed() { }

    static final class Payload {
        final String lyrics, ttml, mode, source;
        Payload(String lyrics, String ttml, String mode, String source) { this.lyrics = lyrics; this.ttml = ttml; this.mode = mode; this.source = source; }
    }

    /**
     * Writes the tags and then the lyrics for one file. The tag status comes from
     * {@link DownloadMetadata#prepare}; adding lyrics keeps it, because the lyrics step changes
     * only the content, not whether the tags were written.
     */
    static DownloadMetadata.Prepared prepare(Context context, SongsModel song, File source, File fallback) {
        return prepare(context, song, source, fallback, true);
    }

    /**
     * As {@link #prepare(Context, SongsModel, File, File)}. With {@code network} false only lyrics
     * already stored on the phone are written, so a save never waits for a lyrics lookup; the
     * caller then queues {@link #later} to look the lyrics up and add them to the saved file.
     */
    static DownloadMetadata.Prepared prepare(Context context, SongsModel song, File source, File fallback, boolean network) {
        DownloadMetadata.Prepared tagged = DownloadMetadata.prepare(context, song, source, fallback);
        File withLyrics = attach(context, song, source, tagged.file, fallback, network);
        return withLyrics == tagged.file ? tagged : new DownloadMetadata.Prepared(withLyrics, tagged.status);
    }

    /**
     * Looks up the lyrics of a song that was just saved, on the lyrics thread, and writes them
     * into the saved file when they differ from what it holds. Saves made by that rewrite queue
     * nothing further.
     */
    static void later(Context context, SongsModel song) {
        if (Boolean.TRUE.equals(REFRESHING.get())) return;
        final String id = trackId(song);
        if (id.isEmpty()) return;
        final Context application = context.getApplicationContext();
        try {
            WORK.execute(() -> {
                try { SpicyData.awaitDownload(application, song); } catch (Throwable ignored) { }
                run(application, id);
            });
        } catch (Throwable ignored) { }
    }

    /** Writes the song's lyrics into {@code file} once no player has it open. */
    static void whenClosed(Context context, SongsModel song, File file) {
        String id = trackId(song);
        if (id.isEmpty() || !WAITING.add(id)) return;
        Log.i(TAG, "saved lyrics wait until the file is closed track=" + id);
        checkClosed(context.getApplicationContext(), id, file.getPath());
    }

    private static void checkClosed(Context context, String id, String path) {
        MAIN.postDelayed(() -> {
            if (SongPlayer.isReadingFile(path)) {
                checkClosed(context, id, path);
                return;
            }
            WAITING.remove(id);
            refresh(context, id);
        }, CLOSED_CHECK_MS);
    }

    static String trackId(SongsModel song) {
        for (String value : new String[]{song.getSpotifyTrackId(), song.getUrl(), String.valueOf(song.getId())}) {
            String id = PlayingTrack.id(value);
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    private static long duration(File file) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(file.getAbsolutePath());
            String value = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return value == null ? -1 : Long.parseLong(value);
        } catch (Throwable error) {
            return -1;
        } finally {
            try { reader.release(); } catch (Throwable ignored) { }
        }
    }

    static String extension(File file, File fallback) {
        String value = file == null ? null : MusicFolder.extension(file);
        if (value == null && fallback != null) value = MusicFolder.extension(fallback);
        return value;
    }

    static JSONObject cached(Context context, String id) {
        try {
            File file = new File(new File(context.getFilesDir(), "spicy-lyrics"), id + ".json");
            if (!file.isFile()) return null;
            JSONObject data = new JSONObject(new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8));
            if (data.optBoolean("catalog")) return null;
            String saved = data.optString("trackId");
            if (!saved.isEmpty() && !saved.equals(id)) return null;
            return TtmlLyrics.usable(data) ? data : null;
        } catch (Throwable error) {
            return null;
        }
    }

    static Payload payload(Context context, SongsModel song, String id, boolean network) {
        String title = song.getTitle(), artist = song.getSinger(), album = song.getAlbum();
        long length = song.getDurationMs();
        try {
            String raw = LyricsImport.raw(context, id);
            if (raw != null) {
                JSONObject data = TtmlLyrics.parse(raw).data;
                return new Payload(TtmlLyrics.toLrc(data, title, artist, album, length), raw.trim() + "\n", data.optString("mode"), "Your TTML");
            }
        } catch (Throwable error) {
            Log.w(TAG, "imported TTML skipped " + error.getClass().getSimpleName());
        }
        // The lookup decides whether the saved lyrics can be used as they are. It answers at once
        // from complete saved lyrics, and looks up again lyrics that are missing, due, or were
        // found while a lyrics extension was left out, so that extension is asked before the
        // lyrics are written into the file.
        if (network && Looper.myLooper() != Looper.getMainLooper()) {
            try { SpicyData.awaitDownload(context, song); } catch (Throwable ignored) { }
        }
        JSONObject data = cached(context, id);
        if (data == null) return null;
        try {
            String ttml = TtmlLyrics.toTtml(data, id, title, artist, length);
            return new Payload(TtmlLyrics.toLrc(data, title, artist, album, length), ttml, data.optString("mode"), data.optString("source"));
        } catch (Throwable error) {
            Log.w(TAG, "lyrics conversion failed " + error.getClass().getSimpleName());
            return null;
        }
    }

    static File attach(Context context, SongsModel song, File source, File prepared, File fallback, boolean network) {
        File output = null;
        try {
            if (prepared == null || !prepared.isFile()) return prepared;
            String id = trackId(song);
            if (id.isEmpty()) return prepared;
            String extension = extension(prepared, fallback);
            if (!AudioLyricsTags.supported(extension)) return prepared;
            String skip = AudioLyricsTags.skipReason(prepared, extension);
            if (skip != null) {
                Log.i(TAG, "lyrics skipped track=" + id + " format=" + extension + " reason=" + skip);
                return prepared;
            }
            Payload payload = payload(context, song, id, network);
            if (payload == null) return prepared;
            String[] existing = AudioLyricsTags.read(prepared, extension);
            if (payload.ttml.equals(existing[1]) && payload.lyrics.equals(existing[0])) return prepared;
            long before = duration(prepared);
            output = File.createTempFile("spotishit-lyrics-", extension, context.getCacheDir());
            AudioLyricsTags.write(prepared, output, extension, payload.lyrics, payload.ttml);
            String[] written = AudioLyricsTags.read(output, extension);
            long after = duration(output);
            if (!payload.ttml.equals(written[1]) || !payload.lyrics.equals(written[0])) throw new IllegalStateException("Lyrics did not read back");
            if (before > 0 && (after <= 0 || Math.abs(before - after) > 1500)) throw new IllegalStateException("Audio changed while adding lyrics");
            if (prepared != source) prepared.delete();
            Log.i(TAG, "embedded lyrics track=" + id + " format=" + extension + " mode=" + payload.mode + " source=" + payload.source + " ttmlChars=" + payload.ttml.length());
            return output;
        } catch (Throwable error) {
            if (output != null) output.delete();
            Log.w(TAG, "lyrics not embedded; audio kept " + error.getClass().getSimpleName() + ": " + error.getMessage());
            return prepared;
        }
    }

    public static void refresh(final Context context, final String id) {
        final Context application = context.getApplicationContext();
        try { WORK.execute(() -> run(application, id)); } catch (Throwable ignored) { }
    }

    static void run(Context context, String only) {
        Boolean outer = REFRESHING.get();
        REFRESHING.set(Boolean.TRUE);
        try {
            runChecked(context, only);
        } finally {
            REFRESHING.set(outer);
        }
    }

    private static void runChecked(Context context, String only) {
        int updated = 0, checked = 0;
        for (Pair<SongsModel, String> entry : DownloadMetadata.savedEntries(context)) {
            try {
                SongsModel song = entry.getFirst();
                String id = trackId(song);
                if (DownloadFolder.isDocument(entry.getSecond())) {
                    if (id.equals(only) && DownloadFolder.updateLyrics(context, song, entry.getSecond())) updated++;
                    continue;
                }
                File file = new File(entry.getSecond());
                if (id.isEmpty() || only != null && !only.equals(id) || !file.isFile()) continue;
                String extension = extension(file, null);
                if (!AudioLyricsTags.supported(extension)) continue;
                Payload payload = payload(context, song, id, false);
                if (payload == null) continue;
                checked++;
                String[] existing = AudioLyricsTags.read(file, extension);
                if (payload.ttml.equals(existing[1]) && payload.lyrics.equals(existing[0])) continue;
                File saved = MusicFolder.commit(context, song, file, null);
                if (saved != null) updated++;
            } catch (Throwable error) {
                Log.w(TAG, "saved lyrics refresh skipped " + error.getClass().getSimpleName());
            }
        }
        if (checked > 0) Log.i(TAG, "saved music lyrics checked=" + checked + " updated=" + updated + (only == null ? "" : " track=" + only));
    }
}
