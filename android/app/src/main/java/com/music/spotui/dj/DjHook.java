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

/** Framework component for dj hook. */
public final class DjHook {
    private static Object queue;
    private DjHook() {
    }

    public static void adopt(Object owned) { queue = owned; }
    static boolean foreignQueue(Object current) { return queue != null && current != null && current != queue; }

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

    public static void song(Object state, int id) {
        try {
            DjEngine engine = DjEngine.peek();
            if (engine != null && engine.active) {
                Object current = DjReflect.value(DjReflect.call(state, "getQueue"));
                if (foreignQueue(current)) { queue = null; engine.stop(); return; }
                engine.onSong(state, id);
            } else queue = null;
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "hook failed " + error);
        }
    }
}
