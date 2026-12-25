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
import com.music.spotui.di.SpotifyPlaybackContext;
import java.util.List;

/** What plays at the moment. */
final class PlayingSong {
    /** Where {@link #inQueue} found the current song last. */
    private static volatile List<?> lastQueue;

    private static volatile long lastId = Long.MIN_VALUE;
    private static volatile int lastIndex = -1;

    /** The key of the song, or null when nothing plays. */
    String track;

    String title = "";
    String artist = "";
    String album = "";

    /** The key of the list that plays, or null; {@link #contextKind} is its name. */
    String context;

    String contextKind;

    static PlayingSong now() {
        PlayingSong now = new PlayingSong();
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        if (state == null) return now;
        SongsModel song = inQueue(state, 0);
        if (song != null) {
            now.title = song.getTitle();
            now.artist = song.getSinger();
            now.album = song.getAlbum();
            now.track = SongTag.trackOf(SongTag.of(song));
        }
        now.context = contextKey(state);
        now.contextKind = contextLabel(now.context);
        return now;
    }

    /**
     * The key of the playlist, album or other list that plays, or null without one and before a
     * player exists.
     */
    static String contextKey(CurrentSongState state) {
        SpotifyPlaybackContext context = state == null ? null : state.getPlayingFrom();
        if (context == null) return null;
        String kind = context.getKind();
        if (kind.isEmpty() || "null".equals(kind) || "search".equals(kind)) return null;
        return kind + ":" + context.getId();
    }

    /** What the list [key] is called, or null when it has no name of its own. */
    static String contextLabel(String key) {
        if (key == null) return null;
        if (key.startsWith("collection:")) return "Liked Songs";
        if (key.startsWith("playlist:")) return "This playlist";
        if (key.startsWith("album:")) return "This album";
        if (key.startsWith("artist:")) return "This artist";
        return null;
    }

    /**
     * The song [offset] rows after the current one in the queue of [state], or null when there is
     * none.
     */
    static SongsModel inQueue(CurrentSongState state, int offset) {
        List<SongsModel> queue = state.getQueue().getValue();
        if (queue.isEmpty()) return null;
        int id = state.getSongId().getValue();
        int index = state.getSongIndex().getValue();
        if (!isAt(queue, index, id)) index = find(queue, id);
        lastQueue = queue;
        lastId = id;
        lastIndex = index;
        int target = index + offset;
        return index < 0 || target < 0 || target >= queue.size() ? null : queue.get(target);
    }

    private static boolean isAt(List<SongsModel> queue, int index, int id) {
        return index >= 0 && index < queue.size() && queue.get(index).getId() == id;
    }

    /**
     * The row of song [id], or -1. The row from the last full search is checked first, so a long
     * queue is searched only when the current song moved.
     */
    private static int find(List<SongsModel> queue, int id) {
        int last = lastIndex;
        if (queue == lastQueue && lastId == id && isAt(queue, last, id)) return last;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getId() == id) return i;
        }
        return -1;
    }
}
