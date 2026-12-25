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

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.play.LocalShuffle;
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
    public static boolean moveUpcoming(int from, int to) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        if (state == null || from == to) return false;
        if (PlaybackQueue.active(state)) return PlaybackQueue.move(state, from, to);
        List<SongsModel> before = state.getQueue().getValue();
        List<SongsModel> songs = new ArrayList<>(before);
        int current = state.getSongIndex().getValue();
        if (from <= current || to <= current || from >= songs.size() || to >= songs.size()) return false;
        songs.add(to, songs.remove(from));
        state.updateQueue(songs, state.getSpotifyPlaybackContext().getValue());
        LocalShuffle.replacedList(before, state.getQueue().getValue());
        return true;
    }

    /** Removes [song] at queue position [position]. Returns true when it was removed. */
    public static boolean removeUpcoming(SongsModel song, int position) {
        return PlaybackQueue.removeAt(null, song, position);
    }
}
