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

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyWebPlayer;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What is playing, as the lyrics and their screens ask for it: the song, its queue and the
 * position.
 */
public final class PlayingTrack {
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /** What is playing, or null before the player has been given its state. */
    private static CurrentSongState state() {
        return SongPlayer.INSTANCE.currentState();
    }

    /** The title of the playing song, or an empty string. */
    static String title() {
        CurrentSongState state = state();
        return state == null ? "" : state.getTitle().getValue();
    }

    /** The artists of the playing song, or an empty string. */
    static String artist() {
        CurrentSongState state = state();
        return state == null ? "" : state.getSinger().getValue();
    }

    /** The album of the playing song, or an empty string. */
    static String album() {
        CurrentSongState state = state();
        return state == null ? "" : state.getSongAlbum().getValue();
    }

    /** The cover address of the playing song, or an empty string. */
    static String cover() {
        CurrentSongState state = state();
        return state == null ? "" : state.getCoverUri().getValue();
    }

    /** The songs of the queue, empty before the player has been given its state. */
    static List<SongsModel> queue() {
        CurrentSongState state = state();
        return state == null ? Collections.emptyList() : state.getQueue().getValue();
    }

    /**
     * The place of the playing song in {@link #queue}, or -1 before the player has been given its
     * state.
     */
    static int queueIndex() {
        CurrentSongState state = state();
        return state == null ? -1 : state.getSongIndex().getValue();
    }

    /** Whether music plays; false when a player that is being replaced cannot be asked. */
    static boolean playing() {
        try {
            return SongPlayer.INSTANCE.isPlaying();
        } catch (Throwable error) {
            return false;
        }
    }

    /** The player's position in milliseconds, or 0 when it cannot be read. */
    static long position() {
        try {
            return Math.max(0L, SongPlayer.INSTANCE.getCurrentPosition());
        } catch (Throwable error) {
            return 0L;
        }
    }

    /** The length of the playing track in milliseconds, or 0 when it is not known. */
    static long duration() {
        try {
            return Math.max(0L, SongPlayer.INSTANCE.getDuration());
        } catch (Throwable error) {
            return 0L;
        }
    }

    /**
     * The position the lyrics follow: the web player's own clock while it plays, else the player's.
     */
    public static long playbackPosition() {
        if (SongPlayer.INSTANCE.webPlaybackActive()) {
            long precise = SpicyStreamClock.position();
            return precise >= 0
                    ? precise
                    : Math.max(0L, SpotifyWebPlayer.INSTANCE.verifiedPositionMs());
        }
        return position();
    }

    /** The catalog id in {@code value}, an id or an address, or an empty string. */
    public static String id(String value) {
        return SpicyCatalog.trackId(value);
    }

    /** The catalog id of the playing song, or an empty string. */
    public static String currentId() {
        String result = id(SongPlayer.INSTANCE.getCurrentRequest());
        if (!result.isEmpty()) return result;
        SongsModel song = selectedSong();
        return song == null ? "" : songId(song);
    }

    /** The name of the source the player plays from, or an empty string. */
    public static String currentSource() {
        return SongPlayer.INSTANCE.getCurrentSource();
    }

    static SongsModel selectedSong() {
        List<SongsModel> queue = queue();
        int position = queueIndex();
        return position >= 0 && position < queue.size() ? queue.get(position) : null;
    }

    /** {@code value} for a comparison that ignores case and spacing. */
    private static String metadata(String value) {
        return value == null
                ? ""
                : SPACES.matcher(value.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /**
     * Whether {@code title} and {@code artist} name the song that plays, so its lyrics can be
     * shown.
     */
    public static boolean displayedReady(String title, String artist) {
        SongsModel song = selectedSong();
        if (song != null) return names(song, title, artist);
        String request = SongPlayer.INSTANCE.getCurrentRequest();
        int separator = request.indexOf('|');
        return separator < 0
                || metadata(request.substring(separator + 1))
                        .equals(metadata(title + " " + artist));
    }

    /** Whether {@code song} has this title and these artists, apart from case and spacing. */
    static boolean names(SongsModel song, String title, String artist) {
        return metadata(title).equals(metadata(song.getTitle()))
                && metadata(artist).equals(metadata(song.getSinger()));
    }

    /**
     * The catalog id of the playing song when it has this title and these artists, or an empty
     * string.
     */
    public static String displayedId(String title, String artist) {
        if (!displayedReady(title, artist)) return "";
        SongsModel song = selectedSong();
        return song == null ? currentId() : songId(song);
    }

    /** The length of the playing song when it has this title and these artists, or 0. */
    public static long displayedDuration(String title, String artist) {
        SongsModel song = displayedReady(title, artist) ? selectedSong() : null;
        return song == null ? 0 : Math.max(0, song.getDurationMs());
    }

    /** The catalog id of {@code song}, or an empty string. */
    public static String songId(SongsModel song) {
        for (String value :
                new String[] {
                    song.getSpotifyTrackId(), String.valueOf(song.getId()), song.getUrl()
                }) {
            String result = id(value);
            if (!result.isEmpty()) return result;
        }
        return "";
    }

    /** The player's length of {@code spotifyId} when it is the playing track, or zero. */
    static long liveDuration(String spotifyId) {
        if (spotifyId == null || spotifyId.isEmpty() || !spotifyId.equals(currentId())) return 0;
        try {
            return Math.max(0, SongPlayer.INSTANCE.getDuration());
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
