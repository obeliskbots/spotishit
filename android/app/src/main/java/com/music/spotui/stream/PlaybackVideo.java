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

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Watches the players of silent videos, such as the moving cover of a song. A video's view is
 * transparent until its first frame is drawn, so the still cover behind it is seen for as long as
 * there is no picture. Everything here is used on the main thread.
 */
public final class PlaybackVideo {
    /**
     * How long a video that has rendered a frame may keep buffering before it counts as stalled.
     * Loop seams and brief network waits are much shorter.
     */
    static final long STALL_MS = 5000L;

    private static final long RETRY_MS = 30_000L;

    private static final Map<Object, Watch> PLAYERS = new IdentityHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private PlaybackVideo() {}

    /** Shows [view] whenever the player [value] draws its video on it. */
    public static void bind(View view, Object value) {
        if (!(value instanceof Player player)) {
            return;
        }
        unbind(player);
        Watch watch = new Watch(view, player);
        PLAYERS.put(player, watch);
        view.setAlpha(0f);
        try {
            player.addListener(watch);
            watch.onPlaybackStateChanged(player.getPlaybackState());
        } catch (Throwable ignored) {
            // The player was released in the meantime; its view stays transparent.
        }
    }

    /**
     * Follows the video that {@code value} was given in place of the one before. The view keeps the
     * last picture of that one until the first frame of the new video is drawn over it.
     */
    public static void follow(Object value) {
        Watch before = PLAYERS.get(value);
        View view = before == null ? null : before.view.get();
        if (view == null) {
            return;
        }
        before.end();
        Watch watch = new Watch(view, before.player);
        watch.shown = before.shown;
        watch.carried = Boolean.TRUE.equals(before.shown);
        PLAYERS.put(value, watch);
        watch.player.addListener(watch);
        watch.onPlaybackStateChanged(watch.player.getPlaybackState());
        watch.loaded = false;
        PlaybackOfflineSignal.changedImmediate();
    }

    /** Ends what {@link #bind} began and makes the view transparent again. */
    public static void unbind(Object value) {
        Watch watch = PLAYERS.remove(value);
        if (watch == null) {
            return;
        }
        watch.end();
        View target = watch.view.get();
        if (target != null) {
            target.setAlpha(0f);
        }
        PlaybackOfflineSignal.changedImmediate();
    }

    /**
     * Whether a video from the address [url] is being seen now. A composable that asks is composed
     * again when the answer changes; [composer] is the one it is composed with and is not used.
     */
    public static boolean visible(String url, Object composer) {
        PlaybackOfflineSignal.read();
        if (url == null || url.isEmpty()) {
            return false;
        }
        boolean offline = PlaybackOfflineNetwork.offline();
        for (Watch watch : PLAYERS.values()) {
            if (watch.url.equals(url) && watch.state.visible(offline)) {
                return true;
            }
        }
        return false;
    }

    /** Tries the videos that failed again, as the connection has changed. */
    static void networkChanged() {
        MAIN.post(() -> {
            for (Watch watch : new ArrayList<>(PLAYERS.values())) {
                if (watch.state.failed) {
                    watch.retry();
                }
            }
        });
    }

    /**
     * Follows one player. The first-frame deadline belongs to Now Playing, which waits only while
     * it is in front and falls back to the cover when no frame arrives; the watch reports state.
     */
    private static final class Watch implements Player.Listener {
        final WeakReference<View> view;
        final Player player;
        /** The address of the video, or "" when the player has none. */
        final String url;

        final PlaybackVideoState state = new PlaybackVideoState();
        final Runnable retry = this::retry;
        final Runnable stall = this::markStalled;

        /** Whether the view shows a picture now; null before the first {@link #update}. */
        private Boolean shown;

        /** Whether the video itself was seen at the last {@link #update}. */
        private boolean seen;

        /** Whether the picture in the view is still that of the video before (see {@link #follow}). */
        private boolean carried;

        /**
         * Whether the player has the video of this watch. One that was given another video still reports a
         * first frame of the video before, if that was drawn just then.
         */
        private boolean loaded = true;

        /** A first frame came while the video was not {@link #loaded}. */
        private boolean early;

