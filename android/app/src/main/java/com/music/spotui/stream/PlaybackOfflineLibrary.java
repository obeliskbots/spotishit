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
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.local.PlaylistFiles;
import java.io.File;
import kotlin.Pair;

/** Framework component for playback offline library. */
public final class PlaybackOfflineLibrary {
    private PlaybackOfflineLibrary() { }
    /** Whether the song with the app's [id], which the download list holds, still has a readable file. */
    public static boolean downloaded(Context context, String id, boolean recorded) {
        if (!recorded) { return false; }
        try {
            Pair<SongsModel, String> entry = DownloadCacheKt.indexedDownload(context, id);
            return entry != null && DownloadFolder.present(context, entry.getSecond()) || DownloadRecognition.findMatchForId(context, id) != null;
        } catch (RuntimeException unreadable) { return recorded; }
    }

    /** The saved file of [song]: [existing] when it is known, else the one the download list or the music folders hold, or the phone's copy of a playlist's local file. */
    public static String savedPath(Context context, SongsModel song, String existing) {
        if (existing != null || song == null || com.music.spotui.podcast.EpisodeDownloads.isEpisode(song.getUrl())) { return existing; }
        try {
            String id = song.getSpotifyTrackId();
            if (id.matches("[A-Za-z0-9]{22}")) {
                for (Pair<SongsModel, String> entry : DownloadCacheKt.getIndexedDownloadEntries(context)) {
                    if (id.equals(entry.getFirst().getSpotifyTrackId()) && DownloadFolder.present(context, entry.getSecond())) { return entry.getSecond(); }
                }
            }
            boolean allowSync = Looper.myLooper() != Looper.getMainLooper();
            String recognized = DownloadRecognition.recognizedPath(context, song, null, allowSync);
            if (recognized != null && !recognized.isEmpty()) {
                if (DownloadFolder.isDocument(recognized)) { return recognized; }
                File file = new File(recognized);
                if (filled(file) && file.canRead()) { return file.getAbsolutePath(); }
            }
        } catch (RuntimeException unreadable) { }
        return PlaylistFiles.address(context, song.getUrl());
    }

    private static boolean filled(File file) { return file.isFile() && file.length() > 0; }

    public static boolean unavailable(Context context) {
        PlaybackOfflineNetwork.install(context); if (!PlaybackOfflineNetwork.offline()) { return false; }
        new Handler(Looper.getMainLooper()).post(() -> Lang.toast(context, "Not saved for offline", Toast.LENGTH_LONG).show());
        try { ProtectedDiagnostics.record(context, "Offline selection has no saved audio; network provider retries skipped"); } catch (Throwable ignored) { }
        return true;
    }
}
