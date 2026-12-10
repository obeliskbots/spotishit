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
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Framework component for playback offline library. */
public final class PlaybackOfflineLibrary {
    private PlaybackOfflineLibrary() { }
    static List<Object> search(List<?> songs, String query) {
        ArrayList<Object> results = new ArrayList<>(); String[] words = normalize(query).split("\\s+");
        for (Object song : songs) {
            try {
                String text = normalize(PlaybackReflect.call(song, "getTitle") + " " + PlaybackReflect.call(song, "getSinger") + " " + PlaybackReflect.call(song, "getAlbum"));
                boolean match = true; for (String word : words) { if (!text.contains(word)) { match = false; break; } }
                if (match) { results.add(song); }
            } catch (Throwable ignored) { }
        }
        return results;
    }
    private static String normalize(String text) { return java.text.Normalizer.normalize(text == null ? "" : text, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "").trim().toLowerCase(Locale.ROOT); }
    public static boolean downloaded(Context context, String id, boolean recorded) {
        if (!recorded) { return false; }
        try {
            Object index = PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "index", context); Object entry = PlaybackReflect.call(index, "get", id);
            if (entry != null) {
                File file = new File(String.valueOf(PlaybackReflect.call(entry, "getPath")));
                if (file.isFile() && file.length() > 0) { return true; }
            }
            return DownloadRecognition.findMatchForId(context, id) != null;
        } catch (Throwable ignored) { return recorded; }
    }
    public static String savedPath(Context context, Object song, String existing) {
        if (existing != null || song == null) { return existing; }
        try {
            String id = String.valueOf(PlaybackReflect.call(song, "getSpotifyTrackId"));
            if (id.matches("[A-Za-z0-9]{22}")) {
                Iterable<?> entries = (Iterable<?>) PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "getIndexedDownloadEntries", context);
                for (Object entry : entries) {
                    Object saved = PlaybackReflect.call(entry, "getFirst");
                    if (!id.equals(PlaybackReflect.call(saved, "getSpotifyTrackId"))) { continue; }
                    File file = new File(String.valueOf(PlaybackReflect.call(entry, "getSecond"))); if (file.isFile() && file.length() > 0) { return file.getAbsolutePath(); }
                }
            }
            boolean allowSync = android.os.Looper.myLooper() != android.os.Looper.getMainLooper();
            String recognized = DownloadRecognition.recognizedPath(context, song, null, allowSync);
            if (recognized != null && !recognized.isEmpty()) {
                File file = new File(recognized);
                if (file.isFile() && file.length() > 0 && file.canRead()) { return file.getAbsolutePath(); }
            }
        } catch (Throwable ignored) { }
        return existing;
    }
    public static boolean unavailable(Context context) {
        PlaybackOfflineNetwork.install(context); if (!PlaybackOfflineNetwork.offline()) { return false; }
        new Handler(Looper.getMainLooper()).post(() -> Lang.toast(context, "This track isn't downloaded. Connect to play it, or choose a saved track.", Toast.LENGTH_LONG).show());
        try { ProtectedDiagnostics.record(context, "Offline selection has no saved audio; network provider retries skipped"); } catch (Throwable ignored) { }
        return true;
    }
}
