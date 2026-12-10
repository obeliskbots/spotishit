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
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Writes the complete playback-cache copy of a Direct track as soon as its licence is installed.
 *
 * <p>The live capture in {@link PlaybackStart.DirectPcmTap} records audio only as fast as it is
 * played, so a track that is skipped, paused for long or interrupted by the app being closed
 * leaves no copy and needs a new licence the next time it is played. This class instead reads
 * the encrypted file (through the same disk cache the player uses, so bytes the player already
 * fetched are not downloaded again) and decodes all of it at full speed with the keys of the
 * player's open DRM session. No additional licence request is made. A typical track is on disk
 * within a few seconds of the first audio.
 *
 * <p>When the copy is committed, any live capture of the same track is dropped so the track is
 * stored once.
 */
public final class DirectEagerCache {
    private static final String TAG = "SpotishitDirect";
    private static final String DOWNLOAD_CACHE = "com.music.spotui.data.preferences.DownloadCacheKt";
    private static final String OWNER = "com.music.spotui.di.SongPlayer";
    private static final long MIN_WAV_BYTES = 128L * 1024L;
    private static final long MIN_EXISTING_BYTES = 32L * 1024L;
    private static final long MAX_ASSET_BYTES = 64L * 1024L * 1024L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "spotishit-direct-eager-cache");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    /** Track ids with a copy being written, so one track is never written twice at once. */
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<>());

    private DirectEagerCache() {
    }

    /**
     * Starts writing the complete cache copy of a Direct track whose licence was just installed.
     * Returns immediately; the work runs on a background thread.
     *
     * @param context   any context
     * @param song      the queue row being played
     * @param query     the playback request of the row
     * @param trackId   Spotify track id
     * @param assetId   id of the encrypted asset, used as the player's disk cache key
     * @param cdnUrl    address of the encrypted asset
     * @param sessionId id of the player's open DRM session that holds the asset's keys
     * @param player    the player that owns the session
     */
    static void start(Context context, Object song, String query, String trackId, String assetId,
                      String cdnUrl, byte[] sessionId, ExoPlayer player) {
        if (context == null || song == null || trackId == null || !trackId.matches("[A-Za-z0-9]{22}")
                || cdnUrl == null || cdnUrl.isEmpty() || sessionId == null || sessionId.length == 0) {
            return;
        }
        final Context app = context.getApplicationContext();
        try {
            if (!com.music.spotui.data.preferences.SettingsPrefKt.isSpotifyPlaybackCacheEnabled(app)) return;
        } catch (Throwable ignored) {
            return;
        }
        if (!(song instanceof com.music.spotui.data.entity.SongsModel)) return;
        final com.music.spotui.data.entity.SongsModel model = (com.music.spotui.data.entity.SongsModel) song;
        if (hasCopy(app, model)) return;
        if (!IN_FLIGHT.add(trackId)) return;
        final byte[] session = sessionId.clone();
        final java.lang.ref.WeakReference<ExoPlayer> owner = new java.lang.ref.WeakReference<>(player);
        try {
            WORKER.execute(() -> {
                try {
                    run(app, model, query, trackId, assetId, cdnUrl, session, owner);
                } finally {
                    IN_FLIGHT.remove(trackId);
                }
            });
        } catch (Throwable error) {
            IN_FLIGHT.remove(trackId);
        }
    }

    private static boolean hasCopy(Context context, com.music.spotui.data.entity.SongsModel song) {
        try {
            String existing = com.music.spotui.data.preferences.DownloadCacheKt.findSpotifyCachedPath(
                    context, song, MIN_EXISTING_BYTES);
            return existing != null && new File(existing).length() >= MIN_EXISTING_BYTES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void run(Context context, com.music.spotui.data.entity.SongsModel song, String query,
                            String trackId, String assetId, String cdnUrl, byte[] session,
                            java.lang.ref.WeakReference<ExoPlayer> owner) {
        long started = SystemClock.elapsedRealtime();
        File dir = new File(context.getNoBackupFilesDir(), "spotify_playback_cache");
        File asset = null;
        File wav = null;
        try {
            if (hasCopy(context, song)) return;
            long songId = song.getId();
            long expectedMs = song.getDurationMs();
            if (songId < 0L || expectedMs <= 0L) return;
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cache folder unavailable");
            asset = PlaybackStart.DirectPcmTap.createCachePart(dir, trackId + "-eager-", ".mp4.part");
            long assetBytes = fetch(context, cdnUrl, assetId, asset);
            long fetchedAt = SystemClock.elapsedRealtime();
            wav = PlaybackStart.DirectPcmTap.createCachePart(dir, songId + "-eager-", ".part");
            long frames = DirectCdm.decryptWithOpenSession(asset.getAbsolutePath(), session, wav.getAbsolutePath());
            new File(wav.getAbsolutePath() + ".log").delete();
            asset.delete();
            asset = null;
            if (frames <= 0L) throw new IOException("no audio was decoded");
            long decodedMs = commitDecoded(context, song, wav);
            wav = null;
            if (decodedMs <= 0L) return;
            Log.i(TAG, "Direct eager cache committed track=" + trackId
                    + " assetBytes=" + assetBytes
                    + " decodedMs=" + decodedMs
                    + " fetchMs=" + (fetchedAt - started)
                    + " decodeMs=" + (SystemClock.elapsedRealtime() - fetchedAt));
            MAIN.post(() -> PlaybackStart.DirectPcmTap.dropCaptureOf(owner.get(), query));
        } catch (Throwable error) {
            // The live capture remains in place as the fallback, so nothing else changes.
            Log.i(TAG, "Direct eager cache skipped for track=" + trackId + ": "
                    + error.getClass().getSimpleName() + " " + String.valueOf(error.getMessage()));
        } finally {
            if (asset != null) asset.delete();
            if (wav != null) {
                new File(wav.getAbsolutePath() + ".log").delete();
                wav.delete();
            }
        }
    }

    /**
     * Stores a decoded WAV file of [song] as its playback-cache copy: checks that the decoded
     * length matches the catalog length, moves the file into the cache folder, adds it to the
     * cache index and starts its compression. The source file is moved or deleted in every case.
     *
     * @return the decoded length in milliseconds, or 0 when a copy of the track already existed
     * @throws IOException when the file is incomplete or could not be stored
     */
    static long commitDecoded(Context context, com.music.spotui.data.entity.SongsModel song, File wav)
            throws IOException {
        try {
            long songId = song.getId();
            long expectedMs = song.getDurationMs();
            WavInfo info = readWav(wav);
            long decodedMs = info.byteRate > 0 ? (info.dataBytes * 1000L) / info.byteRate : 0L;
            if (wav.length() < MIN_WAV_BYTES
                    || !com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheDuration(expectedMs, decodedMs)) {
                throw new IOException("decoded " + decodedMs + " ms of " + expectedMs + " ms");
            }
            if (hasCopy(context, song)) return 0L;
            File dir = new File(context.getNoBackupFilesDir(), "spotify_playback_cache");
            File target = new File(dir, songId + ".wav");
            if (!PlaybackStart.DirectPcmTap.commitCapturedWav(wav, target)) {
                throw new IOException("cache file could not be published");
            }
            if (!com.music.spotui.data.preferences.DownloadCacheKt.addSpotifyCachedTrack(
                    context, song, target.getAbsolutePath(), target.length())) {
                target.delete();
                throw new IOException("cache index rejected the copy");
            }
            DirectCacheTranscoder.compressAsync(context, song, target);
            com.music.spotui.cache.PlaybackCache.INSTANCE.scheduleSweep(5_000L);
            return decodedMs;
        } finally {
            if (wav.exists()) {
                new File(wav.getAbsolutePath() + ".log").delete();
                wav.delete();
            }
        }
    }

    /** True when a playback-cache copy of [song] exists, for callers outside this class. */
    static boolean cached(Context context, com.music.spotui.data.entity.SongsModel song) {
        return hasCopy(context, song);
    }

    /**
     * Copies the encrypted asset into [target]. Reads through the player's disk cache under the
     * same key the player uses, so ranges it already holds are not requested again and ranges
     * read here are available to the player. Falls back to a plain request when that cache is
     * not available.
     */
    private static long fetch(Context context, String cdnUrl, String assetId, File target) throws Exception {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent("Spotishit/1.8.410 AndroidXMedia3/1.10.1")
                .setConnectTimeoutMs(10_000)
                .setReadTimeoutMs(15_000)
                .setAllowCrossProtocolRedirects(true);
        DataSource.Factory factory = http;
        String key = null;
        if (assetId != null && !assetId.isEmpty() && !"null".equals(assetId)) {
            try {
                Object cached = PlaybackReflect.call(PlaybackReflect.owner(OWNER), "cacheDataSourceFactory", context);
                if (cached instanceof CacheDataSource.Factory) {
                    factory = ((CacheDataSource.Factory) cached).setUpstreamDataSourceFactory(http);
                    key = "spotishit-protected:" + assetId;
                }
            } catch (Throwable ignored) {
                // The plain request below reads the same bytes.
            }
        }
        DataSpec.Builder spec = new DataSpec.Builder().setUri(Uri.parse(cdnUrl)).setPosition(0L).setLength(C.LENGTH_UNSET);
        if (key != null) spec.setKey(key);
        DataSource source = factory.createDataSource();
        long total = 0L;
        try (FileOutputStream out = new FileOutputStream(target)) {
            source.open(spec.build());
            byte[] buffer = new byte[64 * 1024];
            while (true) {
                int read = source.read(buffer, 0, buffer.length);
                if (read == C.RESULT_END_OF_INPUT) break;
                if (read <= 0) continue;
                out.write(buffer, 0, read);
                total += read;
                if (total > MAX_ASSET_BYTES) throw new IOException("encrypted asset is unexpectedly large");
            }
            out.getFD().sync();
        } finally {
            try {
                source.close();
            } catch (Throwable ignored) {
                // Nothing left to close.
            }
        }
        if (total <= 0L) throw new IOException("encrypted asset was empty");
        return total;
    }

    private static final class WavInfo {
        long byteRate;
        long dataBytes;
    }

    /** Reads the byte rate and data length from the canonical 44-byte header written by the decoder. */
    private static WavInfo readWav(File file) throws IOException {
        WavInfo info = new WavInfo();
        byte[] header = new byte[44];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file, "r")) {
            raf.readFully(header);
        }
        info.byteRate = (header[28] & 0xffL) | ((header[29] & 0xffL) << 8)
                | ((header[30] & 0xffL) << 16) | ((header[31] & 0xffL) << 24);
        info.dataBytes = Math.max(0L, file.length() - 44L);
        return info;
    }
}
