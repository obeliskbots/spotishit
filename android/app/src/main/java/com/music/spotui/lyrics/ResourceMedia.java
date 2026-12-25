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

import android.content.Context;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import com.music.spotui.MyApplication;
import com.music.spotui.audio.OutputDelay;
import com.music.spotui.audio.SmallLoadControl;
import com.music.spotui.cache.BackgroundBudget;
import com.music.spotui.stream.PlaybackVideo;
import com.music.spotui.ui.screens.CanvasView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sets how much media the players keep ready, and lets the Canvas videos rest while nobody sees them:
 * a hidden one is paused, and gives back its decoder and buffer after a moment. Main thread.
 */
public final class ResourceMedia {
    private static final String LOG_TAG = "SpicyMemory";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Player, Video> VIDEOS = new IdentityHashMap<>();

    /** Stopped videos that are not looked at again until the app is shown. */
    private static final Set<Video> PARKED = Collections.newSetFromMap(new IdentityHashMap<>());

    private ResourceMedia() {}

    /** Sets how much a player of a Canvas video keeps ready, which is little. */
    public static void videoBuffers(ExoPlayer.Builder builder) {
        builder.setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMs(1000, 5000, 250, 500)
                .setTargetBufferBytes(isLowEnd() ? 2097152 : 4194304)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build());
    }

    /** Sets how much music a player keeps ready. {@code delay} is measured at its audio output. */
    @OptIn(markerClass = ExperimentalApi.class)
    public static void buffers(ExoPlayer.Builder builder, OutputDelay delay) {
        builder.experimentalSetDynamicSchedulingEnabled(true);
        if (isLowEnd()) {
            builder.setLoadControl(new SmallLoadControl(delay));
            return;
        }
        // Local files keep the same 15 to 50 s of audio ahead of the playback position as streams.
        // An offloaded audio track lets the processor sleep only while its buffer is full. The
        // track holds about 8 s (see SongPlayer) and the audio hardware up to as much again, so a
        // smaller window fills it only every other time and keeps the playback thread awake for
        // half of the song. Low-end phones keep a small window.
        builder.setLoadControl(new DefaultLoadControl.Builder()
                .setBufferDurationsMsForLocalPlayback(15000, 50000, 250, 500)
                .setBufferDurationsMsForStreaming(15000, 50000, 250, 1500)
                .setTargetBufferBytes(4194304)
                .build());
    }

    private static boolean isLowEnd() {
        try {
            Context context = MyApplication.getInstance();
            return context != null && BackgroundBudget.lowEndDevice(context);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Has the video that {@code player} shows in {@code view} rest while it is hidden. */
    public static void bind(CanvasView view, Player player) {
        try {
            PlaybackVideo.bind(view, player);
        } catch (Throwable ignored) {
        }
        Video previous = VIDEOS.remove(player);
        if (previous != null) MAIN.removeCallbacks(previous);
        Video video = new Video(view, player);
        VIDEOS.put(player, video);
        MAIN.post(video);
    }

    /**
     * {@code player} was given another video, which goes on in the same view (see {@link PlaybackVideo#follow}).
     * Returns whether to prepare it now; the video of a hidden view that was stopped is prepared once that is seen.
     */
    public static boolean follow(Player player) {
        PlaybackVideo.follow(player);
        Video video = VIDEOS.get(player);
        if (video == null) return true;
        video.position = 0;
        return !video.stopped;
    }

    /** Leaves {@code player} alone from now on. Returns whether it was bound. */
    public static boolean unbind(Player player) {
        try {
            PlaybackVideo.unbind(player);
        } catch (Throwable ignored) {
        }
        Video video = VIDEOS.remove(player);
        if (video == null) return false;
        MAIN.removeCallbacks(video);
        PARKED.remove(video);
        return true;
    }

    public static void dispose(Player player) {
        unbind(player);
        try {
            player.release();
        } catch (Throwable ignored) {
        }
    }

    /** Looks at the parked videos again, because the app is shown. */
    public static void resume() {
        if (PARKED.isEmpty()) return;
        List<Video> parked = new ArrayList<>(PARKED);
        PARKED.clear();
        for (Video video : parked) {
            MAIN.removeCallbacks(video);
            if (VIDEOS.get(video.player) == video) MAIN.post(video);
        }
    }

    /** Looks at once whether the video of {@code player} is seen, because that has changed. */
    public static void look(Player player) {
        Video video = VIDEOS.get(player);
        if (video == null) return;
        MAIN.removeCallbacks(video);
        MAIN.post(video);
    }

    /** One Canvas video. Each run checks whether it is seen and asks for the next run. */
    private static final class Video implements Runnable {
        /** How long a new view may take to appear before it counts as hidden. */
        private static final long ATTACH_GRACE_MS = 1000L;
        private static final long ATTACH_CHECK_MS = 80;
        private static final long VISIBLE_CHECK_MS = 500;
        private static final long HIDDEN_CHECK_MS = 1000;

        /** How long a paused video keeps its decoder and buffer. */
        private static final long STOP_AFTER_MS = 2000;

        final WeakReference<CanvasView> view;
        final Player player;
        private final Rect visibleRect = new Rect();
        private final long boundAt = SystemClock.uptimeMillis();
        private long hiddenAt;
        private long position;
        private boolean active = true;
        private boolean stopped;
        private boolean seenVisible;

        Video(CanvasView view, Player player) {
            this.view = new WeakReference<>(view);
            this.player = player;
        }

        @Override
        public void run() {
            CanvasView target = view.get();
            if (target == null) {
                dispose(player);
                return;
            }
            boolean visible = isSeen(target);
            if (!visible && !seenVisible && SystemClock.uptimeMillis() - boundAt < ATTACH_GRACE_MS) {
                MAIN.postDelayed(this, ATTACH_CHECK_MS);
                return;
            }
            try {
                if (!visible) hide(target);
                else if (target.getCovered()) pause();
                else show(target);
            } catch (Throwable error) {
                Log.w(LOG_TAG, "Canvas lifecycle check unavailable: " + error.getClass().getSimpleName());
            }
            if (!visible && stopped && !SpicyPerformance.analyze()) {
                PARKED.add(this);
                return;
            }
            MAIN.postDelayed(this, visible ? VISIBLE_CHECK_MS : HIDDEN_CHECK_MS);
        }

        private boolean isSeen(CanvasView target) {
            return target.isAttachedToWindow()
                    && target.getWindowVisibility() == View.VISIBLE
                    && target.isShown()
                    && SpicyPerformance.analyze()
                    && !SpicyLyrics.fullForeground()
                    && target.getGlobalVisibleRect(visibleRect);
        }

        private void show(CanvasView target) {
            seenVisible = true;
            hiddenAt = 0;
            if (stopped) {
                target.setPlayer(player);
                player.prepare();
                player.seekTo(position);
                stopped = false;
            }
            if (!active) {
                player.setPlayWhenReady(true);
                active = true;
            }
        }

        /** All that happens under a page of the app: the last picture is there when that page closes. */
        private void pause() {
            if (!active) return;
            player.setPlayWhenReady(false);
            active = false;
        }

        /** Pauses a hidden Canvas and releases its decoder and buffer once it was hidden for 2 s. */
        private void hide(CanvasView target) {
            pause();
            if (hiddenAt == 0) hiddenAt = SystemClock.uptimeMillis();
            if (stopped || SystemClock.uptimeMillis() - hiddenAt < STOP_AFTER_MS) return;
            position = player.getCurrentPosition();
            target.setPlayer(null);
            player.stop();
            stopped = true;
            Log.i(LOG_TAG, "Hidden Canvas decoder, surface and media buffer released");
        }
    }
}
