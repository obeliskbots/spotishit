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

package com.music.spotui.play;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import androidx.compose.runtime.MutableState;
import com.music.spotui.AppContext;
import com.music.spotui.data.preferences.LikedSongPrefKt;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.stream.PlaybackCommands;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Framework component for like bus. */
public final class LikeBus {
    private static final String TAG = "LikeBus";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Bound> STATES = new ArrayList<Bound>();
    private static final ThreadLocal<Expected> PENDING = new ThreadLocal<Expected>();
    private static volatile PlaybackCommands service;

    /** A like control that shows whether the song [id] is liked. */
    private static final class Bound {
        final WeakReference<MutableState<Boolean>> state;
        final String id;

        Bound(MutableState<Boolean> state, String id) {
            this.state = new WeakReference<MutableState<Boolean>>(state);
            this.id = id;
        }
    }

    /** The song whose state is read for a control that is about to be bound. */
    private static final class Expected {
        final String id;
        final long at = System.currentTimeMillis();

        Expected(String id) {
            this.id = id;
        }
    }

    /**
     * Raised after every change of the liked state that controls show: a single song
     * ({@link #changed}) or the whole file ({@link #reloadAll}). Screens that read the liked
     * state themselves instead of binding a control (the TV screens) observe it, so a refusal
     * or an account change that puts a heart back is shown without leaving the screen (M52).
     */
    public static final kotlinx.coroutines.flow.MutableStateFlow<Integer> REVISION =
            kotlinx.coroutines.flow.StateFlowKt.MutableStateFlow(Integer.valueOf(0));

    private LikeBus() {
    }

    public static void attach(PlaybackCommands value) {
        service = value;
    }

    /** Forgets [value] when it is still the attached service, so a destroyed service is not kept. */
    public static void detach(PlaybackCommands value) {
        if (service == value) {
            service = null;
        }
    }

    public static boolean expect(Context context, String id) {
        boolean liked = LikedSongPrefKt.isSongLiked(context, id);
        PENDING.set(new Expected(id));
        return liked;
    }

    public static void bind(MutableState<Boolean> state) {
        Expected pending = PENDING.get();
        PENDING.remove();
        if (pending == null || state == null || System.currentTimeMillis() - pending.at > 250) {
            return;
        }
        synchronized (STATES) {
            STATES.removeIf(bound -> bound.state.get() == null);
            STATES.add(new Bound(state, pending.id));
        }
    }

    public static void changed(Context context, String id, boolean liked) {
        for (Bound bound : bound()) {
            MutableState<Boolean> state = bound.state.get();
            if (state != null && id.equals(bound.id)) {
                state.setValue(liked);
            }
        }
        CurrentSongState current = LocalShuffle.state();
        if (current != null && String.valueOf(LocalShuffle.songId(current)).equals(id)) {
            current.updateLikeState(liked);
        }
        bumpRevision();
        refreshNotification();
        SearchOverlay.likesChanged();
    }

    /** The bound controls; their states are set outside the lock. */
    private static List<Bound> bound() {
        synchronized (STATES) {
            return new ArrayList<Bound>(STATES);
        }
    }

    /** Raises {@link #REVISION}; safe from any thread. */
    private static void bumpRevision() {
        synchronized (REVISION) {
            REVISION.setValue(Integer.valueOf(REVISION.getValue().intValue() + 1));
        }
    }

    /**
     * Sets every bound like control, and the like state of the song playing now, to the state the
     * `LikedSongs` preference file and the liked songs of other engines give, for a change of the whole file such as an account
     * change (see SpotifySync.restoreHearts). Call this from the main thread.
     */
    public static void reloadAll(Context context) {
        for (Bound bound : bound()) {
            MutableState<Boolean> state = bound.state.get();
            if (state != null) {
                state.setValue(LikedSongPrefKt.isSongLiked(context, bound.id));
            }
        }
        CurrentSongState current = LocalShuffle.state();
        if (current != null) {
            current.updateLikeState(LikedSongPrefKt.isSongLiked(context, String.valueOf(LocalShuffle.songId(current))));
        }
        bumpRevision();
        refreshNotification();
        SearchOverlay.likesChanged();
    }

    public static void refreshNotification() {
        final PlaybackCommands target = service;
        if (target != null) {
            MAIN.post(target::refreshSystemMediaButtons);
        }
    }

    public static boolean usable(String trackId) {
        return trackId != null && trackId.length() == 22;
    }

    public static void failed(final String message) {
        final Context context = AppContext.get();
        if (context == null) {
            return;
        }
        MAIN.post(new Runnable() {
            public void run() {
                com.music.spotui.stream.Lang.toast(context, message, Toast.LENGTH_SHORT).show();
            }
        });
    }
}
