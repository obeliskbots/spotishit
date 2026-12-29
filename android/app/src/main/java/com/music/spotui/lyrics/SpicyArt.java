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
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.LruCache;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The covers of the lyrics screens: loads them, keeps the last ones in memory and on disk, and makes
 * the small blurred picture that the moving backdrop is drawn from.
 */
public final class SpicyArt {
    private static final String IMAGE_URI = "spotify:image:";
    private static final String IMAGE_ADDRESS = "https://i.scdn.co/image/";
    private static final String CACHE_FOLDER = "spicy-art-v2";
    private static final int MAX_CACHED_FILES = 40;

    /** The largest cover that is read, in bytes; also the size of the cache in memory. */
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** The largest edge of a cover that is decoded. */
    private static final int MAX_EDGE = 8192;

    /** The edge that kept covers are made smaller to. */
    private static final int KEPT_EDGE = 512;

    private static final int JPEG_QUALITY = 90;

    /** The edge of the blurred picture. */
    private static final int BLURRED_EDGE = 128;

    private static final int BLUR_PASSES = 8;
    private static final int TIMEOUT_MS = 5000;

    /** How long a cover that could not be loaded is not asked for again. */
    private static final long RETRY_AFTER_MS = 30_000;

    /** Addresses remembered as failed before the list starts over. */
    private static final int MAX_FAILED = 32;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORK =
            new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));

    static {
        WORK.allowCoreThreadTimeOut(true);
    }

    private static final LruCache<String, Entry> CACHE = new LruCache<String, Entry>(MAX_BYTES) {
        @Override
        protected int sizeOf(String address, Entry entry) {
            return entry.jpeg.length + entry.blurred.getAllocationByteCount();
        }
    };

    /** Who waits for each cover that is being loaded. Guarded by itself, as is {@link #FAILED}. */
    private static final Map<String, List<Callback>> PENDING = new HashMap<>();

    /** When loading each cover failed, on the clock of {@link SystemClock#uptimeMillis}. */
    private static final Map<String, Long> FAILED = new HashMap<>();

    /** Limits how many offered covers are held as copies at the same time. */
    private static final Semaphore COPIES = new Semaphore(2);

    private static Context app;

    /** The address of the cover taken last from {@link #offer}. */
    private static String offered = "";

    private SpicyArt() {}

    /** Receives the result of artwork preparation. */
    public interface Callback {
        void ready(Entry entry);
    }

    /** Holds a cached artwork image and its browser URL. */
    public static final class Entry {
        public final String address;
        public final String url;
        public final Bitmap blurred;
        final byte[] jpeg;

        Entry(String address, byte[] jpeg, Bitmap blurred) {
            this.address = address;
            this.url = "file:///android_asset/spicy/art/" + fileName(address);
            this.jpeg = jpeg;
            this.blurred = blurred;
        }

        /** The artwork as JPEG bytes. */
        public byte[] bytes() {
            return jpeg;
        }
    }

    public static void attach(Context context) {
        app = context.getApplicationContext();
    }

    /** The web address of the cover of the song whose lyrics are shown. */
    public static String address() {
        return webAddress(PlayingTrack.cover());
    }

    public static Entry cached(String address) {
        return CACHE.get(address);
    }

    /** Whether a cover can be requested at {@code address}. */
    static boolean loadable(String address) {
        return address.startsWith("https://") || onPhone(address);
    }

    /** Whether {@code address} is the cover of a song file on this phone, which Android serves. */
    private static boolean onPhone(String address) {
        return address.startsWith("content://");
    }

    /** Returns a copy of the original encoded cover already available to the lyrics screen. */
    public static byte[] cachedCover(Context context, String address) {
        Entry memory = cached(address);
        if (memory != null) return memory.jpeg.clone();
        AtomicFile file = file(context, address);
        long length = file.getBaseFile().length();
        try {
            if (length > 0 && length <= MAX_BYTES) return file.readFully();
        } catch (IOException ignored) {
        }
        return null;
    }

    /** Empties the cache in memory. */
    public static void trim() {
        CACHE.evictAll();
        offered = "";
    }

    /**
     * Takes a cover that another part of the app has decoded, so that it need not be loaded again.
     * {@code rawAddress} may be a {@code spotify:image:} address. The picture is copied at once and
     * prepared on another thread; it is left out while two others are being prepared.
     */
    public static void offer(String rawAddress, Bitmap source) {
        String address = rawAddress == null ? "" : webAddress(rawAddress);
        if (app == null || source == null || source.isRecycled()) return;
        if (!address.startsWith("https://")) return;
        if (address.equals(offered) || cached(address) != null) return;
        if (!COPIES.tryAcquire()) return;
        offered = address;

        Bitmap copy;
        try {
            copy = copyForKeeping(source);
        } catch (Throwable ignored) {
            COPIES.release();
            offered = "";
            return;
        }
        try {
            WORK.execute(() -> keepOffered(address, copy));
        } catch (RejectedExecutionException ignored) {
            copy.recycle();
            COPIES.release();
            offered = "";
        }
    }

    /**
     * Hands the cover to {@code callback}: at once when it is in memory, otherwise later on the main
     * thread, with null when it cannot be loaded, at once when that failed within the last
     * 30 seconds. Nobody is called for an address that is not {@link #loadable}.
     */
    public static void request(Context context, String address, Callback callback) {
        attach(context);
        Entry saved = cached(address);
        if (saved != null) {
            if (callback != null) callback.ready(saved);
            return;
        }
        if (!loadable(address)) return;
        boolean failedLately;
        synchronized (PENDING) {
            Long failedAt = FAILED.get(address);
            failedLately = failedAt != null && SystemClock.uptimeMillis() - failedAt < RETRY_AFTER_MS;
        }
        if (failedLately) {
            // The caller is told, so that it asks again later instead of waiting for no answer.
            if (callback != null) callback.ready(null);
            return;
        }
        synchronized (PENDING) {
            boolean loading = PENDING.containsKey(address);
            List<Callback> waiting = PENDING.computeIfAbsent(address, missing -> new ArrayList<>());
            if (callback != null) waiting.add(callback);
            if (loading) return;
        }
        try {
            WORK.execute(() -> load(address));
        } catch (RejectedExecutionException ignored) {
            complete(address, null);
        }
    }

    /** The cover that the lyrics page asks for by its {@link Entry#url}, or null. */
    public static WebResourceResponse response(String url) {
        for (Entry entry : CACHE.snapshot().values()) {
            if (entry.url.equals(url)) {
                return new WebResourceResponse(
                        "image/jpeg", "UTF-8", new ByteArrayInputStream(entry.jpeg));
            }
        }
        return null;
    }

    private static String webAddress(String address) {
        return address.replace(IMAGE_URI, IMAGE_ADDRESS);
    }

    /** The name of the file for {@code address}: its SHA-256 in hexadecimal digits. */
    private static String fileName(String address) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256")
                    .digest(address.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        StringBuilder name = new StringBuilder();
        for (byte value : digest) {
            name.append(Character.forDigit((value >>> 4) & 15, 16));
            name.append(Character.forDigit(value & 15, 16));
        }
        return name.append(".jpg").toString();
    }

    private static Bitmap copyForKeeping(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        float scale = Math.min(1f, (float) KEPT_EDGE / Math.max(width, height));
        Bitmap scaled = Bitmap.createScaledBitmap(
                source,
                Math.max(1, Math.round(width * scale)),
                Math.max(1, Math.round(height * scale)),
                true);
        Bitmap copy = scaled.copy(Bitmap.Config.ARGB_8888, false);
        if (scaled != source) scaled.recycle();
        if (copy == null) throw new IllegalStateException("Artwork copy unavailable");
        return copy;
    }

    private static void keepOffered(String address, Bitmap copy) {
        Entry entry = null;
        try {
            entry = prepare(address, jpeg(copy));
            CACHE.put(address, entry);
        } catch (Throwable ignored) {
        } finally {
            copy.recycle();
            COPIES.release();
            complete(address, entry);
        }
    }

    private static void load(String address) {
        Entry entry = null;
        try {
            entry = cached(address);
            if (entry == null) {
                entry = onPhone(address) ? read(address) : stored(address);
                if (entry == null) entry = download(address);
                CACHE.put(address, entry);
            }
        } catch (Throwable ignored) {
            synchronized (PENDING) {
                if (FAILED.size() > MAX_FAILED) FAILED.clear();
                FAILED.put(address, SystemClock.uptimeMillis());
            }
        } finally {
            complete(address, entry);
        }
    }

    private static AtomicFile file(Context context, String address) {
        return new AtomicFile(new File(new File(context.getCacheDir(), CACHE_FOLDER), fileName(address)));
    }

    /** Reads the cover of a song file. It is not stored, because the phone already has it. */
    private static Entry read(String address) throws IOException {
        try (InputStream input = app.getContentResolver().openInputStream(Uri.parse(address))) {
            if (input == null) throw new IOException("Artwork unavailable");
            return prepare(address, smaller(readAll(input)));
        }
    }

    /** The cover that an earlier download stored, or null when there is none. A damaged file is deleted. */
    private static Entry stored(String address) {
        AtomicFile file = file(app, address);
        try {
            return prepare(address, file.readFully());
        } catch (IOException | RuntimeException ignored) {
            file.delete();
            return null;
        }
    }

    /** Downloads the cover and stores it. */
    private static Entry download(String address) throws IOException {
        byte[] bytes = smaller(fetch(address));
        AtomicFile file = file(app, address);
        File folder = file.getBaseFile().getParentFile();
        folder.mkdirs();
        write(file, bytes);
        prune(folder);
        return prepare(address, bytes);
    }

    private static byte[] fetch(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            try (InputStream input = connection.getInputStream()) {
                return readAll(input);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > MAX_BYTES) throw new IOException("Artwork too large");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    /** The cover encoded again, with an edge of less than twice {@link #KEPT_EDGE}. */
    private static byte[] smaller(byte[] bytes) throws IOException {
        BitmapFactory.Options size = sizeOf(bytes);
        if (size.outWidth <= 0 || size.outHeight <= 0) throw new IOException("Invalid artwork");
        Bitmap bitmap = decode(bytes, size, KEPT_EDGE);
        byte[] smaller = jpeg(bitmap);
        bitmap.recycle();
        return smaller;
    }

    private static void write(AtomicFile file, byte[] bytes) {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(bytes);
            file.finishWrite(output);
        } catch (IOException error) {
            if (output != null) file.failWrite(output);
        }
    }

    /** Deletes the oldest files, so that {@link #MAX_CACHED_FILES} remain. */
    private static void prune(File folder) {
        File[] files = folder.listFiles();
        if (files == null || files.length <= MAX_CACHED_FILES) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = MAX_CACHED_FILES; i < files.length; i++) files[i].delete();
    }

    private static Entry prepare(String address, byte[] bytes) throws IOException {
        BitmapFactory.Options size = sizeOf(bytes);
        if (size.outWidth <= 0 || size.outHeight <= 0
                || size.outWidth > MAX_EDGE || size.outHeight > MAX_EDGE) {
            throw new IOException("Invalid artwork dimensions");
        }
        Bitmap source = decode(bytes, size, BLURRED_EDGE);
        Bitmap small = Bitmap.createScaledBitmap(source, BLURRED_EDGE, BLURRED_EDGE, true);
        if (source != small) source.recycle();
        int[] pixels = new int[BLURRED_EDGE * BLURRED_EDGE];
        small.getPixels(pixels, 0, BLURRED_EDGE, 0, 0, BLURRED_EDGE, BLURRED_EDGE);
        small.recycle();
        Bitmap blurred = Bitmap.createBitmap(
                blur(pixels), BLURRED_EDGE, BLURRED_EDGE, Bitmap.Config.ARGB_8888);
        return new Entry(address, bytes, blurred);
    }

    private static BitmapFactory.Options sizeOf(byte[] bytes) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        return options;
    }

    /** Decodes at the smallest size, by powers of two, whose longer edge is not below {@code edge}. */
    private static Bitmap decode(byte[] bytes, BitmapFactory.Options size, int edge)
            throws IOException {
        int longerEdge = Math.max(size.outWidth, size.outHeight);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = Math.max(1, Integer.highestOneBit(longerEdge / edge));
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Invalid artwork");
        return bitmap;
    }

    private static byte[] jpeg(Bitmap bitmap) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output);
        return output.toByteArray();
    }

    /**
     * Blurs the picture in several passes. Each takes the average of the four pixels that lie
     * diagonally around a pixel, one pixel further away than in the pass before.
     */
    private static int[] blur(int[] pixels) {
        int[] from = pixels;
        int[] to = new int[pixels.length];
        for (int distance = 1; distance <= BLUR_PASSES; distance++) {
            for (int y = 0; y < BLURRED_EDGE; y++) {
                int above = Math.max(0, y - distance) * BLURRED_EDGE;
                int below = Math.min(BLURRED_EDGE - 1, y + distance) * BLURRED_EDGE;
                for (int x = 0; x < BLURRED_EDGE; x++) {
                    int left = Math.max(0, x - distance);
                    int right = Math.min(BLURRED_EDGE - 1, x + distance);
                    to[y * BLURRED_EDGE + x] = average(
                            from[above + left], from[above + right], from[below + left], from[below + right]);
                }
            }
            int[] written = to;
            to = from;
            from = written;
        }
        return from;
    }

    /** The average of four colours, without transparency. */
    private static int average(int a, int b, int c, int d) {
        int red = channel(a, 16) + channel(b, 16) + channel(c, 16) + channel(d, 16);
        int green = channel(a, 8) + channel(b, 8) + channel(c, 8) + channel(d, 8);
        int blue = channel(a, 0) + channel(b, 0) + channel(c, 0) + channel(d, 0);
        return 0xFF000000 | (red / 4) << 16 | (green / 4) << 8 | (blue / 4);
    }

    private static int channel(int color, int shift) {
        return (color >>> shift) & 255;
    }

    private static void complete(String address, Entry entry) {
        List<Callback> waiting;
        synchronized (PENDING) {
            waiting = PENDING.remove(address);
        }
        if (waiting == null) return;
        MAIN.post(() -> {
            for (Callback callback : waiting) callback.ready(entry);
        });
    }
}
