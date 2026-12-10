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
import android.os.Looper;

/** Framework component for playback download auth. */
public final class PlaybackDownloadAuth {
    private PlaybackDownloadAuth() { }
    private static volatile boolean nativeIntent;
    public static boolean active() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                Object player = PlaybackReflect.field(Class.forName("com.music.spotui.di.SongPlayer"), "player");
                nativeIntent = player != null && Boolean.TRUE.equals(PlaybackReflect.call(player, "getPlayWhenReady"));
            } catch (Throwable error) { nativeIntent = false; }
        }
        boolean playing = nativeIntent;
        return com.music.spotui.lyrics.SpicyPerformance.analyze()
                || ProviderBridge.current().browserActive() || playing;
    }
    static String streamSnapshot() {
        return active() ? snapshot() : PlaybackAccounts.bearer();
    }
    public static String snapshot() {
        Context context = PlaybackAccounts.context();
        String bearer = PlaybackAccounts.bearer();
        if (context != null && PlaybackAccounts.configured() && bearer.isEmpty()) {
            String epoch = PlaybackAccounts.epoch();
            PlaybackAccounts.ensure(context, () -> PlaybackAccounts.configured() && epoch.equals(PlaybackAccounts.epoch()), value -> { });
        }
        return bearer;
    }
    public static String worker(Object supplied, String offered, long downloadEpoch) {
        if (!(supplied instanceof Context)) { return ""; }
        Context context = (Context) supplied; PlaybackAccounts.install(context);
        boolean secondary = PlaybackAccounts.configured(); String epoch = PlaybackAccounts.epoch();
        if (!current(downloadEpoch)) { return ""; }
        if (!secondary) { return offered == null ? "" : offered.trim(); }
        try {
            if (!PlaybackAccounts.fresh()) {
                if (Looper.myLooper() == Looper.getMainLooper() || !PlaybackAccounts.await(context,
                        () -> current(downloadEpoch) && PlaybackAccounts.configured() && epoch.equals(PlaybackAccounts.epoch()))) {
                    ProtectedDiagnostics.record(context, "Spotify download playback account needs sign-in"); return "";
                }
            }
            if (!current(downloadEpoch) || !PlaybackAccounts.configured() || !epoch.equals(PlaybackAccounts.epoch())) { return ""; }
            String bearer = PlaybackAccounts.bearer();
            ProtectedDiagnostics.record(context, bearer.isEmpty() ? "Spotify download playback session unavailable"
                    : "Spotify download uses the selected playback account");
            return bearer;
        } catch (InterruptedException error) { Thread.currentThread().interrupt(); return ""; }
        catch (Throwable error) { ProtectedDiagnostics.record(context, "Spotify download account preparation failed=" + error.getClass().getSimpleName()); return ""; }
    }
    private static boolean current(long epoch) {
        return ProviderBridge.current().downloadCurrent(epoch);
    }
}
