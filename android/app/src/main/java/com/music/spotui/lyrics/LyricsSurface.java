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

import android.view.View;
import org.json.JSONObject;

/**
 * A lyrics renderer drawn by the app itself rather than by the web page: the Canvas view for
 * low-memory phones and the Compose lyrics studio. {@link SpicyLyrics} feeds both the same way.
 */
public interface LyricsSurface {
    /** The view to add to the layout. */
    View view();

    /** Starts or stops drawing; inactive renderers keep their state but skip frames. */
    void setActive(boolean active);

    /** Shows [data] (Spotishit lyric JSON) for a track, or the loading or status text. */
    void setLyrics(String title, String artist, String id, JSONObject data, boolean isLoading, String status);

    /** Applies the lyrics settings (size, alignment, effects, global offset). */
    void configure(JSONObject json);

    /** Shows the lyrics catalog connection note. */
    void setCatalogConnectionState(String note, boolean connected);

    /** Supplies the artwork of the current track. */
    void setCover(SpicyArt.Entry entry);

    /** Reports the player's position, measured at [sampledAt] on the elapsed-realtime clock. */
    void setPlayback(long positionMs, long durationMs, boolean playing, boolean hasClockPlaying, boolean clockPlaying,
                     float speed, String currentTrackId, long sampledAt, long hostUptime);

    /** Restores a scroll position the listener left the lyrics at. */
    void restoreScroll(double top);

    /** Whether the renderer shows its settings, or another menu of its own, over the lyrics. */
    default boolean showsSettings() { return false; }

    /** Drops caches that can be rebuilt, while the renderer is hidden. */
    void releaseTransientMemory();

    /**
     * Tells a full-screen renderer how much of the screen the system's navigation buttons take at
     * the left, right and bottom edges, in pixels (zeros with gesture navigation or outside full
     * screen). A renderer that keeps its controls clear of them returns true and may still draw
     * its background behind them; otherwise the host pads the renderer.
     */
    default boolean setNavigationButtons(int left, int right, int bottom) { return false; }
}
