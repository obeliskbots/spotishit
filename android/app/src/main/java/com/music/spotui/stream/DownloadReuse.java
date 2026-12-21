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
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Saves a complete Direct playback copy of a song as its download, so the song is not requested
 * again. With download sources installed this runs at Direct's place in the Downloads order.
 */
public final class DownloadReuse {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Spotishit-save-cache");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<String, List<Object>> PENDING = new HashMap<>();

    private DownloadReuse() { }

    /** A complete Direct playback copy of a song that can be saved as its download. */
    private static final class Copy {
        final File source;
        final long bytes;
        final String id;
        final String extension;
        final String query;

        Copy(File source, long bytes, String id, String extension, String query) {
            this.source = source;
            this.bytes = bytes;
            this.id = id;
            this.extension = extension;
            this.query = query;
        }
    }

    /** Returns the complete Direct playback copy of [model], or null when there is none. */
    private static Copy copyOf(Context context, com.music.spotui.data.entity.SongsModel model) {
        String id = String.valueOf(model.getId());
        com.music.spotui.data.preferences.SpotifyCacheMeta meta = com.music.spotui.data.preferences.DownloadCacheKt.getSpotifyCachedInfo(context, id);
        if (meta == null) { return null; }
        com.music.spotui.data.entity.SongsModel cachedSong = meta.getSong();
        String query = model.getUrl();
        if (query.isEmpty() || !query.equals(cachedSong.getUrl())
                || !model.getSpotifyTrackId().equals(cachedSong.getSpotifyTrackId())) { return null; }
        File source = new File(meta.getFilePath());
        long bytes = meta.getCacheBytes();
        if (!source.isFile() || bytes <= 0 || source.length() != bytes || !id.matches("-?[0-9]+")) { return null; }
        String extension = MusicFolder.extension(source);
        if (extension == null) { return null; }
        return new Copy(source, bytes, id, extension, query);
    }

    /**
     * Saves the complete Direct playback copy of [song] as its download, when there is one. Used
     * when no download source is installed; with download sources the copy is saved at Direct's
     * place in the Downloads order instead ([saveNow]), so a source ahead of Direct is asked first.
     */
    public static boolean start(Object value, Object song, Object callback) {
        if (!(value instanceof Context) || song == null) { return false; }
        try {
            Context context = ((Context) value).getApplicationContext();
            if (!(song instanceof com.music.spotui.data.entity.SongsModel)) { return false; }
            Copy copy = copyOf(context, (com.music.spotui.data.entity.SongsModel) song);
            if (copy == null) { return false; }
            long epoch = ProviderBridge.current().downloadEpoch();
            if (epoch < 0) return false;
            synchronized (PENDING) {
                List<Object> callbacks = PENDING.get(copy.query);
                if (callbacks != null) { callbacks.add(callback); return true; }
                callbacks = new ArrayList<>();
                callbacks.add(callback);
                PENDING.put(copy.query, callbacks);
            }
            WORK.execute(() -> save(context, song, copy.source, copy.bytes, copy.id, copy.extension, copy.query, epoch));
            return true;
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "completed cache lookup unavailable " + error.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Saves the complete Direct playback copy of [song] as its download on the calling thread and
     * returns true when it was saved; false when there is no complete copy or the save failed.
     * Direct's provider calls this when the Downloads order reaches Direct.
     */
    public static boolean saveNow(Context context, com.music.spotui.data.entity.SongsModel song) {
        try {
            Context app = context.getApplicationContext();
            Copy copy = copyOf(app, song);
            if (copy == null) { return false; }
            long epoch = ProviderBridge.current().downloadEpoch();
            if (epoch < 0) { return false; }
            long started = System.nanoTime();
            boolean ok = copyAndCommit(app, song, copy.source, copy.bytes, copy.id, copy.extension, copy.query, epoch);
            if (ok) Log.i("SpotishitDownloads", "saved completed local cache at Direct's place bytes=" + copy.bytes + " elapsedMs=" + (System.nanoTime() - started) / 1000000);
            return ok;
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "save completed cache failed " + error.getClass().getSimpleName());
            return false;
        }
    }

    private static void save(Context context, Object song, File source, long bytes, String id, String extension, String query, long epoch) {
        boolean ok = false;
        long started = System.nanoTime();
        try {
            NbStream.legacy("markDownloading", new Class[]{Object.class, boolean.class, String.class}, song, true, null);
            ok = copyAndCommit(context, (com.music.spotui.data.entity.SongsModel) song, source, bytes, id, extension, query, epoch);
            if (ok) Log.i("SpotishitDownloads", "saved completed local cache bytes=" + bytes + " elapsedMs=" + (System.nanoTime() - started) / 1000000);
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "save completed cache failed " + error.getClass().getSimpleName());
        } finally {
            try { NbStream.legacy("markDownloading", new Class[]{Object.class, boolean.class, String.class}, song, false, ok ? null : "Could not save the cached file. Try again."); }
            catch (Exception error) { Log.w("SpotishitDownloads", "download status unavailable " + error.getClass().getSimpleName()); }
            List<Object> callbacks;
            synchronized (PENDING) { callbacks = PENDING.remove(query); }
            if (callbacks != null) {
                for (Object callback : callbacks) {
                    try { complete(callback, ok); }
                    catch (Exception error) { Log.w("SpotishitDownloads", "download callback unavailable " + error.getClass().getSimpleName()); }
                }
            }
        }
    }

