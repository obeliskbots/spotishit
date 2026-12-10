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

/** Framework component for download reuse. */
public final class DownloadReuse {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Spotishit-save-cache");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<String, List<Object>> PENDING = new HashMap<>();

    private DownloadReuse() { }

    public static boolean start(Object value, Object song, Object callback) {
        if (!(value instanceof Context) || song == null) { return false; }
        try {
            Context context = ((Context) value).getApplicationContext();
            if (!(song instanceof com.music.spotui.data.entity.SongsModel)) { return false; }
            com.music.spotui.data.entity.SongsModel model = (com.music.spotui.data.entity.SongsModel) song;
            String id = String.valueOf(model.getId());
            com.music.spotui.data.preferences.SpotifyCacheMeta meta = com.music.spotui.data.preferences.DownloadCacheKt.getSpotifyCachedInfo(context, id);
            if (meta == null) { return false; }
            com.music.spotui.data.entity.SongsModel cachedSong = meta.getSong();
            String query = model.getUrl();
            if (query.isEmpty() || !query.equals(cachedSong.getUrl())
                    || !model.getSpotifyTrackId().equals(cachedSong.getSpotifyTrackId())) { return false; }
            File source = new File(meta.getFilePath());
            long bytes = meta.getCacheBytes();
            if (!source.isFile() || bytes <= 0 || source.length() != bytes || !id.matches("-?[0-9]+")) { return false; }
            String extension = MusicFolder.extension(source);
            if (extension == null) { return false; }
            long epoch = ProviderBridge.current().downloadEpoch();
            if (epoch < 0) return false;
            synchronized (PENDING) {
                List<Object> callbacks = PENDING.get(query);
                if (callbacks != null) { callbacks.add(callback); return true; }
                callbacks = new ArrayList<>();
                callbacks.add(callback);
                PENDING.put(query, callbacks);
            }
            WORK.execute(() -> save(context, song, source, bytes, id, extension, query, epoch));
            return true;
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "completed cache lookup unavailable " + error.getClass().getSimpleName());
            return false;
        }
    }

    private static void save(Context context, Object song, File source, long bytes, String id, String extension, String query, long epoch) {
        File temporary = null;
        boolean ok = false;
        long started = System.nanoTime();
        try {
            NbStream.legacy("markDownloading", new Class[]{Object.class, boolean.class, String.class}, song, true, null);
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
                    context, (com.music.spotui.data.entity.SongsModel) song, temporary, new File(folder, id + extension));
            if (saved == null) { throw new IOException("Could not save cached audio"); }
            ok = true;
            Log.i("SpotishitDownloads", "saved completed local cache bytes=" + bytes + " elapsedMs=" + (System.nanoTime() - started) / 1000000);
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "save completed cache failed " + error.getClass().getSimpleName());
        } finally {
            if (temporary != null) { temporary.delete(); }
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

    static void complete(Object callback, boolean saved) throws Exception {
        if (callback != null) PlaybackReflect.call(callback, "invoke", saved);
    }

    static Object call(Object value, String name) throws Exception { return value.getClass().getMethod(name).invoke(value); }

    static String text(Object value, String name) throws Exception {
        Object result = call(value, name);
        return result == null ? "" : String.valueOf(result);
    }
}
