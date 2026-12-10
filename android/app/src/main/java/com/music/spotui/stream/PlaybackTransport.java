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

/** Framework component for playback transport. */
public final class PlaybackTransport {
    private PlaybackTransport() { }

    public static boolean playing(Object state, boolean requested, int id) {
        if (!requested) return false;
        try {
            Object player = PlaybackReflect.owner("com.music.spotui.di.SongPlayer");
            Object query = PlaybackReflect.field(player.getClass(), "currentRequest");
            Object song = query == null ? null : PlaybackReflect.call(player, "songForQuery", query);
            boolean exact;
            if (Boolean.TRUE.equals(PlaybackReflect.call(player, "webPlaybackActive"))) {
                String observed = com.music.spotui.di.SpotifyWebPlayer.INSTANCE.getCurrentItemId();
                exact = observed.matches("[A-Za-z0-9]{22}") && (song == null ? observed.hashCode() == id : observed.equals(DownloadReuse.text(song, "getSpotifyTrackId")));
            } else {
                Object nativePlayer = PlaybackReflect.field(player.getClass(), "player");
                Object identities = PlaybackReflect.field(player.getClass(), "nativeIdentityByPlayer");
                Object identity = identities instanceof java.util.Map ? ((java.util.Map<?, ?>) identities).get(nativePlayer) : null;
                exact = identity == null ? song != null && ((Number) PlaybackReflect.call(song, "getId")).intValue() == id
                        : query != null && query.equals(PlaybackReflect.call(identity, "getQuery"))
                        && Integer.valueOf(id).equals(PlaybackReflect.call(identity, "getSongId"));
            }
            boolean actual = exact
                    && Boolean.TRUE.equals(PlaybackReflect.call(player, "isPlaying"))
                    && !Boolean.TRUE.equals(PlaybackReflect.call(player, "isPreparingSpotifyPlayback"));
            if (actual || ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue() != id)
                PlaybackReflect.call(state, "updatePreparingState", !actual);
            return actual;
        } catch (Throwable ignored) { return false; }
    }

    public static boolean observed(Object state, boolean actual) {
        if (!actual) return false;
        try { return playing(state, true, ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue()); }
        catch (Throwable ignored) { return false; }
    }
}
