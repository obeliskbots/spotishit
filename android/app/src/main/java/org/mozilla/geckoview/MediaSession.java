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

package org.mozilla.geckoview;

/** Media session exposed to the player: metadata, position and transport commands.
 */
public class MediaSession {
    public interface Delegate {
        default void onActivated(GeckoSession session, MediaSession mediaSession) {
        }

        default void onDeactivated(GeckoSession session, MediaSession mediaSession) {
        }

        default void onMetadata(GeckoSession session, MediaSession mediaSession, Metadata metadata) {
        }

        default void onPlay(GeckoSession session, MediaSession mediaSession) {
        }

        default void onPause(GeckoSession session, MediaSession mediaSession) {
        }

        default void onStop(GeckoSession session, MediaSession mediaSession) {
        }

        default void onPositionState(GeckoSession session, MediaSession mediaSession, PositionState state) {
        }
    }

    public static class Metadata {
        public final String title;
        public final String artist;
        public final String album;

        public Metadata(String title, String artist, String album) {
            this.title = title;
            this.artist = artist;
            this.album = album;
        }
    }

    public static class PositionState {
        public final double duration;
        public final double playbackRate;
        public final double position;

        public PositionState(double duration, double playbackRate, double position) {
            this.duration = duration;
            this.playbackRate = playbackRate;
            this.position = position;
        }
    }

    private final GeckoSession session;
    private final int id;

    public MediaSession(GeckoSession session, int id) {
        this.session = session;
        this.id = id;
    }

    public int getId() {
        return id;
    }

    public void play() {
        send("play", 0d, false);
    }

    public void pause() {
        send("pause", 0d, false);
    }

    public void stop() {
        send("pause", 0d, false);
    }

    public void seekTo(double time, boolean fast) {
        send("seek", time, fast);
    }

    private void send(String action, double time, boolean fast) {
        if (session.engine() != null) {
            session.engine().mediaControl(this, action, time, fast);
        }
    }
}
