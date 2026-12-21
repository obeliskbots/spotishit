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

/** Routes playback session events to the optional playback service. */
public final class NbStream {
    /**
     * Legacy state the frozen playback classes reach by name through {@code PlaybackReflect}: the
     * lock they hold while reading the failure records, and the failure records the former native
     * streamer kept. The map stays empty in this build because the streaming sessions are tracked
     * by {@link NativePrefetch} instead, but the fields keep the shipped shape so those lookups
     * resolve.
     */
    private static final Object LOCK = new Object();
    private static final java.util.Map<String, Object> FAILED_UNTIL = new java.util.HashMap<>();

    private NbStream() { }

    /**
     * Returns the label shown for a playing source. A connected source plugin may claim the
     * source with its own name, the built-in streamer keeps "Spotify", and the web player is
     * reported as "Firefox". The playback-cache copy of the current request is reported as
     * "Cached". Any other source keeps the label it was given.
     */
    public static String label(String source) {
        if (source == null) return null;
        String cached = com.music.spotui.di.SongPlayer.INSTANCE.displaySourceLabel(source);
        if (cached != null) return cached;
        String claimed = ProviderBridge.current().displayLabel(source);
        if (claimed != null) return claimed;
        String nativeLabel = NativePrefetch.label(source);
        if (nativeLabel != null) return nativeLabel;
        return "Spotify".equals(source) ? "Firefox" : source;
    }

    static String bearer() { return PlaybackDownloadAuth.streamSnapshot(); }

    static String versionName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException error) {
            return "1.3.2";
        }
    }

    static Object call(Object target, String name) throws Exception {
        return target.getClass().getMethod(name).invoke(target);
    }

    /**
     * Runs a named operation that the protected playback path needs. The content address
     * lookup ({@code resolveCdn} with four string arguments) is answered by
     * {@link StorageResolve}; every other name is handed to the connected download
     * provider through {@link ProviderBridge}.
     */
    static Object legacy(String name, Class<?>[] types, Object... args) throws Exception {
        if ("resolveCdn".equals(name) && types != null && types.length == 4
                && types[0] == String.class && types[1] == String.class
                && types[2] == String.class && types[3] == String.class) {
            try {
                return StorageResolve.cdn((String) args[0], (String) args[1], (String) args[2], (String) args[3]);
            } catch (Exception error) {
                android.util.Log.w("StorageResolve", "content address lookup failed: " + error.getClass().getSimpleName());
                throw error;
            }
        }
        return ProviderBridge.current().downloadOperation(name, types, args);
    }

    static long requireBrowser(Context context, String query, String trackId) {
        return -1L;
    }

    static boolean browserRequestCurrent(String query, long token) { return false; }

    static void setPreparing(boolean value) {
        FrameworkTasks.MAIN.post(() -> {
            try {
                Object state = PlaybackReflect.field(Class.forName("com.music.spotui.di.SongPlayer"), "boundState");
                if (state != null) PlaybackReflect.call(state, "updatePreparingState", value);
            } catch (Exception ignored) { }
            // A Direct start or seek can finish after the player already reported ready (its
            // licence arrived later), so a seek waiting to be saved is offered the settled
            // position here as well (see ResumePoint.playerReady).
            if (!value) com.music.spotui.di.ResumePoint.playerReady();
        });
    }

    static void onDone(StreamSession session) { ProviderBridge.current().sessionEvent(session, "done", false); }
    static void onReady(StreamSession session) { ProviderBridge.current().sessionEvent(session, "ready", true); }
    static void onFailed(StreamSession session, boolean wasReady) {
        ProviderBridge.current().sessionEvent(session, "failed", wasReady);
    }
}
