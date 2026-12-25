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
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoSession;

/**
 * The app's side of the web player engine, which an approved plugin provides. The plugin installs a
 * {@link Delegate}; the static methods below pass each question or command of the app on to it.
 * Without a plugin they do nothing and give the answer that leaves the web route unused.
 */
public final class FirefoxEngineRuntime {
    /** What the engine of the plugin does for the app. Plugins implement every method. */
    public interface Delegate {
        /** A number that grows whenever the engine's playback clock has moved since the start. */
        long startProgressSerial();

        /** Whether the engine plays, or is about to play, the current item. */
        boolean active();

        /** The position in the item, in milliseconds. */
        long position();

        /** Whether the sound that the page makes now may count as playback. */
        boolean outputAllowed();

        /** Whether the item that the engine reports is the one that was asked for. */
        boolean mediaEvidenceMatches();

        /**
         * Whether [command] for the item [id] may be sent to the page now.
         *
         * @param guard the app's own rules for this, which the engine may ask
         * @param pageKind what the open page shows, such as "track"; [pageId] is its id
         * @param controls whether the page has its playback controls
         */
        boolean canDispatch(
                Object guard,
                String command,
                String id,
                String pageKind,
                String pageId,
                boolean controls);

        /** Arranges for another attempt when the item [id] does not start. */
        void scheduleRecovery(String id);

        /** Pauses the engine. Returns false when it is not the one that plays. */
        boolean pause();

        /**
         * Plays a track. Returns false when the engine leaves it to the page.
         *
         * @param contextKind what the track is played from, such as "playlist"; [contextId] is its
         *     id, [index] the track's place in it and [size] the number of its tracks
         */
        boolean selectTrack(
                String id,
                String title,
                String artist,
                long duration,
                String contextKind,
                String contextId,
                int index,
                int size);

        /** Like {@link #selectTrack}, for an episode of a podcast. */
        boolean selectEpisode(String id, String title, String artist, long duration);

        /** Tells the engine that the app's own player was given the next item. */
        void nativeSelection();

        /** Whether the track [trackId] is to be opened by itself, without the list it is in. */
        boolean direct(String trackId);

        /** Called before the page is used, so that an idle engine is ready again. */
        void wake();

        /** Goes on playing. Returns false when the engine has nothing to go on with. */
        boolean resume();

        /** Moves to [position], in milliseconds. Returns false when the engine does not play. */
        boolean seek(long position);

        /** Whether the item that was asked for can start without another page being opened. */
        boolean canPlayInPlace();

        /** Whether every track is to be opened by itself. */
        boolean directOnly();

        /** Not asked by the app; part of the surface that plugins implement. */
        boolean openNativePlayer();

        /** Whether the song [query] should be tried once more after it failed. */
        boolean shouldRetry(Context context, String query);

        /** The context to start the engine with, given the app's own. */
        Context runtimeContext(Context context);

        /** Not asked by the app; part of the surface that plugins implement. */
        JSONObject catalogRequest(JSONObject request);

        /** Not asked by the app; part of the surface that plugins implement. */
        void completeCatalogRequest(JSONObject response);

        /** Notes that the content blocker of the engine was set to its defaults. */
        void markUBlockDefaultsReset(Context context);

        /** Whether the content blocker is still to be set to its defaults. */
        boolean shouldResetUBlockDefaults(Context context);
    }

    private static volatile Delegate delegate;

    private FirefoxEngineRuntime() {}

    /** Installs engine services from the approved plugin; null disables the web route. */
    public static void install(Delegate value) {
        delegate = value;
    }

    /** Whether a plugin provides the engine now. */
    public static boolean isInstalled() {
        return delegate != null;
    }

    /** Installs the engine session factory in the core Gecko compatibility types. */
    public static void installSessionFactory(GeckoSession.EngineFactory factory) {
        GeckoSession.setEngineFactory(factory);
    }

    public static long startProgressSerial() {
        Delegate engine = delegate;
        return engine == null ? 0L : engine.startProgressSerial();
    }

    public static boolean active() {
        Delegate engine = delegate;
        return engine != null && engine.active();
    }

    public static long position() {
        Delegate engine = delegate;
        return engine == null ? 0L : engine.position();
    }

    public static boolean outputAllowed() {
        Delegate engine = delegate;
        return engine == null || engine.outputAllowed();
    }

    public static boolean mediaEvidenceMatches() {
        Delegate engine = delegate;
        return engine != null && engine.mediaEvidenceMatches();
    }

    public static boolean canDispatch(
            Object guard,
            String command,
            String id,
            String pageKind,
            String pageId,
            boolean controls) {
        Delegate engine = delegate;
        return engine != null && engine.canDispatch(guard, command, id, pageKind, pageId, controls);
    }

    public static void scheduleRecovery(String id) {
        Delegate engine = delegate;
        if (engine != null) {
            engine.scheduleRecovery(id);
        }
    }

    public static boolean pause() {
        Delegate engine = delegate;
        return engine != null && engine.pause();
    }

    public static boolean selectTrack(
            String id,
            String title,
            String artist,
            long duration,
            String contextKind,
            String contextId,
            int index,
            int size) {
        Delegate engine = delegate;
        return engine != null
                && engine.selectTrack(
                        id, title, artist, duration, contextKind, contextId, index, size);
    }

    public static boolean selectEpisode(String id, String title, String artist, long duration) {
        Delegate engine = delegate;
        return engine != null && engine.selectEpisode(id, title, artist, duration);
    }

    public static void nativeSelection() {
        Delegate engine = delegate;
        if (engine != null) {
            engine.nativeSelection();
        }
    }

    public static boolean direct(String id) {
        Delegate engine = delegate;
        return engine != null && engine.direct(id);
    }

    public static void wake() {
        Delegate engine = delegate;
        if (engine != null) {
            engine.wake();
        }
    }

    public static boolean resume() {
        Delegate engine = delegate;
        return engine != null && engine.resume();
    }

    public static boolean seek(long position) {
        Delegate engine = delegate;
        return engine != null && engine.seek(position);
    }

    public static boolean canPlayInPlace() {
        Delegate engine = delegate;
        return engine != null && engine.canPlayInPlace();
    }

    public static boolean directOnly() {
        Delegate engine = delegate;
        return engine != null && engine.directOnly();
    }

    public static boolean shouldRetry(Context context, String query) {
        Delegate engine = delegate;
        return engine != null && engine.shouldRetry(context, query);
    }

    public static Context runtimeContext(Context context) {
        Delegate engine = delegate;
        return engine == null ? context : engine.runtimeContext(context);
    }

    public static void markUBlockDefaultsReset(Context context) {
        Delegate engine = delegate;
        if (engine != null) {
            engine.markUBlockDefaultsReset(context);
        }
    }

    public static boolean shouldResetUBlockDefaults(Context context) {
        Delegate engine = delegate;
        return engine == null || engine.shouldResetUBlockDefaults(context);
    }
}
