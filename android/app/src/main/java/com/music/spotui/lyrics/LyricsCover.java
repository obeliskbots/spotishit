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

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;
import com.music.spotui.threads.Workers;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;

/** Decodes the cover of the song away from the main thread and shows it in the head of the page. */
final class LyricsCover {
    /** Decodes covers and the pictures of contributors, one after the other. */
    static final ExecutorService MEDIA_WORK = Workers.single("Spotishit-native-lyrics-art");
    /** The side of the decoded cover, as large as the full screen shows it at most. */
    private static final int COVER_SIDE = 112;

    /** The cover decoded last. The card and the full screen of a song share it. */
    private static WeakReference<Decoded> lastDecoded = new WeakReference<>(null);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ImageView view;
    private final LyricsMeasures measures;
    private int generation;
    /** The cover that is shown, or null while the placeholder is. */
    private Decoded shown;
    private String address = "";

    LyricsCover(ImageView view, LyricsMeasures measures) {
        this.view = view;
        this.measures = measures;
    }

    /** Another song is shown, so a cover that is still being decoded comes too late. */
    void songChanged() {
        generation++;
        // The decode that was dropped has to be asked for again, also when the next song has the same cover.
        if (shown == null || !shown.address.equals(address)) address = "";
    }

    void set(SpicyArt.Entry entry) {
        if (entry == null || entry.jpeg == null || entry.jpeg.length == 0) return;
        if (entry.address.equals(address) && shown != null) return;
        final String wanted = entry.address;
        address = wanted;
        final int gen = ++generation;
        Decoded shared = lastDecoded.get();
        if (shared != null && shared.address.equals(wanted)) {
            show(shared);
            return;
        }
        final byte[] jpeg = entry.jpeg;
        final int side = measures.dp(COVER_SIDE);
        final Handler main = this.main;
        final WeakReference<LyricsCover> ref = new WeakReference<>(this);
        MEDIA_WORK.execute(() -> {
            final Bitmap image = decode(jpeg, side);
            main.post(() -> {
                LyricsCover cover = ref.get();
                if (image == null || cover == null || gen != cover.generation || !cover.view.isAttachedToWindow()) return;
                Decoded decoded = new Decoded(wanted, image);
                lastDecoded = new WeakReference<>(decoded);
                cover.show(decoded);
            });
        });
    }

    /** Shows the placeholder. The picture itself may still be on another view, so it is not recycled. */
    void clear() {
        view.setImageDrawable(new LyricsCoverPlaceholder());
        shown = null;
    }

    /** Shows the placeholder until the cover is set again. */
    void release() {
        clear();
        address = "";
    }

    private void show(Decoded cover) {
        shown = cover;
        view.setImageBitmap(cover.image);
    }

    /** The picture in {@code jpeg} as a square of {@code side} pixels, or null when it cannot be read. */
    private static Bitmap decode(byte[] jpeg, int side) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(bounds.outWidth, bounds.outHeight) / side));
            Bitmap raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
            if (raw == null) return null;
            Bitmap scaled = Bitmap.createScaledBitmap(raw, side, side, true);
            if (scaled != raw) raw.recycle();
            return scaled;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** The cover from {@code address}, small enough for the head of the page. */
    private static final class Decoded {
        final String address;
        final Bitmap image;

        Decoded(String address, Bitmap image) {
            this.address = address;
            this.image = image;
        }
    }
}
