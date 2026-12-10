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
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import com.music.spotui.lyrics.LyricsImport;
import com.music.spotui.lyrics.SpicyData;
import com.music.spotui.lyrics.TtmlLyrics;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Framework component for lyrics embed. */
public final class LyricsEmbed {
    private static final String TAG = "SpotishitLyrics";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Spotishit-lyrics-embed");
        thread.setDaemon(true);
        return thread;
    });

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
    static DownloadMetadata.Prepared prepare(Context context, Object song, File source, File fallback) {
        DownloadMetadata.Prepared tagged = DownloadMetadata.prepare(context, song, source, fallback);
        File withLyrics = attach(context, song, source, tagged.file, fallback, true);
        return withLyrics == tagged.file ? tagged : new DownloadMetadata.Prepared(withLyrics, tagged.status);
    }

    static Object call(Object target, String name) {
        try {
            Method method = target.getClass().getMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable error) {
            return null;
        }
    }

    static String text(Object target, String name) {
        Object value = target == null ? null : call(target, name);
        return value == null ? "" : String.valueOf(value);
    }

    static String trackId(Object song) {
        for (String name : new String[]{"getSpotifyTrackId", "getUrl", "getId"}) {
            String id = SpicyData.id(text(song, name));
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
            String saved = data.optString("trackId");
            if (!saved.isEmpty() && !saved.equals(id)) return null;
            return TtmlLyrics.usable(data) ? data : null;
        } catch (Throwable error) {
            return null;
        }
    }

    static Payload payload(Context context, Object song, String id, boolean network) {
        String title = text(song, "getTitle"), artist = text(song, "getSinger"), album = text(song, "getAlbum");
        long length = 0;
        try { length = Long.parseLong(text(song, "getDurationMs")); } catch (NumberFormatException ignored) { }
        try {
            String raw = LyricsImport.raw(context, id);
            if (raw != null) {
                JSONObject data = TtmlLyrics.parse(raw).data;
                return new Payload(TtmlLyrics.toLrc(data, title, artist, album, length), raw.trim() + "\n", data.optString("mode"), "Your TTML");
            }
        } catch (Throwable error) {
            Log.w(TAG, "imported TTML skipped " + error.getClass().getSimpleName());
        }
        JSONObject data = cached(context, id);
        if (data == null && network && Looper.myLooper() != Looper.getMainLooper()) {
            try { SpicyData.awaitDownload(context, song); } catch (Throwable ignored) { }
            data = cached(context, id);
        }
        if (data == null) return null;
        try {
            String ttml = TtmlLyrics.toTtml(data, id, title, artist, length);
            return new Payload(TtmlLyrics.toLrc(data, title, artist, album, length), ttml, data.optString("mode"), data.optString("source"));
        } catch (Throwable error) {
            Log.w(TAG, "lyrics conversion failed " + error.getClass().getSimpleName());
            return null;
        }
    }

    static File attach(Context context, Object song, File source, File prepared, File fallback, boolean network) {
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

    public static void backfill(Context context) {
        run(context.getApplicationContext(), null);
    }

    public static void refresh(final Context context, final String id) {
        final Context application = context.getApplicationContext();
        try { WORK.execute(() -> run(application, id)); } catch (Throwable ignored) { }
    }

    static List<Object[]> entries(Context context) {
        List<Object[]> result = new ArrayList<>();
        try {
            java.util.List<kotlin.Pair<com.music.spotui.data.entity.SongsModel, String>> entries =
                    com.music.spotui.data.preferences.DownloadCacheKt.getDownloadedEntries(context);
            for (kotlin.Pair<com.music.spotui.data.entity.SongsModel, String> entry : entries) {
                Object song = entry.getFirst();
                Object path = entry.getSecond();
                if (song != null && path != null) result.add(new Object[]{song, new File(String.valueOf(path))});
            }
        } catch (Throwable error) {
            Log.w(TAG, "saved music list unavailable " + error.getClass().getSimpleName());
        }
        return result;
    }

    static void run(Context context, String only) {
        int updated = 0, checked = 0;
        for (Object[] entry : entries(context)) {
            try {
                Object song = entry[0];
                File file = (File) entry[1];
                String id = trackId(song);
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
