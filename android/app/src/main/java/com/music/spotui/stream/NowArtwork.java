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

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.jvm.functions.Function1;

/** Framework component for now artwork. */
public final class NowArtwork {
    private static final Pattern ALBUM = Pattern.compile("/image/ab67616d(?:00004851|00001e02|0000b273)([0-9a-fA-F]{24})");
    private static final String[] ALBUM_SIZES = {"0000b273", "00001e02", "00004851"};

    private NowArtwork() { }

    /** Returns the 640 px Spotify album cover URL when [model] is a recognized Spotify album cover, or null. */
    public static String highQualityUrl(Object model) {
        return large(model);
    }

    /** Returns equivalent album covers that may already be cached under a different size. */
    public static java.util.List<String> cacheUrls(String model) {
        String url = normalize(model);
        java.util.LinkedHashSet<String> urls = new java.util.LinkedHashSet<>();
        urls.add(url);
        String large = large(url);
        if (large != null) {
            String hash = large.substring(large.length() - 24);
            String host = URI.create(large).getHost();
            for (String size : ALBUM_SIZES) urls.add("https://" + host + "/image/ab67616d" + size + hash);
            if (!host.equalsIgnoreCase("i.scdn.co")) {
                for (String size : ALBUM_SIZES) urls.add("https://i.scdn.co/image/ab67616d" + size + hash);
            }
        }
        return new java.util.ArrayList<>(urls);
    }

    public static String normalize(String model) {
        if (model.startsWith("spotify:image:")) return "https://i.scdn.co/image/" + model.substring(14);
        return model;
    }

    static String large(Object model) {
        if (!(model instanceof String) && !(model instanceof android.net.Uri)) return null;
        try {
            URI uri = URI.create(normalize(model.toString()));
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1 || uri.getRawUserInfo() != null
                    || !("i.scdn.co".equalsIgnoreCase(host) || "image-cdn-fa.spotifycdn.com".equalsIgnoreCase(host)
                    || "image-cdn-ak.spotifycdn.com".equalsIgnoreCase(host))) return null;
            Matcher album = ALBUM.matcher(uri.getPath());
            return album.matches() ? "https://" + host + "/image/ab67616d0000b273" + album.group(1) : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    /**
     * Request transform for Now Playing artwork. Prefers the 640 px Spotify variant while keeping
     * the original list URL as both instant thumbnail and error fallback. When offline, checks
     * cached 640 px artwork before falling back to the cached list URL so already-cached high-res
     * covers never fail to appear.
     */
    public static Function1<Object, Object> request(Object model) {
        String url = large(model);
        return builder -> {
            com.bumptech.glide.RequestBuilder base =
                    (com.bumptech.glide.RequestBuilder) PlaybackArtwork.configureForCompose(builder);
            if (url == null || (model != null && url.equals(model.toString()))) {
                return withCachedVariants(base, model);
            }
            try {
                com.bumptech.glide.RequestBuilder thumb =
                        (com.bumptech.glide.RequestBuilder) base.clone().dontAnimate();
                com.bumptech.glide.RequestBuilder fullSize =
                        (com.bumptech.glide.RequestBuilder) PlaybackArtwork.configureForCompose(base.clone().load(url));
                return fullSize.thumbnail(thumb).error(withCachedVariants(base, model));
            } catch (Exception unavailable) {
                return base;
            }
        };
    }

    /**
     * Request transform for compact track icons (mini-player and list thumbnails). Uses a cached
     * 640 px copy as an immediate cache-only thumbnail and as an error fallback so tracks whose
     * artwork is already cached in high quality still display even when the smaller URL misses
     * cache or hits a transient fetch error.
     */
    public static Function1<Object, Object> requestThumbnail(Object model) {
        String hiRes = large(model);
        return builder -> {
            com.bumptech.glide.RequestBuilder base =
                    (com.bumptech.glide.RequestBuilder) PlaybackArtwork.configureForCompose(builder);
            if (hiRes == null || (model != null && hiRes.equals(model.toString()))) {
                return withCachedVariants(base, model);
            }
            try {
                com.bumptech.glide.RequestBuilder cachedHiRes =
                        (com.bumptech.glide.RequestBuilder) PlaybackArtwork.configureForCompose(base.clone().load(hiRes));
                cachedHiRes = (com.bumptech.glide.RequestBuilder) cachedHiRes.onlyRetrieveFromCache(true).dontAnimate();
                return withCachedVariants(base.thumbnail(cachedHiRes), model);
            } catch (Exception unavailable) {
                return base;
            }
        };
    }

    private static com.bumptech.glide.RequestBuilder withCachedVariants(
            com.bumptech.glide.RequestBuilder request, Object model) {
        if (!(model instanceof String) && !(model instanceof android.net.Uri)) return request;
        java.util.List<String> urls = cacheUrls(model.toString());
        com.bumptech.glide.RequestBuilder fallback = null;
        for (int i = urls.size() - 1; i > 0; i--) {
            com.bumptech.glide.RequestBuilder cached = (com.bumptech.glide.RequestBuilder)
                    PlaybackArtwork.configureForCompose(request.clone().load(urls.get(i)));
            cached = (com.bumptech.glide.RequestBuilder) cached.onlyRetrieveFromCache(true).dontAnimate();
            fallback = fallback == null ? cached : cached.error(fallback);
        }
        return fallback == null ? request : request.error(fallback);
    }

    /**
     * Preloads both the list/mini-player cover URL and the 640 px Now Playing cover URL into
     * Glide's cache for the current and next queued tracks so Now Playing displays artwork
     * immediately on open and on track transitions.
     */
    public static void preload(android.content.Context context, Object... models) {
        if (context == null || models == null) return;
        android.content.Context app = context.getApplicationContext();
        if (com.music.spotui.update.NetworkNotice.isPoorOrOffline(app)
                || com.music.spotui.cache.BackgroundBudget.conditions(app).getDataSaver()) return;
        if (com.music.spotui.cache.BackgroundBudget.lowEndDevice(app)
                && !com.music.spotui.lyrics.SpicyPerformance.screenInteractive()) {
            return;
        }
        Runnable task = () -> {
            try {
                if (com.music.spotui.update.NetworkNotice.isPoorOrOffline(app)) return;
                com.bumptech.glide.RequestManager manager = com.bumptech.glide.Glide.with(app);
                boolean unmetered = com.music.spotui.cache.BackgroundBudget.conditions(app).getUnmetered();
                boolean diskOnly = com.music.spotui.cache.BackgroundBudget.lowEndDevice(app)
                        && !com.music.spotui.lyrics.SpicyPerformance.analyze();
                for (Object model : models) {
                    if (model == null) continue;
                    String raw = model.toString();
                    if (raw.isEmpty()) continue;
                    preload(manager, raw, diskOnly);
                    String hiRes = large(model);
                    if (unmetered && hiRes != null && !hiRes.equals(raw)) {
                        preload(manager, hiRes, diskOnly);
                    }
                }
            } catch (Throwable ignored) { }
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            task.run();
        } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(task);
        }
    }

    private static void preload(com.bumptech.glide.RequestManager manager, String url, boolean diskOnly) {
        if (diskOnly) {
            manager.downloadOnly().load(url).preload();
        } else {
            ((com.bumptech.glide.RequestBuilder) PlaybackArtwork.configure(manager.load(url))).preload();
        }
    }
}
