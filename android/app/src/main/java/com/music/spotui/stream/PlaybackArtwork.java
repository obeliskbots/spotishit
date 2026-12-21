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
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Framework component for playback artwork. */
public final class PlaybackArtwork {
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(96), run -> { Thread thread = new Thread(run, "Spotishit-artwork"); thread.setDaemon(true); return thread; }, new ThreadPoolExecutor.AbortPolicy());
    private static final Map<String, String> AUDIO = new ConcurrentHashMap<>();
    private static final Map<String, Long> ATTEMPTS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> PENDING = new ConcurrentHashMap<>();
    private static final Map<ImageView, Binding> VIEWS = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Context context;
    private static volatile PlaybackArtworkStore store;
    private static boolean installed;
    private PlaybackArtwork() { }
    public static synchronized void install(Context owner) {
        if (installed || owner == null || PlaybackProfile.secondaryProcess()) { return; }
        context = owner.getApplicationContext(); store = new PlaybackArtworkStore(context.getFilesDir()); installed = true;
        Thread repair = new Thread(() -> {
            try {
                Object entries = PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "getDownloadedEntries", context);
                ArrayList<Binding> existing = new ArrayList<>();
                for (Object entry : (Iterable<?>) entries) {
                    Object song = PlaybackReflect.call(entry, "getFirst"); String path = String.valueOf(PlaybackReflect.call(entry, "getSecond"));
                    String url = String.valueOf(PlaybackReflect.call(song, "getCoverUri"));
                    if (validAudio(path) && remote(url)) { AUDIO.put(url, path); existing.add(new Binding(url, 512)); }
                }
                for (Binding entry : existing) { pin(entry.url, false); }
                report("downloaded artwork repair complete; tracks=" + existing.size());
            } catch (Throwable error) { report("downloaded artwork repair unavailable=" + error.getClass().getSimpleName()); }
        }, "Spotishit-artwork-repair"); repair.setDaemon(true); repair.start();
    }
    private static boolean remote(String url) { try { URI uri = URI.create(url); return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null; } catch (Throwable ignored) { return false; } }
    private static boolean validAudio(String path) { return path != null && new File(path).isFile() && new File(path).length() > 0; }
    public static void downloaded(Context owner, Object song, String path) {
        install(owner);
        try {
            String url = String.valueOf(PlaybackReflect.call(song, "getCoverUri"));
            if (remote(url) && validAudio(path)) { AUDIO.put(url, path); ensure(url); }
        } catch (Throwable ignored) { }
    }
    public static Object model(Object input, Object composer) {
        PlaybackOfflineSignal.read();
        if (!(input instanceof String) && !(input instanceof Uri)) { return input; }
        String url = NowArtwork.normalize(input.toString());
        File local = existingArtwork(url);
        if (local != null) { return local; }
        if (AUDIO.containsKey(url)) { ensure(url); }
        return url.equals(input.toString()) ? input : url;
    }
    private static void ensure(String url) {
        if (store == null || store.existing(url) != null || PENDING.putIfAbsent(url, true) != null) { return; }
        long now = android.os.SystemClock.elapsedRealtime(); Long tried = ATTEMPTS.get(url);
        if (tried != null && now - tried < 30000) { PENDING.remove(url); return; }
        try { WORK.execute(() -> { try { ATTEMPTS.put(url, android.os.SystemClock.elapsedRealtime()); pin(url, true); } finally { PENDING.remove(url); } }); }
        catch (Throwable ignored) { PENDING.remove(url); }
    }
    /** Reads the original Glide cache entry without depending on a screen's image dimensions. */
    public static byte[] cachedSource(Context owner, String url) {
        com.bumptech.glide.RequestManager manager = null;
        com.bumptech.glide.request.FutureTarget<File> target = null;
        try {
            manager = com.bumptech.glide.Glide.with(owner);
            target = manager.downloadOnly().load(url).onlyRetrieveFromCache(true).submit();
            File file = target.get(700L, TimeUnit.MILLISECONDS);
            if (file != null && file.length() <= PlaybackArtworkStore.MAX_BYTES) { return java.nio.file.Files.readAllBytes(file.toPath()); }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) { }
        finally { try { if (manager != null && target != null) { manager.clear(target); } } catch (Throwable ignored) { } }
        return null;
    }
    private static byte[] embedded(String path) {
        if (!validAudio(path)) { return null; }
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try { reader.setDataSource(path); byte[] bytes = reader.getEmbeddedPicture(); return bytes != null && bytes.length <= PlaybackArtworkStore.MAX_BYTES ? bytes : null; }
        catch (Throwable ignored) { return null; } finally { try { reader.release(); } catch (Throwable ignored) { } }
    }
    private static byte[] fetch(String url) {
        if (PlaybackOfflineNetwork.offline() || !remote(url)) { return null; }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection(); connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(2500); connection.setReadTimeout(4000); connection.setRequestProperty("Accept", "image/*");
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() > PlaybackArtworkStore.MAX_BYTES) { return null; }
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int count; long started = android.os.SystemClock.elapsedRealtime();
                while ((count = input.read(buffer)) != -1) { if (out.size() + count > PlaybackArtworkStore.MAX_BYTES || android.os.SystemClock.elapsedRealtime() - started > 7000) { return null; } out.write(buffer, 0, count); }
                return out.toByteArray();
            }
        } catch (Throwable ignored) { return null; } finally { if (connection != null) { connection.disconnect(); } }
    }
    private static byte[] jpeg(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > PlaybackArtworkStore.MAX_BYTES) { return null; }
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 20000 || bounds.outHeight > 20000) { return null; }
        BitmapFactory.Options options = new BitmapFactory.Options(); options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 768) { options.inSampleSize *= 2; }
        Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options); if (image == null) { return null; }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) { return image.compress(Bitmap.CompressFormat.JPEG, 90, output) ? output.toByteArray() : null; }
        catch (Throwable ignored) { return null; } finally { image.recycle(); }
    }
    public static void pin(String url, boolean network) {
        if (store == null || store.existing(url) != null) { return; }
        try {
            byte[] bytes = jpeg(cachedSource(context, url));
            if (bytes == null) { bytes = jpeg(embedded(AUDIO.get(url))); }
            if (bytes == null && network) { bytes = jpeg(fetch(url)); }
            if (bytes != null && store.save(url, bytes)) { PlaybackOfflineSignal.changed(); }
        } catch (Throwable ignored) { }
    }
    public static Object configure(Object builder) {
        builder = configureForCompose(builder);
        try {
            builder = ((com.bumptech.glide.RequestBuilder<?>) builder).error((Drawable) new Tile());
        } catch (Throwable ignored) { }
        return builder;
    }

    /**
     * Configures a Glide request for Compose image surfaces: caches both original and decoded
     * resources on disk and avoids network fetches only while offline, without installing a
     * static error drawable so Compose can display an animated loading state and retry.
     */
    public static Object configureForCompose(Object builder) {
        // Every list row builds several requests, so the common case calls the image loader
        // directly instead of looking each method up by name.
        if (builder instanceof com.bumptech.glide.RequestBuilder) {
            com.bumptech.glide.RequestBuilder<?> request = ((com.bumptech.glide.RequestBuilder<?>) builder).clone()
                    .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.ALL);
            try {
                Object input = PlaybackReflect.field(request, "model");
                boolean networkImage = input instanceof String && remote((String) input) || input instanceof Uri && remote(input.toString());
                return request.onlyRetrieveFromCache(networkImage && PlaybackOfflineNetwork.offline());
            } catch (Throwable ignored) {
                return request;
            }
        }
        try {
            builder = PlaybackReflect.call(builder, "clone");
            Object strategy = PlaybackReflect.field(Class.forName("com.bumptech.glide.load.engine.DiskCacheStrategy"), "ALL");
            builder = PlaybackReflect.call(builder, "diskCacheStrategy", strategy);
            Object input = PlaybackReflect.field(builder, "model");
            boolean networkImage = input instanceof String && remote((String) input) || input instanceof Uri && remote(input.toString());
            builder = PlaybackReflect.call(builder, "onlyRetrieveFromCache", networkImage && PlaybackOfflineNetwork.offline());
        } catch (Throwable ignored) { }
        return builder;
    }
    /** Existing pinned file for [url], or null when it is not cached. */
    public static File existingArtwork(String url) {
        return store == null ? null : store.existing(url);
    }

    /** Caches the embedded cover of an older download that has no artwork URL. Call off the UI thread. */
    public static File embeddedDownloadArtwork(String path) {
        PlaybackArtworkStore cache = store;
        if (cache == null || !validAudio(path)) return null;
        File audio = new File(path);
        String key = "download-file:" + path + ":" + audio.length() + ":" + audio.lastModified();
        File existing = cache.existing(key);
        if (existing != null) return existing;
        try {
            byte[] bytes = jpeg(embedded(path));
            return bytes != null && cache.save(key, bytes) ? cache.existing(key) : null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    public static boolean image(ImageView view, String url, int px) {
        if (view == null || url == null || url.isEmpty()) { return false; }
        VIEWS.put(view, new Binding(url, px)); return render(view, url, px);
    }
    private static boolean render(ImageView view, String url, int px) {
        try {
            Object value = model(url, null);
            com.bumptech.glide.RequestBuilder request = com.bumptech.glide.Glide.with(view).load(value);
            request = (com.bumptech.glide.RequestBuilder) configure(request);
            request = (com.bumptech.glide.RequestBuilder) request.override(px, px);
            request = (com.bumptech.glide.RequestBuilder) request.centerCrop();
            request.into(view); return true;
        } catch (Throwable ignored) { return false; }
    }
    static void refreshViews() {
        synchronized (VIEWS) {
            for (Map.Entry<ImageView, Binding> entry : VIEWS.entrySet()) {
                ImageView view = entry.getKey(); Binding binding = entry.getValue();
                if (view != null && view.isAttachedToWindow()) {
                    File local = store == null ? null : store.existing(binding.url);
                    String path = local == null ? "" : local.getAbsolutePath();
                    boolean offline = PlaybackOfflineNetwork.offline();
                    if (!path.equals(binding.local) || offline != binding.offline) { binding.local = path; binding.offline = offline; render(view, binding.url, binding.px); }
                }
            }
        }
    }
    private static void report(String event) { try { if (context != null) { ProtectedDiagnostics.record(context, event); } } catch (Throwable ignored) { } }
    private static final class Binding { final String url; final int px; String local = ""; boolean offline = PlaybackOfflineNetwork.offline(); Binding(String url, int px) { this.url = url; this.px = px; } }
    private static final class Tile extends Drawable {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds(); float unit = Math.min(bounds.width(), bounds.height()); float x = bounds.exactCenterX(), y = bounds.exactCenterY();
            paint.setColor(0xff304853); canvas.drawRect(bounds, paint); paint.setColor(0xff9cccdc); paint.setStrokeWidth(unit * .045f);
            canvas.drawLine(x + unit * .11f, y - unit * .2f, x + unit * .11f, y + unit * .12f, paint); canvas.drawLine(x + unit * .11f, y - unit * .2f, x + unit * .27f, y - unit * .14f, paint); canvas.drawOval(x - unit * .1f, y + unit * .04f, x + unit * .13f, y + unit * .2f, paint);
        }
        public void setAlpha(int value) { paint.setAlpha(value); invalidateSelf(); }
        public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        public int getOpacity() { return PixelFormat.OPAQUE; }
    }
}
