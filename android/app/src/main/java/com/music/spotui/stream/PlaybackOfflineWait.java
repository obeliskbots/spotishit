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
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Field;

/** Framework component for playback offline wait. */
public final class PlaybackOfflineWait {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long LOADING_DELAY = 350L;
    private static final long RETRY_DELAY = 500L;
    private static ConnectivityManager manager;
    private static boolean listening;
    private static boolean registered;
    private static Context app;
    private static volatile String pending;
    private static final Runnable loading = new Runnable() {
        public void run() {
            markLoading();
        }
    };
    private static final Runnable retry = new Runnable() {
        public void run() {
            retry();
        }
    };

    private PlaybackOfflineWait() {
    }

    public static boolean offline(Context context) {
        install(context);
        return offlineNow();
    }

    public static boolean hold(Context context, String query) {
        install(context);
        if (!offlineNow()) {
            return false;
        }
        pending = query;
        MAIN.removeCallbacks(loading);
        MAIN.postDelayed(loading, LOADING_DELAY);
        return true;
    }

    static String pending() {
        return pending;
    }

    private static synchronized void install(Context context) {
        if (registered || context == null) {
            return;
        }
        app = context.getApplicationContext();
        manager = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return;
        }
        if (!listening) {
            com.music.spotui.net.DataMode.addListener(PlaybackOfflineWait::changed);
            com.music.spotui.net.ActiveNetwork.addListener(PlaybackOfflineWait::changed);
            listening = true;
        }
        try {
            manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                public void onAvailable(Network network) {
                    changed();
                }

                public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                    changed();
                }
            });
            registered = true;
        } catch (Throwable ignored) {
        }
    }

    private static void changed() {
        if (pending == null) {
            return;
        }
        MAIN.removeCallbacks(retry);
        MAIN.postDelayed(retry, RETRY_DELAY);
    }

    static boolean offlineNow() {
        if (com.music.spotui.net.DataMode.offlineNow()) {
            return true;
        }
        try {
            if (manager == null) {
                return false;
            }
            Network active = manager.getActiveNetwork();
            if (active == null) {
                return true;
            }
            NetworkCapabilities c = manager.getNetworkCapabilities(active);
            if (c != null && com.music.spotui.net.ActiveNetwork.capabilities(manager) == null) {
                return true;
            }
            return c != null && (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
        } catch (Throwable e) {
            return false;
        }
    }

    private static Class<?> player() throws ClassNotFoundException {
        return Class.forName("com.music.spotui.di.SongPlayer");
    }

    private static Object stat(String name) throws Exception {
        Field f = player().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static boolean current(String query) {
        try {
            return query != null && query.equals(stat("currentRequest"));
        } catch (Throwable e) {
            return false;
        }
    }

    private static Object state() throws Exception {
        return stat("boundState");
    }

    private static void markLoading() {
        String query = pending;
        if (query == null || !current(query)) {
            return;
        }
        try {
            Object state = state();
            if (state == null) {
                return;
            }
            state.getClass().getMethod("updatePlayingState", boolean.class).invoke(state, true);
            state.getClass().getMethod("updatePreparingState", boolean.class).invoke(state, true);
        } catch (Throwable ignored) {
        }
    }

    private static boolean requested() {
        try {
            Object state = state();
            Object playing = state.getClass().getMethod("getPlayingState").invoke(state);
            return Boolean.TRUE.equals(playing.getClass().getMethod("getValue").invoke(playing));
        } catch (Throwable e) {
            return true;
        }
    }

    private static void retry() {
        String query = pending;
        if (query == null) {
            return;
        }
        if (offlineNow()) {
            return;
        }
        pending = null;
        if (!current(query) || !requested() || app == null) {
            return;
        }
        try {
            Object owner = stat("INSTANCE");
            // The start continues the request that waited for the connection, with its start position.
            com.music.spotui.di.SongPlayer.continueCurrentRequest();
            owner.getClass().getMethod("playSong", String.class, Context.class).invoke(owner, query, app);
        } catch (Throwable ignored) {
        }
    }
}
