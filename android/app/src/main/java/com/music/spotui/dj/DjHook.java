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

package com.music.spotui.dj;

import android.util.Log;
import com.music.spotui.di.CurrentSongState;

/** Framework component for dj hook. */
public final class DjHook {
    /**
     * Whether the list that plays is the DJ's. Songs added by hand and moved or removed rows change
     * the queue but not the list it was started from.
     */
    private static volatile boolean ownList;
    private DjHook() {
    }

    /** The DJ has just made the queue. */
    public static void adopt() { ownList = true; }

    /** A list was started; when the DJ started it, {@link #adopt} follows. */
    public static void listStarted() { ownList = false; }

    /** Whether the queue still comes from the DJ's list. */
    public static boolean ownsList() { return ownList; }

    /** Whether the DJ is playing its list. */
    public static boolean playing() {
        DjEngine engine = DjEngine.peek();
        return ownList && engine != null && engine.active;
    }

    /** The music was started or paused: what the DJ says over it waits with it. Main thread. */
    public static void playbackChanged() {
        DjEngine engine = DjEngine.peek();
        if (engine != null && DjVoice.musicChanged()) engine.changed();
    }

    /** Returns any cached cover URL the DJ catalog already knows for Spotify track [sid], or empty. */
    public static String cachedCover(String sid) {
        if (sid == null || sid.isEmpty()) return "";
        DjEngine engine = DjEngine.peek();
        if (engine == null) return "";
        DjTrack track = engine.catalog.get(sid);
        return track != null && track.cover != null ? track.cover : "";
    }

    /** Records a newly resolved cover URL in the DJ catalog and candidate pool for [sid]. */
    public static void updateCover(String sid, String coverUrl) {
        DjEngine.updateCoverForSid(sid, coverUrl);
    }

    public static void song(CurrentSongState state, int id) {
        try {
            DjEngine engine = DjEngine.peek();
            if (engine == null || !engine.active) return;
            if (ownList) {
                engine.onSong(state, id);
            } else {
                engine.stop();
            }
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "hook failed " + error);
        }
    }
}
