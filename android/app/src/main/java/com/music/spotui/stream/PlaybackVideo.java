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

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import java.lang.ref.WeakReference;
import java.util.IdentityHashMap;
import java.util.Map;

/** Framework component for playback video. */
public final class PlaybackVideo {
    private static final Map<Object, Watch> PLAYERS = new IdentityHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private PlaybackVideo() { }
    public static void bind(View view, Object value) {
        if (!(value instanceof Player)) { return; }
        unbind(value); Player player = (Player) value; Watch watch = new Watch(view, player);
        PLAYERS.put(player, watch); view.setAlpha(0f);
        try { player.addListener(watch); watch.onPlaybackStateChanged(player.getPlaybackState()); } catch (Throwable ignored) { }
    }
    public static void unbind(Object value) {
        Watch watch = PLAYERS.remove(value); if (watch == null) { return; }
        watch.state.detach(); MAIN.removeCallbacks(watch.timeout);
        MAIN.removeCallbacks(watch.retry);
        View target = watch.view.get(); if (target != null) { target.setAlpha(0f); }
        try { ((Player) value).removeListener(watch); } catch (Throwable ignored) { }
        PlaybackOfflineSignal.changedImmediate();
    }
    public static boolean visible(String url, Object composer) {
        PlaybackOfflineSignal.read(); if (url == null || url.isEmpty()) { return false; }
        for (Watch watch : PLAYERS.values()) { if (watch.url.equals(url) && watch.state.visible(PlaybackOfflineNetwork.offline())) { return true; } }
        return false;
    }
    static void networkChanged() { MAIN.post(() -> { for (Watch watch : new java.util.ArrayList<>(PLAYERS.values())) { if (watch.state.failed) { watch.retry.run(); } } }); }
    private static final class Watch implements Player.Listener {
        final WeakReference<View> view;
        final Player player;
        final String url;
        final PlaybackVideoState state = new PlaybackVideoState();
        Runnable timeout;
        final Runnable retry;
        int retries;
        Boolean lastVisible;
        Watch(View view, Player player) {
            this.view = new WeakReference<>(view); this.player = player;
            MediaItem item = player.getCurrentMediaItem(); url = item == null || item.localConfiguration == null ? "" : item.localConfiguration.uri.toString();
            retry = () -> {
                View target = this.view.get();
                if (PLAYERS.get(player) != this || retries >= 2 || !state.failed || PlaybackOfflineNetwork.offline() || target == null || !target.isAttachedToWindow() || !target.isShown()) { return; }
                retries++; state.failed = false; state.frame = false; state.ready = false;
                MAIN.removeCallbacks(this.timeout); MAIN.postDelayed(this.timeout, 10000);
                try { player.prepare(); } catch (Throwable ignored) { state.error(); }
                update(); report("Canvas retry; album cover retained until first frame");
            };
            timeout = () -> {
                if (PLAYERS.get(player) != this || state.frame || state.failed) { return; }
                state.error(); update();
                try { player.stop(); } catch (Throwable ignored) { }
                MAIN.postDelayed(retry, 30000);
                report("Canvas timed out; album cover retained");
            };
            MAIN.postDelayed(timeout, 10000);
        }
        public void onRenderedFirstFrame() {
            if (PLAYERS.get(player) != this || state.failed) { return; }
            boolean wasFrame = state.frame;
            state.firstFrame(); MAIN.removeCallbacks(timeout); update();
            if (!wasFrame) {
                report("Canvas first frame rendered; video visible");
            }
        }
        public void onPlaybackStateChanged(int next) { if (PLAYERS.get(player) != this) { return; } state.state(next); update(); }
        public void onPlayerError(PlaybackException error) { if (PLAYERS.get(player) != this) { return; } state.error(); MAIN.removeCallbacks(timeout); MAIN.removeCallbacks(retry); MAIN.postDelayed(retry, 30000); update(); report("Canvas unavailable; album cover retained; code=" + error.errorCode); }
        private void update() {
            View target = view.get(); if (target == null) { unbind(player); return; }
            boolean visibleNow = state.visible(PlaybackOfflineNetwork.offline());
            if (lastVisible != null && lastVisible.booleanValue() == visibleNow) { return; }
            lastVisible = visibleNow;
            target.setAlpha(visibleNow ? 1f : 0f);
            PlaybackOfflineSignal.changedImmediate();
        }
    }
    private static void report(String event) { try { android.content.Context context = PlaybackAccounts.context(); if (context != null) { ProtectedDiagnostics.record(context, event); } } catch (Throwable ignored) { } }
}
