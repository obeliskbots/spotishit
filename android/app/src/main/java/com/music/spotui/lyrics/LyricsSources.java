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

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.lockscreen.LockGlowPublisher;
import com.music.spotui.net.ActiveNetwork;
import com.music.spotui.stream.LyricsProviders;
import com.music.spotui.stream.LyricsSwitches;
import com.music.spotui.stream.PluginLyricsBridge;
import com.music.spotui.ui.widget.SpotishitWidgets;
import java.util.List;
import org.json.JSONObject;

/**
 * The lyrics sources and the app state a lookup uses. Each method calls the real source; unit tests
 * replace {@link SpicyData#sources} to answer, wait or fail on their own terms.
 */
class LyricsSources {
    boolean online(Context context) {
        ConnectivityManager cm =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities caps = cm == null ? null : ActiveNetwork.capabilities(cm);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    /** Whether the app is in front with the screen on. */
    boolean front() {
        return SpicyPerformance.analyze();
    }

    SongsModel selectedSong() {
        return PlayingTrack.selectedSong();
    }

    JSONObject imported(Context context, String spotifyId) {
        return LyricsImport.parsed(context, spotifyId);
    }

    /** Whether the listener still allows the source that {@code data} came from. */
    boolean allowed(JSONObject data) {
        return LyricsSwitches.allowed(data);
    }

    String clientKey(Context context) {
        return SpicyCatalog.clientKey(context);
    }

    JSONObject catalog(String spotifyId, String clientKey) throws Exception {
        return LyricsRequests.catalog(spotifyId, clientKey);
    }

    JSONObject providers(
            String spotifyId, String title, String artist, String album, long duration)
            throws Exception {
        return LyricsProviders.fetch(spotifyId, title, artist, album, duration);
    }

    /** Whether public sources asked by {@link #providers} are still running. */
    boolean asking(String spotifyId) {
        return LyricsProviders.asking(spotifyId);
    }

    /** The best of the public sources after at most {@code waitMs} more. */
    JSONObject later(String spotifyId, long waitMs) throws Exception {
        return LyricsProviders.later(spotifyId, waitMs);
    }

    boolean hasExtensions() {
        return PluginLyricsBridge.hasEnabledLyricsProvider();
    }

    JSONObject extensions(
            String spotifyId, String title, String artist, String album, long duration,
            boolean start, List<String> omitted)
            throws Exception {
        return PluginLyricsBridge.fetchLyricsJson(
                spotifyId, title, artist, album, duration, start, omitted);
    }

    JSONObject spotify(Context context, String spotifyId) throws Exception {
        return LyricsRequests.spotify(context, spotifyId);
    }

    /** LRCLIB by name and length, then its search when that has no line timing. */
    JSONObject lrclib(String title, String artist, String album, long duration)
            throws Exception {
        JSONObject candidate;
        try {
            candidate = LyricsRequests.lrclib(title, artist, album, duration);
        } catch (Exception error) {
            candidate = null;
            SpicyData.warn("LRCLIB lookup failed", error);
        }
        if (SpicyCatalog.quality(candidate) < 200) {
            try {
                JSONObject searched = LyricsProviders.lrclibSearch(title, artist, duration);
                if (LyricsProviders.better(searched, candidate)) candidate = searched;
            } catch (Exception error) {
                SpicyData.warn("LRCLIB search failed", error);
            }
        }
        return candidate;
    }

    void surfaces(Context context, String spotifyId, String title, String artist) {
        notifySurfaces(context, spotifyId, title, artist);
    }

    /**
     * Tells the home screen widget and the lock screen lyrics that better lyrics were stored, so
     * they ask again through their own current-track request when the track is still playing.
     */
    private static void notifySurfaces(
            Context context, String spotifyId, String title, String artist) {
        SpicyData.MAIN.post(() -> {
            try {
                boolean current = spotifyId.isEmpty()
                        ? PlayingTrack.displayedReady(title, artist)
                        : spotifyId.equals(PlayingTrack.currentId());
                if (!current) return;
                SpotishitWidgets.INSTANCE.lyricsStored(context);
                LockGlowPublisher.INSTANCE.lyricsStored();
            } catch (Throwable error) {
                SpicyData.warn("Lyrics surfaces not told", error);
            }
        });
    }
}
