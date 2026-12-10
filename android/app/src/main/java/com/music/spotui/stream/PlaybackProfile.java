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

import android.app.Application;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

/** Framework component for playback profile. */
public final class PlaybackProfile {
    private static boolean initialized;
    private static int owners;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable EXIT = () -> {
        if (!secondaryProcess() || owners != 0) { return; }
        if (!lyricsProcess()) {
            try { android.webkit.CookieManager.getInstance().flush(); }
            catch (Throwable error) { android.util.Log.w("SpicyMemory", "Authentication cookie flush unavailable", error); return; }
        }
        android.util.Log.i("SpicyMemory", lyricsProcess() ? "Hidden lyric process released; main process stays WebView-free" : "Finished authentication process released; playback stays in main process");
        android.os.Process.killProcess(android.os.Process.myPid());
    };
    private PlaybackProfile() { }
    public static boolean secondaryProcess() {
        return Build.VERSION.SDK_INT >= 28 && (Application.getProcessName().endsWith(":spotify_playback_auth") || lyricsProcess());
    }
    public static boolean lyricsProcess() {
        return Build.VERSION.SDK_INT >= 28 && Application.getProcessName().endsWith(":spotishit_lyrics");
    }
    public static synchronized void initialize() {
        if (!secondaryProcess() || initialized) { return; }
        WebView.setDataDirectorySuffix(lyricsProcess() ? "spotishit_lyrics" : "spotify_playback"); initialized = true;
    }
    static void require() {
        if (!secondaryProcess()) { throw new IllegalStateException("Separate Spotify browser profile required"); }
        initialize();
    }
    public static void acquire() {
        if (!secondaryProcess()) { return; }
        owners++; MAIN.removeCallbacks(EXIT);
    }
    public static void release() {
        if (!secondaryProcess() || owners == 0) { return; }
        if (--owners == 0) { MAIN.postDelayed(EXIT, lyricsProcess() ? 3000L : 8000L); }
    }
}