    /** Copies [source] to a temporary file, commits it as the download of [song] and records its source. */
    private static boolean copyAndCommit(Context context, com.music.spotui.data.entity.SongsModel song, File source, long bytes,
                                         String id, String extension, String query, long epoch) throws IOException {
        File temporary = null;
        try {
            if (!ProviderBridge.current().downloadCurrent(epoch)) { throw new IOException("Cancelled"); }
            File folder = new File(context.getFilesDir(), "downloads");
            if (!folder.isDirectory() && !folder.mkdirs()) { throw new IOException("Cannot create downloads folder"); }
            temporary = File.createTempFile("saved-cache-", extension, folder);
            long modified = source.lastModified();
            long copied = 0;
            try (FileInputStream input = new FileInputStream(source); FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (!ProviderBridge.current().downloadCurrent(epoch)) { throw new IOException("Cancelled"); }
                    output.write(buffer, 0, count);
                    copied += count;
                }
                output.getFD().sync();
            }
            if (copied != bytes || source.length() != bytes || source.lastModified() != modified) { throw new IOException("Cached file changed"); }
            if (!ProviderBridge.current().downloadCurrent(epoch)) { throw new IOException("Cancelled"); }
            File saved = com.music.spotui.data.preferences.DownloadCacheKt.commitDownload(
                    context, song, temporary, new File(folder, id + extension));
            if (saved == null) { throw new IOException("Could not save cached audio"); }
            // The completed cache holds a copy of a Direct playback stream, which is not a lossless source.
            com.music.spotui.downloads.DownloadSources.INSTANCE.recordFile(context, query, "direct", saved.getPath(), false);
            return true;
        } finally {
            if (temporary != null) { temporary.delete(); }
        }
    }

    static void complete(Object callback, boolean saved) throws Exception {
        if (callback != null) PlaybackReflect.call(callback, "invoke", saved);
    }

    static Object call(Object value, String name) throws Exception {
        Class<?> type = value.getClass();
        java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method> methods = GETTERS.get(type);
        if (methods == null) {
            methods = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method> raced = GETTERS.putIfAbsent(type, methods);
            if (raced != null) methods = raced;
        }
        java.lang.reflect.Method method = methods.get(name);
        if (method == null) {
            method = type.getMethod(name);
            methods.put(name, method);
        }
        return method.invoke(value);
    }

    /**
     * Public no-argument methods found by [call], by class and name. Playback code reads song
     * fields this way several times a second near the end of a track, so each lookup is kept.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>> GETTERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static String text(Object value, String name) throws Exception {
        Object result = call(value, name);
        return result == null ? "" : String.valueOf(result);
    }
}
