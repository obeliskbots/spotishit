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

import java.util.ArrayList;
import java.util.List;

/**
 * Edits the part of the play queue that follows the songs added by hand ("Next from" the playlist
 * or album): moving and removing rows. Rows added by hand are edited through {@link PlaybackQueue}.
 */
public final class QueueActions {
    private QueueActions() { }

    /**
     * Moves the queue row at [from] to [to]. Both positions must come after the song playing.
     * Returns true when the queue changed.
     */
    @SuppressWarnings("unchecked")
    public static boolean moveUpcoming(int from, int to) {
        try {
            Object state = PlaybackQueue.state(null);
            if (state == null || from == to) return false;
            if (PlaybackQueue.active(state)) return PlaybackQueue.move(state, from, to);
            List<Object> songs = new ArrayList<>((List<Object>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue")));
            int current = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue();
            if (from <= current || to <= current || from >= songs.size() || to >= songs.size()) return false;
            songs.add(to, songs.remove(from));
            Object context = PlaybackReflect.value(PlaybackReflect.call(state, "getSpotifyPlaybackContext"));
            PlaybackReflect.call(state, "updateQueue", songs, context);
            try { PlaybackReflect.stat("com.music.spotui.play.LocalShuffle", "adopt", songs); } catch (Throwable ignored) { }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Removes [song] at queue position [position]. Returns true when it was removed. */
    public static boolean removeUpcoming(Object song, int position) {
        return PlaybackQueue.removeAt(null, song, position);
    }
}
