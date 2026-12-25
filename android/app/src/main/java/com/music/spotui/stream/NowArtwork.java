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

import com.bumptech.glide.Priority;
import com.bumptech.glide.RequestBuilder;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.jvm.functions.Function1;

/** Framework component for now artwork. */
public final class NowArtwork {
    private static final Pattern ALBUM = Pattern.compile("/image/ab67616d(?:00004851|00001e02|0000b273)([0-9a-fA-F]{24})");
    private static final String[] ALBUM_SIZES = {"0000b273", "00001e02", "00004851"};

    private NowArtwork() { }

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

    /** The 640 px address of a Spotify album cover, or null when [model] is not one. */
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
    public static <T> Function1<RequestBuilder<T>, RequestBuilder<T>> request(Object model) {
        String url = large(model);
        return builder -> {
            RequestBuilder<T> base = PlaybackArtwork.configureForCompose(builder);
            if (url == null || url.equals(model.toString())) {
                return withCachedVariants(base, model);
            }
            RequestBuilder<T> thumb = base.clone().dontAnimate();
            RequestBuilder<T> fullSize = PlaybackArtwork.configureForCompose(base.clone().load(url));
            return fullSize.thumbnail(thumb).error(withCachedVariants(base, model));
        };
    }

    /**
     * Request transform for compact track icons (mini-player and list thumbnails). Uses a cached
     * 640 px copy as an immediate cache-only thumbnail and as an error fallback so tracks whose
     * artwork is already cached in high quality still display even when the smaller URL misses
     * cache or hits a transient fetch error.
     *
     * <p>The error fallbacks are part of the request only with {@code copies}, as they are the usual
     * way offline. A row that asks its address first and rarely fails leaves them out and asks for
     * {@link #cachedCopies} after a failure, since building them costs more than the request itself.
     */
    public static <T> Function1<RequestBuilder<T>, RequestBuilder<T>> requestThumbnail(Object model, boolean copies) {
        String hiRes = large(model);
        return builder -> {
            RequestBuilder<T> base = PlaybackArtwork.configureForCompose(builder);
            if (hiRes == null || hiRes.equals(model.toString())) {
                return copies ? withCachedVariants(base, model) : base;
            }
            // The stand-in is only needed when the list-size copy is not on disk. At low
            // priority it is read after the list-size copies queued with it, so a row whose
            // own copy is cached shows it without first decoding the larger file.
            RequestBuilder<T> cachedHiRes = PlaybackArtwork.configureForCompose(base.clone().load(hiRes))
                    .onlyRetrieveFromCache(true).dontAnimate().priority(Priority.LOW);
            RequestBuilder<T> request = base.thumbnail(cachedHiRes);
            return copies ? withCachedVariants(request, model) : request;
        };
    }

    /** Whether the cover at {@code model} exists in other sizes, so {@link #cachedCopies} can help. */
    public static boolean hasCopies(Object model) {
        return large(model) != null;
    }

    /**
     * Request transform for a cover whose own address failed: the first of its other sizes that is
     * already on this phone.
     */
    public static <T> Function1<RequestBuilder<T>, RequestBuilder<T>> cachedCopies(Object model) {
        return builder -> {
            RequestBuilder<T> copies = cachedVariants(PlaybackArtwork.configureForCompose(builder), model);
            return copies == null ? builder : copies;
        };
    }

    private static <T> RequestBuilder<T> withCachedVariants(RequestBuilder<T> request, Object model) {
        RequestBuilder<T> fallback = cachedVariants(request, model);
        return fallback == null ? request : request.error(fallback);
    }

    /** The other sizes of a cover, each asked for after the one before failed, or null without any. */
    private static <T> RequestBuilder<T> cachedVariants(RequestBuilder<T> request, Object model) {
        if (!(model instanceof String) && !(model instanceof android.net.Uri)) return null;
        java.util.List<String> urls = cacheUrls(model.toString());
        RequestBuilder<T> fallback = null;
        for (int i = urls.size() - 1; i > 0; i--) {
            RequestBuilder<T> cached = PlaybackArtwork.configureForCompose(request.clone().load(urls.get(i)))
                    .onlyRetrieveFromCache(true).dontAnimate();
            fallback = fallback == null ? cached : cached.error(fallback);
        }
        return fallback;
    }

    /**
     * Downloads both the list/mini-player cover URL and the 640 px Now Playing cover URL into
     * Glide's disk cache for the current and next queued tracks so Now Playing displays artwork
     * without a network request on open and on track transitions.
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
                for (Object model : models) {
                    if (model == null) continue;
                    String raw = model.toString();
                    if (!isWorthLoading(raw)) continue;
                    preload(manager, raw);
                    String hiRes = large(model);
                    if (unmetered && hiRes != null && !hiRes.equals(raw)) {
                        preload(manager, hiRes);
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

    /** Whether there is a picture at {@code url}, as far as is known. The image loader tries a missing one in several ways. */
    public static boolean isWorthLoading(String url) {
        return !url.isEmpty() && !com.music.spotui.ui.notification.PhoneCovers.INSTANCE.isMissing(url);
    }

    /**
     * Stores the encoded image only. Every screen requests artwork at its own size and with its
     * own decoding options, so a full-size decoded copy in the memory cache would never be reused;
     * it only displaced covers that are on screen. The screen's own request decodes the stored file.
     */
    private static void preload(com.bumptech.glide.RequestManager manager, String url) {
        manager.downloadOnly().load(url).preload();
    }
}
