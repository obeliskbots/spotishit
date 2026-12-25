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
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.SystemClock;
import android.widget.ImageView;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.request.FutureTarget;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.ui.components.SeenCovers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import kotlin.Pair;

/**
 * Keeps the covers of downloaded songs on the phone, so they are shown without a connection, and
 * decides for every picture whether it is loaded from there.
 */
public final class PlaybackArtwork {
    /** How long a cover that could not be saved is left alone. */
    private static final long RETRY_AFTER_MS = 30000;

    /** The longest side of a saved cover. */
    private static final int LARGEST_SAVED = 768;

    /** A saved cover narrower than this is replaced when the 640 px one can be had. */
    private static final int SMALL_COVER = 600;

    private static final int LARGEST_SOURCE = 20000;
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 4000;
    private static final int DOWNLOAD_LIMIT_MS = 7000;
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(
            1, 1, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(96),
            run -> {
                Thread thread = new Thread(run, "Spotishit-artwork");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    /** The file of the downloaded song for the address of its cover. */
    private static final Map<String, String> AUDIO = new ConcurrentHashMap<>();

    /** When a cover was asked for last. */
    private static final Map<String, Long> ATTEMPTS = new ConcurrentHashMap<>();

    private static final Map<String, Boolean> PENDING = new ConcurrentHashMap<>();
    private static final Map<ImageView, Binding> VIEWS =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile Context context;
    private static volatile PlaybackArtworkStore store;
    private static boolean installed;

    private PlaybackArtwork() {}

    /** Prepares the store once, and saves the covers of songs that were downloaded earlier. */
    public static synchronized void install(Context owner) {
        if (installed || owner == null || PlaybackProfile.secondaryProcess()) {
            return;
        }
        context = owner.getApplicationContext();
        store = new PlaybackArtworkStore(context.getFilesDir());
        installed = true;
        Thread repair = new Thread(PlaybackArtwork::repair, "Spotishit-artwork-repair");
        repair.setDaemon(true);
        repair.start();
    }

    private static void repair() {
        try {
            List<String> covers = new ArrayList<>();
            for (Pair<SongsModel, String> entry : DownloadCacheKt.getDownloadedEntries(context)) {
                String url = entry.getFirst().getCoverUri();
                if (validAudio(entry.getSecond()) && (remote(url) || cacheFile(url))) {
                    AUDIO.put(url, entry.getSecond());
                    covers.add(url);
                }
            }
            for (String url : covers) {
                pin(url, false);
            }
            report("downloaded artwork repair complete; tracks=" + covers.size());
        } catch (Throwable error) {
            report("downloaded artwork repair unavailable=" + error.getClass().getSimpleName());
        }
    }

    private static boolean remote(String url) {
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null
                    && uri.getRawUserInfo() == null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Whether a cover is a file: the picture of a song from an extension with a library, which
     * lies in the app's cache only until newer pictures take its place.
     */
    private static boolean cacheFile(String url) {
        return new File(url).isAbsolute();
    }

    private static boolean validAudio(String path) {
        return DownloadFolder.present(context, path);
    }

    /** Saves the cover of a song that was just downloaded to {@code path}. */
    public static void downloaded(Context owner, SongsModel song, String path) {
        install(owner);
        String url = song.getCoverUri();
        if ((remote(url) || cacheFile(url)) && validAudio(path)) {
            AUDIO.put(url, path);
            ensure(url);
        }
    }

    /**
     * What to load for {@code input}: the saved picture when there is one. Every `GlideImage` calls
     * it, too.
     */
    public static Object model(Object input) {
        PlaybackOfflineSignal.read();
        if (!(input instanceof String) && !(input instanceof Uri)) {
            return input;
        }
        String url = NowArtwork.normalize(input.toString());
        SeenCovers.note(url);
        File local = existingArtwork(url);
        if (local != null) {
            return local;
        }
        if (AUDIO.containsKey(url)) {
            ensure(url);
        }
        return url.equals(input.toString()) ? input : url;
    }

    /**
     * Saves the cover at {@code url} on a thread of its own, unless that was tried a moment ago.
     */
    private static void ensure(String url) {
        if (store == null
                || store.existing(url) != null
                || PENDING.putIfAbsent(url, true) != null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        Long tried = ATTEMPTS.get(url);
        if (tried != null && now - tried < RETRY_AFTER_MS) {
            PENDING.remove(url);
            return;
        }
        try {
            WORK.execute(() -> {
                try {
                    ATTEMPTS.put(url, SystemClock.elapsedRealtime());
                    pin(url, true);
                } finally {
                    PENDING.remove(url);
                }
            });
        } catch (Throwable ignored) {
            PENDING.remove(url);
        }
    }

    /** Reads the original Glide cache entry without depending on a screen's image dimensions. */
    public static byte[] cachedSource(Context owner, String url) {
        RequestManager manager = null;
        FutureTarget<File> target = null;
        try {
            manager = Glide.with(owner);
            target = manager.downloadOnly().load(url).onlyRetrieveFromCache(true).submit();
            File file = target.get(700L, TimeUnit.MILLISECONDS);
            if (file != null && file.length() <= PlaybackArtworkStore.MAX_BYTES) {
                return kotlin.io.FilesKt.readBytes(file);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        } finally {
            try {
                if (manager != null && target != null) {
                    manager.clear(target);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** The cover inside of an audio file, or null. */
    private static byte[] embedded(String path) {
        if (!validAudio(path)) {
            return null;
        }
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            if (DownloadFolder.isDocument(path)) reader.setDataSource(context, Uri.parse(path));
            else reader.setDataSource(path);
            byte[] bytes = reader.getEmbeddedPicture();
            return bytes != null && bytes.length <= PlaybackArtworkStore.MAX_BYTES ? bytes : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                reader.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] fetch(String url) {
        if (PlaybackOfflineNetwork.offline() || !remote(url)) {
            return null;
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Accept", "image/*");
            if (connection.getResponseCode() != 200
                    || connection.getContentLengthLong() > PlaybackArtworkStore.MAX_BYTES) {
                return null;
            }
            return read(connection);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** The body of an answer, or null when it is too large or too slow. */
    private static byte[] read(HttpURLConnection connection) throws IOException {
        try (InputStream input = connection.getInputStream();
                ByteArrayOutputStream body = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            long started = SystemClock.elapsedRealtime();
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (body.size() + count > PlaybackArtworkStore.MAX_BYTES
                        || SystemClock.elapsedRealtime() - started > DOWNLOAD_LIMIT_MS) {
                    return null;
                }
                body.write(buffer, 0, count);
            }
            return body.toByteArray();
        }
    }

    /** A picture as a JPEG of a size worth keeping, or null when it cannot be read. */
    private static byte[] jpeg(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > PlaybackArtworkStore.MAX_BYTES) {
            return null;
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0
                || bounds.outHeight <= 0
                || bounds.outWidth > LARGEST_SOURCE
                || bounds.outHeight > LARGEST_SOURCE) {
            return null;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > LARGEST_SAVED) {
            options.inSampleSize *= 2;
        }
        Bitmap image = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (image == null) {
            return null;
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            return image.compress(Bitmap.CompressFormat.JPEG, 90, output)
                    ? output.toByteArray()
                    : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            image.recycle();
        }
    }

    /**
     * Saves the cover at {@code url} from the picture cache, from the song's file or, with {@code
     * network}, from its address. The songs of a list name the 300 px cover; what is saved for a
     * downloaded song, and written into its file, is the 640 px one when it can be had. A
     * smaller one that was saved earlier is replaced then.
     */
    public static void pin(String url, boolean network) {
        if (store == null) {
            return;
        }
        File saved = store.existing(url);
        if (saved != null && !(network && width(saved) < SMALL_COVER)) {
            return;
        }
        try {
            String large = NowArtwork.large(url);
            byte[] bytes = large == null || large.equals(url) ? null : cover(large, network);
            if (saved == null && bytes == null) {
                bytes = smaller(url, network);
            }
            if (bytes != null && store.save(url, bytes)) {
                PlaybackOfflineSignal.changed();
            }
        } catch (Throwable ignored) {
        }
    }

    /** The cover at {@code url} itself, or the one in the song's file. */
    private static byte[] smaller(String url, boolean network) {
        byte[] bytes = jpeg(cacheFile(url) ? picture(url) : cachedSource(context, url));
        if (bytes == null) {
            bytes = jpeg(embedded(AUDIO.get(url)));
        }
        return bytes == null && network ? jpeg(fetch(url)) : bytes;
    }

    private static byte[] picture(String path) {
        File file = new File(path);
        return file.isFile() && file.length() <= PlaybackArtworkStore.MAX_BYTES
                ? kotlin.io.FilesKt.readBytes(file)
                : null;
    }

    private static byte[] cover(String url, boolean network) {
        byte[] cached = jpeg(cachedSource(context, url));
        return cached == null && network ? jpeg(fetch(url)) : cached;
    }

    private static int width(File picture) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(picture.getAbsolutePath(), bounds);
        return bounds.outWidth;
    }

    /**
     * The request every `GlideImage` starts from, called from the hook in
     * `LibraryHooksClassVisitor`.
     */
    public static <T> RequestBuilder<T> configure(RequestBuilder<T> builder) {
        return configureForCompose(builder).error(new Tile());
    }

    /**
     * Configures a Glide request for Compose image surfaces: caches both original and decoded
     * resources on disk and avoids network fetches only while offline, without installing a static
     * error drawable so Compose can display an animated loading state and retry.
     */
    public static <T> RequestBuilder<T> configureForCompose(RequestBuilder<T> builder) {
        RequestBuilder<T> request = builder.clone().diskCacheStrategy(DiskCacheStrategy.ALL);
        return request.onlyRetrieveFromCache(
                PlaybackOfflineNetwork.offline() && loadsWebImage(request));
    }

    /**
     * Whether {@code request} loads a web address. Glide keeps what a request loads in a private
     * field.
     */
    private static boolean loadsWebImage(RequestBuilder<?> request) {
        try {
            Object input = PlaybackReflect.field(request, "model");
            return (input instanceof String || input instanceof Uri) && remote(input.toString());
        } catch (Exception unavailable) {
            return false;
        }
    }

    /** Existing pinned file for {@code url}, or null when it is not cached. */
    public static File existingArtwork(String url) {
        return store == null ? null : store.existing(url);
    }

    /**
     * Caches the embedded cover of an older download that has no artwork URL. Call off the UI
     * thread.
     */
    public static File embeddedDownloadArtwork(String path) {
        PlaybackArtworkStore cache = store;
        if (cache == null || !validAudio(path)) return null;
        File audio = new File(path);
        DownloadFolder.Saved saved = DownloadFolder.isDocument(path) ? DownloadFolder.find(context, path) : null;
        String key = "download-file:" + path + ":" + (saved == null ? audio.length() + ":" + audio.lastModified()
                : saved.getBytes() + ":" + saved.getModified());
        File existing = cache.existing(key);
        if (existing != null) return existing;
        try {
            byte[] bytes = jpeg(embedded(path));
            return bytes != null && cache.save(key, bytes) ? cache.existing(key) : null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    /**
     * Shows a picture in a view, and again whenever its saved copy or the connection comes or goes.
     */
    public static boolean image(ImageView view, String url, int px) {
        if (view == null || url == null || url.isEmpty()) {
            return false;
        }
        VIEWS.put(view, new Binding(url, px));
        return render(view, url, px);
    }

    private static boolean render(ImageView view, String url, int px) {
        try {
            RequestBuilder<Drawable> request = Glide.with(view).load(model(url));
            configure(request).override(px, px).centerCrop().into(view);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void refreshViews() {
        synchronized (VIEWS) {
            for (Map.Entry<ImageView, Binding> entry : VIEWS.entrySet()) {
                ImageView view = entry.getKey();
                if (view != null && view.isAttachedToWindow()) {
                    refresh(view, entry.getValue());
                }
            }
        }
    }

    private static void refresh(ImageView view, Binding binding) {
        File local = existingArtwork(binding.url);
        String path = local == null ? "" : local.getAbsolutePath();
        boolean offline = PlaybackOfflineNetwork.offline();
        if (path.equals(binding.local) && offline == binding.offline) {
            return;
        }
        binding.local = path;
        binding.offline = offline;
        render(view, binding.url, binding.px);
    }

    private static void report(String event) {
        try {
            if (context != null) {
                ProtectedDiagnostics.record(context, event);
            }
        } catch (Throwable ignored) {
        }
    }

    /** What a view shows, and from where it was loaded last. */
    private static final class Binding {
        final String url;
        final int px;
        String local = "";
        boolean offline = PlaybackOfflineNetwork.offline();

        Binding(String url, int px) {
            this.url = url;
            this.px = px;
        }
    }

    /** A note on a plain ground, for a picture that cannot be loaded. */
    private static final class Tile extends Drawable {
        /** The note's height as a share of the tile; the note is 18 of 24 grid units high. */
        private static final float NOTE_HEIGHT = .42f;

        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Path note;

        /**
         * The note for the current bounds. Every image is given a tile and nearly none shows it, so
         * the note is made when it is drawn.
         */
        private Path note() {
            if (note == null) {
                note = new Path();
                outline(getBounds());
            }
            return note;
        }

        @Override
        protected void onBoundsChange(Rect bounds) {
            if (note != null) outline(bounds);
        }

        private void outline(Rect bounds) {
            float unit = Math.min(bounds.width(), bounds.height()) * NOTE_HEIGHT / 18f;
            note.rewind();
            // Head, stem and flag share one outline, so the note has no seams at any size.
            note.addCircle(-2f, 5f, 4f, Path.Direction.CW);
            note.addRect(0f, -9f, 2f, 5f, Path.Direction.CW);
            note.addRect(0f, -9f, 6f, -5f, Path.Direction.CW);
            Matrix place = new Matrix();
            place.setScale(unit, unit);
            place.postTranslate(bounds.exactCenterX(), bounds.exactCenterY());
            note.transform(place);
        }

        @Override
        public void draw(Canvas canvas) {
            paint.setColor(0xff304853);
            canvas.drawRect(getBounds(), paint);
            paint.setColor(0xff9cccdc);
            canvas.drawPath(note(), paint);
        }

        @Override
        public void setAlpha(int value) {
            paint.setAlpha(value);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }
}
