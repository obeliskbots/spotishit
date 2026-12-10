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
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Framework component for search boost. */
public final class SearchBoost {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Object[]> JOBS = new HashMap<String, Object[]>();
    private static Runnable pending;

    private SearchBoost() {
    }

    public static void start(final String query) {
        if (query == null || query.trim().length() == 0) {
            return;
        }
        synchronized (JOBS) {
            if (pending != null) {
                MAIN.removeCallbacks(pending);
            }
            pending = new Runnable() {
                public void run() {
                    launch(query);
                }
            };
            MAIN.postDelayed(pending, 30);
        }
    }

    private static void launch(final String query) {
        final Object[] job;
        synchronized (JOBS) {
            if (JOBS.containsKey(query)) {
                return;
            }
            if (JOBS.size() > 24) {
                JOBS.clear();
            }
            job = new Object[] {new CountDownLatch(1), null};
            JOBS.put(query, job);
        }
        Thread thread = new Thread(new Runnable() {
            public void run() {
                try {
                    Object spotify = Refl.staticField("com.metrolist.spotify.Spotify", "INSTANCE");
                    if (spotify != null) {
                        job[1] = Refl.suspendN(spotify, "searchPodcastsForHost", new Object[] {query, Integer.valueOf(12)}, 15000);
                    }
                } finally {
                    ((CountDownLatch) job[0]).countDown();
                }
            }
        }, "NbPlay-search");
        thread.setDaemon(true);
        thread.start();
    }

    public static Object[] take(String query, int limit) {
        if (query == null || limit != 12) {
            return null;
        }
        Object[] job;
        synchronized (JOBS) {
            job = JOBS.get(query);
        }
        if (job == null) {
            return null;
        }
        try {
            if (!((CountDownLatch) job[0]).await(15, TimeUnit.SECONDS)) {
                return null;
            }
        } catch (InterruptedException interrupted) {
            return null;
        }
        return new Object[] {job[1]};
    }

    private static void preload(com.bumptech.glide.RequestManager manager, Context app, String url) {
        try {
            int px = Math.max(1, (int) (64 * app.getResources().getDisplayMetrics().density));
            ((com.bumptech.glide.RequestBuilder) manager.load(url).override(px, px).centerCrop()).preload();
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    public static void warm(final Context context) {
        SearchOverlay.prepare();
        final Context app = context.getApplicationContext();
        final SharedPreferences prefs = app.getSharedPreferences("nbplay_covers", 0);
        final Object cache = Refl.staticField("com.music.spotui.data.api.BrowseTileImages", "cache");
        final Map<String, String> saved = new HashMap<String, String>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getValue() instanceof String && ((String) entry.getValue()).length() > 0) {
                saved.put(entry.getKey(), (String) entry.getValue());
            }
        }
        if (cache instanceof Map) {
            for (Map.Entry<String, String> entry : saved.entrySet()) {
                ((Map<Object, Object>) cache).put(entry.getKey(), entry.getValue());
            }
        }
        Thread thread = new Thread(new Runnable() {
            public void run() {
                try {
                    com.bumptech.glide.RequestManager manager = com.bumptech.glide.Glide.with(app);
                    for (String url : saved.values()) {
                        preload(manager, app, url);
                    }
                    Thread.sleep(1500);
                    Object categories = Refl.staticField("com.music.spotui.ui.screens.SearchScreenKt", "browseCategories");
                    Object images = Refl.staticField("com.music.spotui.data.api.BrowseTileImages", "INSTANCE");
                    if (!(categories instanceof List) || images == null) {
                        return;
                    }
                    for (Object triple : (List<?>) categories) {
                        Object query = Refl.call(triple, "getThird");
                        if (!(query instanceof String) || saved.containsKey(query)) {
                            continue;
                        }
                        Object url = Refl.suspendN(images, "coverFor", new Object[] {app, query}, 20000);
                        if (url instanceof String && ((String) url).length() > 0) {
                            prefs.edit().putString((String) query, (String) url).apply();
                            preload(manager, app, (String) url);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "NbPlay-warm");
        thread.setDaemon(true);
        thread.start();
    }
}
