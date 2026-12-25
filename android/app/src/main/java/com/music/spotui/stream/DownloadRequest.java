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
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import android.util.Log;

/** Framework component for download request. */
public final class DownloadRequest {
    private DownloadRequest() { }

    public static boolean start(Context context, Object song, Object callback) {
        if (context == null || song == null) return false;
        if (callback == null) return false;
        try {
            Class<?> player = Class.forName("com.music.spotui.di.SongPlayer");
            String source = String.valueOf(PlaybackReflect.field(player, "currentSource"));
            boolean playingThis = DownloadReuse.text(song, "getUrl").equals(PlaybackReflect.field(player, "currentRequest"));
            // Direct saves only the track it is playing, as the shipped route does. With download
            // sources installed it saves at its own place in the Downloads order instead
            // (DirectProvider.downloadClaimed), so the sources ahead of it are asked first.
            if (playingThis && source.equals("Direct") && !PluginRoutes.INSTANCE.downloadRouted(DownloadReuse.text(song, "getUrl"))) {
                Log.i("SpotishitDownloads", "Direct playback save runs the full-length Spotify download engine");
                // Direct saves a decoded copy of the playing stream, which is not a lossless source.
                Object recorded = com.music.spotui.downloads.DownloadSources.recordingCallback(context,
                        DownloadReuse.text(song, "getUrl"), "direct", false, callback);
                if (DirectSave.start(context, song, recorded)) return true;
            }
            if (ProviderBridge.current().download(context, song, callback)) {
                Log.i("SpotishitDownloads", "download handed to the plugin download order");
                return true;
            }
            if (playingThis && (source.equals("Spotify") || source.equals("Firefox"))) {
                new Handler(Looper.getMainLooper()).post(() -> Lang.toast(context,
                        "Choose a download source", Toast.LENGTH_LONG).show());
            }
            NbStream.legacy("markDownloading", new Class[]{Object.class, boolean.class, String.class}, song, false, "Open Spotishit to choose a download source.");
            DownloadReuse.complete(callback, false);
            Log.i("SpotishitDownloads", "no download source took this track");
            return true;
        } catch (Throwable error) {
            Log.w("SpotishitDownloads", "download route unavailable " + error.getClass().getSimpleName());
            return false;
        }
    }
}