        Watch(View view, Player player) {
            this.view = new WeakReference<>(view);
            this.player = player;
            MediaItem item = player.getCurrentMediaItem();
            boolean addressed = item != null && item.localConfiguration != null;
            url = addressed ? item.localConfiguration.uri.toString() : "";
        }

        /** Stops following the player. */
        void end() {
            state.detach();
            MAIN.removeCallbacks(retry);
            MAIN.removeCallbacks(stall);
            try {
                player.removeListener(this);
            } catch (Throwable ignored) {
                // A released player has no listeners any more.
            }
        }

        /** Whether the player is still followed by this watch. */
        private boolean current() {
            return PLAYERS.get(player) == this;
        }

        /** The player tells this of a new video as soon as that one is loaded, before its first frame. */
        @Override
        public void onTimelineChanged(Timeline timeline, int reason) {
            if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) {
                loaded = true;
                early = false;
            }
        }

        @Override
        public void onRenderedFirstFrame() {
            if (!current() || state.failed) {
                return;
            }
            if (!loaded) {
                early = true;
                return;
            }
            boolean first = !state.frame;
            state.firstFrame(SystemClock.elapsedRealtime());
            update();
            if (first) {
                report("Canvas first frame rendered; video visible");
            }
        }

        @Override
        public void onPlaybackStateChanged(int next) {
            if (!current()) {
                return;
            }
            state.state(next);
            if (next == Player.STATE_READY && !loaded) {
                // A player is ready only when the video it has now has drawn a frame.
                loaded = true;
                if (early) onRenderedFirstFrame();
            }
            MAIN.removeCallbacks(stall);
            if (next == Player.STATE_BUFFERING && state.frame) {
                MAIN.postDelayed(stall, STALL_MS);
            }
            update();
        }

        /**
         * A size of 0x0 means the player lost its video output, for example when the surface was
         * destroyed while the player stayed ready. The frame shown before is gone with it, also one of
         * the video before, so nothing is shown until the next first-frame callback on a new surface. The
         * screen shows its stand-in picture meanwhile and bounds the wait.
         */
        @Override
        public void onSurfaceSizeChanged(int width, int height) {
            if (!current() || width != 0 || height != 0 || !state.frame && !carried) {
                return;
            }
            carried = false;
            state.outputLost();
            update();
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            if (!current()) {
                return;
            }
            state.error(SystemClock.elapsedRealtime());
            MAIN.removeCallbacks(retry);
            MAIN.postDelayed(retry, RETRY_MS);
            update();
            report("Canvas unavailable; album cover retained; code=" + error.errorCode);
        }

        /** Prepares a failed player again, if its view can be seen. */
        private void retry() {
            View target = view.get();
            if (!current()
                    || PlaybackOfflineNetwork.offline()
                    || target == null
                    || !target.isAttachedToWindow()
                    || !target.isShown()
                    || !state.retry()) {
                return;
            }
            try {
                player.prepare();
            } catch (Throwable ignored) {
                state.error(SystemClock.elapsedRealtime());
            }
            update();
            report("Canvas retry; album cover retained until first frame");
        }

        /** Runs {@link #STALL_MS} after the video began to buffer. */
        private void markStalled() {
            if (!current() || !isBuffering()) {
                return;
            }
            state.stall();
            update();
            report("Canvas still buffering; album cover may replace it");
        }

        private boolean isBuffering() {
            try {
                return player.getPlaybackState() == Player.STATE_BUFFERING;
            } catch (Throwable ignored) {
                return false;
            }
        }

        /** Shows or hides the view to match the state of the video. */
        private void update() {
            View target = view.get();
            if (target == null) {
                unbind(player);
                return;
            }
            boolean visible = state.visible(PlaybackOfflineNetwork.offline());
            if (visible || state.failed) {
                carried = false;
            }
            boolean picture = visible || carried;
            if (shown != null && shown == picture && seen == visible) {
                return;
            }
            shown = picture;
            seen = visible;
            target.setAlpha(picture ? 1f : 0f);
            PlaybackOfflineSignal.changedImmediate();
        }
    }

    private static void report(String event) {
        try {
            Context context = PlaybackAccounts.context();
            if (context != null) {
                ProtectedDiagnostics.record(context, event);
            }
        } catch (Throwable ignored) {
            // A note for the log must not disturb the video.
        }
    }
}
