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

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import com.music.spotui.stream.LyricsEmbed;
import com.music.spotui.stream.LyricsProviders;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Framework component for lyrics import. */
public final class LyricsImport {
    private static final String TAG = "SpotishitTtml";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Spotishit-ttml-import");
        thread.setDaemon(true);
        return thread;
    });
    private static final Object CACHE_LOCK = new Object();
    private static String cachedKey = "";
    private static JSONObject cachedData;
    private static volatile String message = "";
    private static volatile String messageTrack = "";
    private static volatile boolean busy;

    private LyricsImport() { }

    private static boolean valid(String id) {
        return id != null && id.matches("[A-Za-z0-9]{22}");
    }

    public static File file(Context context, String id) {
        return valid(id) ? new File(new File(context.getFilesDir(), "lyrics-import"), id + ".ttml") : null;
    }

    public static String raw(Context context, String id) {
        File file = file(context, id);
        if (file == null || !file.isFile()) return null;
        try { return new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8); }
        catch (Throwable error) { return null; }
    }

    public static JSONObject parsed(Context context, String id) {
        File file = file(context, id);
        if (file == null || !file.isFile()) return null;
        String key = id + ":" + file.length() + ":" + file.lastModified();
        synchronized (CACHE_LOCK) {
            if (key.equals(cachedKey) && cachedData != null) return copy(cachedData);
        }
        try {
            JSONObject data = TtmlLyrics.parse(raw(context, id)).data;
            data.put("trackId", id).put("imported", true);
            synchronized (CACHE_LOCK) { cachedKey = key; cachedData = data; }
            return copy(data);
        } catch (Throwable error) {
            Log.w(TAG, "imported TTML unreadable " + error.getClass().getSimpleName());
            return null;
        }
    }

    private static JSONObject copy(JSONObject data) {
        try { return new JSONObject(data.toString()); } catch (Throwable error) { return data; }
    }

    public static boolean begin(Context context, String track, String title, String artist, String album, long duration, final SpicyData.Callback callback) {
        try {
            String id = SpicyData.id(track);
            if (id.isEmpty()) return false;
            LyricsProviders.remember(id, title, artist, album, duration);
            final JSONObject data = parsed(context.getApplicationContext(), id);
            if (data == null) {
                LyricsProviders.refreshStale(context.getApplicationContext(), id);
                if (callback != null) {
                    final Context app = context.getApplicationContext();
                    WORK.execute(() -> LyricsProviders.prewarm(app, id));
                }
                return false;
            }
            if (callback != null) MAIN.post(() -> callback.done(data, "", true));
            return true;
        } catch (Throwable error) {
            Log.w(TAG, "imported lyric lookup skipped " + error.getClass().getSimpleName());
            return false;
        }
    }

    public static TtmlLyrics.Parsed verify(String id, long duration, String xml) throws IOException {
        return TtmlLyrics.verify(id, duration, xml);
    }

    private static SpicyLyrics view(Object bridge) {
        return ((SpicyLyrics.Bridge) bridge).owner();
    }

    private static Activity activity(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) return (Activity) current;
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static void status(String id, String text) {
        messageTrack = id == null ? "" : id;
        message = text;
    }

    private static void reload(Object bridge) {
        try {
            SpicyData.retry();
            ((SpicyLyrics.Bridge) bridge).action("retry", 0d);
        } catch (Throwable error) {
            Log.w(TAG, "lyrics reload failed " + error.getClass().getSimpleName());
        }
    }

    public static String status(Object bridge) {
        try {
            SpicyLyrics view = view(bridge);
            String id = view.track(), title = view.title();
            Context context = view.getContext();
            boolean imported = valid(id) && file(context, id).isFile();
            String text = id.equals(messageTrack) && !message.isEmpty() ? message
                    : !valid(id) ? "Play a Spotify track to import its TTML."
                    : imported ? "Using your TTML for " + title + ". It's also saved inside downloads of this track."
                    : "Import a .ttml file for " + title + ". It has to match this exact track.";
            return new JSONObject().put("track", id).put("title", title).put("imported", imported).put("busy", busy).put("message", text).toString();
        } catch (Throwable error) {
            return "{\"imported\":false,\"busy\":false,\"message\":\"Lyrics import is unavailable.\"}";
        }
    }

    public static void pick(final Object bridge) {
        MAIN.post(() -> {
            String id = "";
            try {
                SpicyLyrics view = view(bridge);
                id = view.track();
                final String track = id, title = view.title(), artist = view.artist();
                if (!valid(track)) { status(track, "Play a Spotify track first, then import its TTML."); return; }
                final long duration = SpicyData.displayedDuration(title, artist);
                final Activity activity = activity(view.getContext());
                if (!(activity instanceof ComponentActivity)) { status(track, "Open the lyrics screen from Spotishit to import a file."); return; }
                @SuppressWarnings("unchecked")
                final ActivityResultLauncher<String[]>[] launcher = new ActivityResultLauncher[1];
                launcher[0] = ((ComponentActivity) activity).getActivityResultRegistry().register(
                        "spotishit-ttml-" + System.nanoTime(),
                        new ActivityResultContracts.OpenDocument(),
                        uri -> {
                            try { if (launcher[0] != null) launcher[0].unregister(); } catch (Throwable ignored) { }
                            received(activity.getApplicationContext(), bridge, track, title, duration, uri);
                        });
                launcher[0].launch(new String[]{"*/*"});
                status(track, "Choose a .ttml file…");
            } catch (Throwable error) {
                Log.w(TAG, "file picker unavailable " + error.getClass().getSimpleName());
                status(id, "Couldn't open the file picker.");
            }
        });
    }

    private static String decode(byte[] bytes) {
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void received(final Context context, final Object bridge, final String id, final String title, final long duration, final Object result) {
        if (!(result instanceof Uri)) { status(id, "Import cancelled."); return; }
        busy = true;
        status(id, "Checking your TTML…");
        WORK.execute(() -> {
            try {
                byte[] bytes;
                try (InputStream input = context.getContentResolver().openInputStream((Uri) result); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    if (input == null) throw new IOException("Couldn't open that file.");
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (output.size() + count > TtmlLyrics.MAX_CHARS) throw new IOException("That file is too large to be lyrics.");
                        output.write(buffer, 0, count);
                    }
                    bytes = output.toByteArray();
                }
                String xml = decode(bytes);
                TtmlLyrics.Parsed parsed = verify(id, duration, xml);
                File target = file(context, id);
                File directory = target.getParentFile();
                if (directory != null && !directory.isDirectory() && !directory.mkdirs()) throw new IOException("Storage unavailable.");
                AtomicFile atomic = new AtomicFile(target);
                FileOutputStream output = atomic.startWrite();
                try { output.write(xml.getBytes(StandardCharsets.UTF_8)); atomic.finishWrite(output); }
                catch (IOException error) { atomic.failWrite(output); throw error; }
                synchronized (CACHE_LOCK) { cachedKey = ""; cachedData = null; }
                String mode = parsed.data.optString("mode");
                String kind = mode.equals("Syllable") ? "word-synced" : mode.equals("Line") ? "line-synced" : "unsynced";
                status(id, "Using your TTML for " + title + " (" + parsed.lines + " " + kind + " lines)" + (parsed.spotifyIds.contains(id) ? ", Spotify ID matched." : "."));
                Log.i(TAG, "imported TTML track=" + id + " mode=" + mode + " lines=" + parsed.lines + " idMatched=" + parsed.spotifyIds.contains(id));
                MAIN.post(() -> reload(bridge));
                LyricsEmbed.refresh(context, id);
            } catch (IOException error) {
                status(id, error.getMessage() == null ? "Couldn't import that file." : error.getMessage());
            } catch (Throwable error) {
                Log.w(TAG, "import failed " + error.getClass().getSimpleName());
                status(id, "Couldn't import that file.");
            } finally {
                busy = false;
            }
        });
    }

    public static void remove(final Object bridge) {
        MAIN.post(() -> {
            try {
                SpicyLyrics view = view(bridge);
                final String id = view.track();
                final Context context = view.getContext().getApplicationContext();
                File target = file(context, id);
                if (target == null || !target.isFile()) { status(id, "There's no imported TTML for this track."); return; }
                new AtomicFile(target).delete();
                synchronized (CACHE_LOCK) { cachedKey = ""; cachedData = null; }
                status(id, "Removed your TTML. Spotishit is using its normal lyric sources again.");
                reload(bridge);
                LyricsEmbed.refresh(context, id);
            } catch (Throwable error) {
                Log.w(TAG, "remove failed " + error.getClass().getSimpleName());
            }
        });
    }
}
