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
import android.widget.LinearLayout;
import java.io.File;
import java.util.List;
import org.json.JSONObject;

/** Entry points for optional source, download, and playback services. */
public interface ProviderBridge {
    /**
     * Returns the bridge installed by the plugin host, or the unavailable defaults when no host
     * has been started in this process.
     */
    static ProviderBridge current() {
        ProviderBridge installed = Installed.bridge;
        return installed != null ? installed : Unavailable.INSTANCE;
    }

    /**
     * Installs the bridge that [current] returns. Called once the plugin host is ready.
     *
     * @param bridge the bridge to install
     */
    static void install(ProviderBridge bridge) { Installed.bridge = bridge; }

    /** Holds the installed bridge for the process. */
    final class Installed {
        private static volatile ProviderBridge bridge;
        private Installed() { }
    }

    default boolean begin(String provider, Context context, String query, Object song, long token) { return false; }
    default boolean available(String provider, Context context) { return false; }
    default void selected(Context context, String query) { }
    default void next(Context context, Object queue, int id) { }
    default boolean browserActive() { return false; }
    default boolean clockPlaying(boolean playing) { return playing; }
    /**
     * Reports whether the media notification should show the web player as playing. A connected
     * download plugin may report its own active session; without one, the web player's state is used.
     */
    default boolean notificationPlaying(boolean playing) { return playing; }
    /**
     * Adjusts a packed theme colour while a connected local-playback plugin is active (the shipped
     * app darkens the highlight colour in that state). Without such a plugin the colour is unchanged.
     */
    default long accentColor(long packed) { return packed; }
    /**
     * Returns the title view that a connected Connect plugin draws for the mini player, or null when
     * no plugin provides one. The caller then draws its own title text.
     *
     * @param context the context that will host the returned view
     * @param title the current song title
     */
    default android.view.View miniConnectTitle(Context context, String title) { return null; }
    /**
     * Returns the artist view that a connected Connect plugin draws for the mini player, or null when
     * no plugin provides one. The caller then draws its own artist text.
     *
     * @param context the context that will host the returned view
     * @param artist the current artist line
     */
    default android.view.View miniConnectArtist(Context context, String artist) { return null; }
    /**
     * Returns the Connect device glyph that a connected Connect plugin draws for the mini player's
     * action row, or null when no plugin provides one. The row then shows no glyph.
     *
     * @param context the context that will host the returned view
     */
    default android.view.View miniConnectIcon(Context context) { return null; }
    /**
     * Combines a freshly fetched Liked Songs page with the cached list. A connected download plugin
     * may keep songs it saved that the library service does not return yet; without one the fresh
     * list is used unchanged.
     */
    default List<?> mergeLikedSongs(List<?> fresh, List<?> cached) { return fresh; }
    /**
     * Opens the alternative-source picker of a connected source plugin for the current song, with the
     * user's current choice (or null). Without such a plugin nothing is shown.
     */
    default void openSourcePicker(Object currentAlternative) { }
    /**
     * Returns a connected source plugin's display label for a playing source, or null when the
     * plugin does not own that source. Without such a plugin the caller keeps its own label.
     */
    default String displayLabel(String source) { return null; }
    /**
     * Sends a catalog request to the connected playback-account provider first. Returns that
     * provider's response, or null when no provider is connected, so the caller uses its own request.
     */
    default org.json.JSONObject primaryCatalog(org.json.JSONObject request) { return null; }
    /**
     * Lets a connected source plugin wrap the media data source chain. Returns null when no plugin
     * wraps it, so the caller keeps its own data source factory.
     */
    default androidx.media3.datasource.DataSource.Factory wrapMediaSource(androidx.media3.datasource.DataSource.Factory upstream) { return null; }
    /** Resolves a lossless audio item for a track through a connected source plugin, or null. */
    default Lossless losslessTrack(String spotifyId, String isrc, String albumId) { return null; }
    /** Whether a connected source plugin currently offers lossless audio. */
    default boolean losslessAvailable() { return false; }
    /** Asks a connected source plugin to save a lossless stream into the given file. */
    default boolean losslessDashSave(String url, File tmpFile) { return false; }
    /** Whether downloads are currently permitted. Allowed unless a connected plugin restricts them. */
    default boolean downloadAllowed() { return true; }
    /** Tells a connected download plugin whether the current playback is from a local file. */
    default void localPlayback(boolean local) { }
    /** A lossless audio item returned by a source plugin: URL, display label, quality tag and container. */
    final class Lossless {
        public final String url;
        public final String label;
        public final String quality;
        public final String container;

        public Lossless(String url, String label, String quality, String container) {
            this.url = url;
            this.label = label;
            this.quality = quality;
            this.container = container;
        }
    }
    /**
     * Offers one visible Search result to a connected stream plugin, so that the plugin can start
     * warming its stream for that track. Only Spotify track results are meant to be offered; the
     * implementation decides what to do with the rest.
     */
    default void searchRow(Context context, String uri, String id, String title, String artists, String album, int durationMs) { }
    default void prefetch(List<?> songs, Context context, boolean urgent) { }
    default Object prepareIntro(Context context, String query, Object song) { return null; }
    default Object intro(String query) { return null; }
    default boolean introUnavailable(String query) { return true; }
    default boolean pruneIntro(File file) { return false; }
    default void discardIntro(String query, Object session) { }
    default boolean streamHolds(String id) { return false; }
    default boolean webFirst(Context context, String query) { return false; }
    default void showDevices(android.app.Activity owner) { }
    default void appendSettings(String provider, Context context, LinearLayout column) { }
    default boolean download(Context context, Object song, Object callback) { return false; }
    /**
     * Returns the current download cancellation epoch. Without a connected download plugin nothing
     * cancels downloads, so the epoch stays at zero.
     */
    default long downloadEpoch() { return 0L; }
    /**
     * Reports whether a download started under [epoch] is still current. Without a connected
     * download plugin no download is cancelled, so every epoch is current.
     */
    default boolean downloadCurrent(long epoch) { return true; }

    /**
     * Asks the connected web-player plugin to record the item the page made current
     * so the download plugin can prepare it.
     *
     * @param context application context used by the download plugin
     */
    default void autoDownloadCurrent(Context context) { }

    /**
     * Answers a named operation that the built-in Direct save calls through [NbStream#legacy]. The
     * cancellation check always reports the download as current, because this build has no
     * cancellation source, and the completion callback is delivered to the caller. A connected
     * download plugin may override this method to answer other names; any name without a built-in
     * answer returns null.
     */
    default Object downloadOperation(String name, Class<?>[] types, Object... arguments) {
        if ("isDownloadEpochCurrent".equals(name)) return Boolean.TRUE;
        if ("runFfmpeg".equals(name) && arguments != null && arguments.length == 1 && arguments[0] instanceof String) {
            return Boolean.valueOf(FfmpegRun.run((String) arguments[0]));
        }
        if ("complete".equals(name) && arguments != null && arguments.length == 2) {
            try {
                DownloadReuse.complete(arguments[0], Boolean.TRUE.equals(arguments[1]));
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }
    default void capture(JSONObject event) { }

    /**
     * Asks the connected web-player plugin to answer the browser API request in this message.
     *
     * @param message the decoded request from the page
     */
    default void completeBrowserApi(JSONObject message) { }

    default void pushConfiguration() { }
    default void syncStarted(Context context) { }
    default void sessionEvent(Object session, String event, boolean wasReady) { }

    /** Provides the unavailable responses before plugin host integration. */
    final class Unavailable implements ProviderBridge {
        private static final ProviderBridge INSTANCE = new Unavailable();
        private Unavailable() { }
    }
}
