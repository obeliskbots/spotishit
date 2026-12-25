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

import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;

/** Decides whether the now-playing state may show a song as playing. */
public final class PlaybackTransport {
    private PlaybackTransport() { }

    /**
     * Whether the song [id] is really playing when [requested] asks to show it so: the output holds
     * that song and has started it. Until then the state shows the song as preparing. A song whose video
     * is being started beside it plays on.
     */
    public static boolean playing(CurrentSongState state, boolean requested, int id) {
        SongPlayer player = SongPlayer.INSTANCE;
        if (player.soundsBesideVideo(id)) return true;
        if (!requested) return false;
        Boolean holdsSong = player.outputHoldsSong(id);
        if (holdsSong == null) return false;
        boolean actual = holdsSong && player.isPlaying() && !player.isPreparingSpotifyPlayback();
        if (actual || state.getSongId().getValue() != id) state.updatePreparingState(!actual);
        return actual;
    }

    /** {@link #playing} for the state's current song. */
    public static boolean observed(CurrentSongState state, boolean actual) {
        return playing(state, actual, state.getSongId().getValue());
    }
}
