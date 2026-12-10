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
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.UUID;

public final class DrmareDownload {
    private DrmareDownload() {
    }

    static boolean epochCurrent(long j) {
        try {
            return Boolean.TRUE.equals(NbStream.legacy("isDownloadEpochCurrent", new Class[]{Long.TYPE}, new Object[]{Long.valueOf(j)}));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Next download provider after the built-in one declines: asks the configured
     * session for the media asset, validates it against the track length and converts
     * it with the provider's own command builder.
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
        if (DirectDownload.afterPrimary(contextArg, track, trackId, unused, format, extra,
                outputPath, unused2, epoch)) {
            return true;
        }
        if (!(contextArg instanceof Context) || track == null || trackId == null
                || trackId.length() != 22 || Drmare.gid(trackId) == null) {
            return false;
        }
        if (!epochCurrent(epoch)) {
            return false;
        }
        Context context = (Context) contextArg;
        File workspace = new File(context.getCacheDir(), "drmare-" + UUID.randomUUID());
        File output = new File(outputPath);
        File converted = null;
        boolean written = false;
        try {
            String rowTrackId = text(track, "getSpotifyTrackId");
            if (rowTrackId.length() > 0 && !trackId.equals(rowTrackId)) {
                throw new IOException("Spotify track identity changed");
            }
            long durationMs = ((Number) NbStream.call(track, "getDurationMs")).longValue();
            if (durationMs <= 0) {
                throw new IOException("track duration unavailable");
            }
            Log.i("NbStream", "download " + trackId
                    + " primary exhausted; provider=drmare-backup format=" + format);
            if (YouTubeFallback.unavailable(trackId)) {
                throw new IOException("Not available on Spotify");
            }
            File asset = DrmareNative.download(context, track, trackId, workspace, epoch);
            if (!epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            String convertedPath = "";
            try {
                String coverUri = text(track, "getCoverUri");
                if (!"ORIGINAL".equals(format) && coverUri.length() > 0) {
                    convertedPath = (String) NbStream.legacy("download",
                            new Class[]{String.class, String.class},
                            new Object[]{coverUri, asset.getAbsolutePath()});
                    converted = new File(convertedPath);
                }
            } catch (Exception ignored) {
                convertedPath = "";
                converted = null;
            }
            if (!epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            String command = (String) NbStream.legacy("buildCommand",
                    new Class[]{String.class, String.class, String.class, String.class,
                            String.class, String.class, String.class, String.class,
                            String.class, String.class, String.class, String.class},
                    new Object[]{"", asset.getAbsolutePath(), convertedPath, outputPath, format,
                            extra, text(track, "getTitle"), text(track, "getSinger"),
                            text(track, "getAlbum"), "", "", ""});
            String prefix = "-decryption_key  ";
            if (command == null || !command.startsWith(prefix)) {
                throw new IOException("unsupported converter command");
            }
            if (!Boolean.TRUE.equals(NbStream.legacy("runFfmpeg",
                    new Class[]{String.class}, new Object[]{command.substring(prefix.length())}))) {
                throw new IOException("backup conversion failed");
            }
            if (!epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            validateOutput(output, durationMs);
            if (!epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            Log.i("NbStream", "download " + trackId + " provider=drmare-backup validated format="
                    + format + " bytes=" + output.length());
            if (converted != null) {
                converted.delete();
            }
            YouTubeFallback.wipe(workspace);
            written = true;
            return true;
        } catch (Exception error) {
            Log.w("NbStream", "download " + trackId + " backup providers failed: "
                    + error.getMessage());
        } catch (Throwable error) {
            if (converted != null) {
                converted.delete();
            }
            YouTubeFallback.wipe(workspace);
            if (!written) {
                output.delete();
            }
            throw error;
        } finally {
            if (!written) {
                if (converted != null) {
                    converted.delete();
                }
                YouTubeFallback.wipe(workspace);
                output.delete();
            }
        }
        return false;
    }

    public static boolean primaryMatches(Object obj, String str) {
        try {
            long jLongValue = ((Number) NbStream.call(obj, "getDurationMs")).longValue();
            long jDurationOf = durationOf(new File(str));
            if (jLongValue <= 0 || jDurationOf <= 0) {
                Log.w("NbStream", "download primary identity unverified output=" + jDurationOf + "ms track=" + jLongValue + "ms");
                return true;
            }
            if (Drmare.durationMatches(jDurationOf, jLongValue)) {
                Log.i("NbStream", "download primary identity matched " + jDurationOf + "ms");
                return true;
            }
            Log.w("NbStream", "download primary output is " + jDurationOf + "ms but the track is " + jLongValue + "ms; another recording, trying the next provider");
            try {
                YouTubeFallback.markUnavailable(text(obj, "getSpotifyTrackId"));
                return false;
            } catch (Throwable th) {
                return false;
            }
        } catch (Throwable th2) {
            Log.w("NbStream", "download primary identity unverified: " + String.valueOf(th2));
            return true;
        }
    }

    private static long durationOf(File file) throws Exception {
        MediaMetadataRetriever mediaMetadataRetriever = new MediaMetadataRetriever();
        try {
            mediaMetadataRetriever.setDataSource(file.getAbsolutePath());
            String strExtractMetadata = mediaMetadataRetriever.extractMetadata(9);
            return strExtractMetadata == null ? 0L : Long.parseLong(strExtractMetadata);
        } finally {
            mediaMetadataRetriever.release();
        }
    }

    static void validateOutput(File file, long j) throws Exception {
        if (!file.isFile() || file.length() == 0) {
            throw new IOException("backup output missing");
        }
        Drmare.requireDuration(durationOf(file), j);
        if (!Boolean.TRUE.equals(NbStream.legacy("runFfmpeg", new Class[]{String.class}, new Object[]{"-v error -xerror -i \"" + file.getAbsolutePath().replace("\\", "\\\\").replace("\"", "\\\"") + "\" -map 0:a:0 -f null -"}))) {
            throw new IOException("backup output does not fully decode");
        }
    }

    private static String text(Object obj, String str) throws Exception {
        Object objCall = NbStream.call(obj, str);
        return objCall == null ? "" : String.valueOf(objCall);
    }
}
