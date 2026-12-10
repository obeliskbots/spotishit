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
package com.music.spotui.webengine;

import android.content.Context;
import org.mozilla.geckoview.GeckoSession;
import org.json.JSONObject;

/** Core delegate surface for engine operations owned by the approved Firefox plugin. */
public final class FirefoxEngineRuntime {
    public interface Delegate {
        long startProgressSerial();
        boolean active();
        long position();
        boolean outputAllowed();
        boolean mediaEvidenceMatches();
        boolean canDispatch(Object guard, String command, String id, String pageKind, String pageId, boolean controls);
        void scheduleRecovery(String id);
        boolean pause();
        boolean selectTrack(String id, String title, String artist, long duration, String contextKind, String contextId, int index, int size);
        boolean selectEpisode(String id, String title, String artist, long duration);
        void nativeSelection();
        boolean direct(String trackId);
        void wake();
        boolean resume();
        boolean seek(long position);
        boolean canPlayInPlace();
        boolean directOnly();
        boolean openNativePlayer();
        boolean shouldRetry(Context context, String query);
        Context runtimeContext(Context context);
        JSONObject catalogRequest(JSONObject request);
        void completeCatalogRequest(JSONObject response);
        void markUBlockDefaultsReset(Context context);
        boolean shouldResetUBlockDefaults(Context context);
    }

    private static volatile Delegate delegate;

    private FirefoxEngineRuntime() { }

    /** Installs engine services from the approved plugin; null disables the web route. */
    public static void install(Delegate value) { delegate = value; }
    public static boolean isInstalled() { return delegate != null; }

    /** Installs the engine session factory in the core Gecko compatibility types. */
    public static void installSessionFactory(GeckoSession.EngineFactory factory) {
        GeckoSession.setEngineFactory(factory);
    }

    public static long startProgressSerial() { Delegate d = delegate; return d == null ? 0L : d.startProgressSerial(); }
    public static boolean active() { Delegate d = delegate; return d != null && d.active(); }
    public static long position() { Delegate d = delegate; return d == null ? 0L : d.position(); }
    public static boolean outputAllowed() { Delegate d = delegate; return d == null || d.outputAllowed(); }
    public static boolean mediaEvidenceMatches() { Delegate d = delegate; return d != null && d.mediaEvidenceMatches(); }
    public static boolean canDispatch(Object guard, String command, String id, String pageKind, String pageId, boolean controls) {
        Delegate d = delegate; return d != null && d.canDispatch(guard, command, id, pageKind, pageId, controls);
    }
    public static void scheduleRecovery(String id) { Delegate d = delegate; if (d != null) d.scheduleRecovery(id); }
    public static boolean pause() { Delegate d = delegate; return d != null && d.pause(); }
    public static boolean selectTrack(String id, String title, String artist, long duration, String contextKind, String contextId, int index, int size) {
        Delegate d = delegate; return d != null && d.selectTrack(id, title, artist, duration, contextKind, contextId, index, size);
    }
    public static boolean selectEpisode(String id, String title, String artist, long duration) {
        Delegate d = delegate; return d != null && d.selectEpisode(id, title, artist, duration);
    }
    public static void nativeSelection() { Delegate d = delegate; if (d != null) d.nativeSelection(); }
    public static boolean direct(String id) { Delegate d = delegate; return d != null && d.direct(id); }
    public static void wake() { Delegate d = delegate; if (d != null) d.wake(); }
    public static boolean resume() { Delegate d = delegate; return d != null && d.resume(); }
    public static boolean seek(long position) { Delegate d = delegate; return d != null && d.seek(position); }
    public static boolean canPlayInPlace() { Delegate d = delegate; return d != null && d.canPlayInPlace(); }
    public static boolean directOnly() { Delegate d = delegate; return d != null && d.directOnly(); }
    public static boolean openNativePlayer() { Delegate d = delegate; return d != null && d.openNativePlayer(); }
    public static boolean shouldRetry(Context context, String query) { Delegate d = delegate; return d != null && d.shouldRetry(context, query); }
    public static Context runtimeContext(Context context) { Delegate d = delegate; return d == null ? context : d.runtimeContext(context); }
    public static JSONObject catalogRequest(JSONObject request) { Delegate d = delegate; return d == null ? null : d.catalogRequest(request); }
    public static void completeCatalogRequest(JSONObject response) { Delegate d = delegate; if (d != null) d.completeCatalogRequest(response); }
    public static void markUBlockDefaultsReset(Context context) { Delegate d = delegate; if (d != null) d.markUBlockDefaultsReset(context); }
    public static boolean shouldResetUBlockDefaults(Context context) { Delegate d = delegate; return d == null || d.shouldResetUBlockDefaults(context); }
}
