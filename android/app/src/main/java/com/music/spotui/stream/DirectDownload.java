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
import java.io.IOException;
import java.util.UUID;

public final class DirectDownload {
    private static final String NO_KEY = "ERR: no usable key for this track (remembered from playback)";
    private static final String TAG = "SpotishitDirect";

    private DirectDownload() {
    }

    public static String skipPrimary(String str) {
        try {
            Object objField = PlaybackReflect.field(NativePrefetch.class, "app");
            if (!(objField instanceof Context) || !noKey((Context) objField, str)) {
                return null;
            }
            Log.i(TAG, "download " + str + " has no stream key; going straight to Direct");
            return NO_KEY;
        } catch (Throwable unused) {
            return null;
        }
    }

    static boolean noKey(Context context, String str) {
        if (str != null && str.matches("[A-Za-z0-9]{22}") && context.getSharedPreferences("spotify_protected", 0).getBoolean("enabled", true)) {
            long j = context.getSharedPreferences("spotishit_stream_no_key", 0).getLong(str, 0L);
            if (j > 0 && System.currentTimeMillis() - j < 86400000) {
                return true;
            }
        }
        return false;
    }

    /**
     * Downloads and converts a track through Direct after the key service was exhausted.
     *
     * @param contextArg calling activity or context
     * @param track      the queue row
     * @param trackId    Spotify track id
     * @param format     requested audio format
     * @param extra      format-specific parameter for the conversion command
     * @param outputPath destination of the converted file
     * @param epoch      download generation; work stops once it is no longer current
     * @return true when the converted file was written
     */
    public static boolean afterPrimary(
            Object contextArg,
            Object track,
            String trackId,
            String unused,
            String format,
            String extra,
            String outputPath,
            String unused2,
            long epoch) {
        if (!(contextArg instanceof Context) || track == null || trackId == null
                || !trackId.matches("[A-Za-z0-9]{22}")) {
            return false;
        }
        Context context = ((Context) contextArg).getApplicationContext();
        long started = System.nanoTime();
        File workspace = new File(context.getCacheDir(), "direct-download-" + UUID.randomUUID());
        File target = new File(outputPath);
        File wav = null;
        boolean converted = false;
        try {
            if (!context.getSharedPreferences("spotify_protected", 0).getBoolean("enabled", true)
                    || !DrmareDownload.epochCurrent(epoch)
                    || YouTubeFallback.unavailable(trackId)) {
                return false;
            }
            String rowTrackId = DownloadReuse.text(track, "getSpotifyTrackId");
            if (rowTrackId.length() > 0 && !trackId.equals(rowTrackId)) {
                throw new IOException("Spotify track identity changed");
            }
            long durationMs = ((Number) DownloadReuse.call(track, "getDurationMs")).longValue();
            Log.i(TAG, "download " + trackId + " key service exhausted; provider=direct format=" + format);
            stage(20);
            wav = DirectSave.decrypt(context, track, trackId, durationMs, epoch, workspace, started);
            stage(80);
            String command = command(wav, outputPath, format, extra, track);
            if (!Boolean.TRUE.equals(NbStream.legacy(
                    "runFfmpeg", new Class[]{String.class}, new Object[]{command}))) {
                throw new IOException("Direct conversion failed");
            }
            if (!DrmareDownload.epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            DrmareDownload.validateOutput(target, durationMs);
            Log.i(TAG, "download " + trackId + " direct ok bytes=" + target.length()
                    + " elapsedMs=" + DirectSave.elapsed(started));
            DirectSave.discard(wav);
            wav = null;
            converted = true;
            return true;
        } catch (Throwable error) {
            String description = DirectSave.describe(error);
            DirectSave.trace(context, "direct download failed: " + description);
            Log.w(TAG, "download " + trackId + " direct failed: " + description);
            return false;
        } finally {
            DirectSave.discard(wav);
            if (!converted) {
                target.delete();
            }
            deleteTree(workspace);
        }
    }

    private static void deleteTree(File directory) {
        File[] children = directory.listFiles();
        if (children != null) {
            for (File child : children) {
                child.delete();
            }
        }
        directory.delete();
    }

    private static void stage(int i) {
        try {
            NbStream.legacy("stage", new Class[]{Integer.TYPE}, new Object[]{Integer.valueOf(i)});
        } catch (Throwable unused) {
        }
    }

    static String command(File file, String str, String str2, String str3, Object obj) throws Exception {
        String str4 = ("MP3".equals(str2) || "AAC".equals(str2) || "FLAC".equals(str2) || "WAV".equals(str2)) ? str2 : "AAC";
        String str5 = (String) NbStream.legacy("buildCommand", new Class[]{String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class}, new Object[]{"", file.getAbsolutePath(), "", str, str4, (!"AAC".equals(str4) || "AAC".equals(str2)) ? str3 : "256", DownloadReuse.text(obj, "getTitle"), DownloadReuse.text(obj, "getSinger"), DownloadReuse.text(obj, "getAlbum"), "", "", ""});
        if (str5 == null || !str5.startsWith("-decryption_key  ")) {
            throw new IOException("unsupported converter command");
        }
        return "-v error " + str5.substring(17);
    }
}
