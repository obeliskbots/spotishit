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

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import java.util.function.ObjIntConsumer;

/** The colour that the pages take from the cover of the song, and its change from song to song. */
public final class SpicyPalette {
    private static final int OPAQUE = 0xFF000000;

    /** The colour while no cover was read. */
    private static final int DEFAULT_COLOR = 0xFF17151D;

    /** How much darker the backdrop is than the colour of the cover. */
    private static final double SEED_BRIGHTNESS = .65;

    /** How much stronger a colour gets, as a factor of its distance from grey. */
    private static final double SATURATION = 1.5;

    /** A cover is read at this many points in each direction. */
    private static final int SAMPLES = 12;

    private static final long CHANGE_MS = 700;

    /** The colour each receiver has now and is on its way to. Main thread. */
    private static final WeakHashMap<Object, Transition> TRANSITIONS = new WeakHashMap<>();

    private static volatile int artworkColor = DEFAULT_COLOR;

    private SpicyPalette() {}

    private static final class Transition {
        int current;
        int target;
        ValueAnimator animator;
    }

    /** The colour behind the backdrop until its first picture is there. */
    public static int seed() {
        int color = artworkColor;
        return rgb(
                (int) (channel(color, 16) * SEED_BRIGHTNESS),
                (int) (channel(color, 8) * SEED_BRIGHTNESS),
                (int) (channel(color, 0) * SEED_BRIGHTNESS));
    }

    /**
     * Moves the colour given to [callback] to [target] within 700 ms; the first colour is given at
     * once. [emit] hands a colour to the callback and must not refer to it, because the callback
     * is held weakly.
     */
    public static <T> void animate(T callback, int target, ObjIntConsumer<T> emit) {
        Transition known = TRANSITIONS.get(callback);
        if (known == null) {
            Transition first = new Transition();
            first.current = target;
            first.target = target;
            TRANSITIONS.put(callback, first);
            emit.accept(callback, target);
            return;
        }
        if (known.target == target) return;
        int start = known.current;
        known.target = target;
        if (known.animator != null) known.animator.cancel();
        WeakReference<T> receiver = new WeakReference<>(callback);
        known.animator = ValueAnimator.ofFloat(0, 1);
        known.animator.setDuration(CHANGE_MS);
        known.animator.addUpdateListener(animator -> {
            known.current = between(start, target, (Float) animator.getAnimatedValue());
            T value = receiver.get();
            if (value != null) emit.accept(value, known.current);
            else animator.cancel();
        });
        known.animator.start();
    }

    /** The colour at {@code part} of the way, from 0 to 1. */
    private static int between(int from, int to, float part) {
        return rgb(blend(from, to, 16, part), blend(from, to, 8, part), blend(from, to, 0, part));
    }

    /** One colour channel, [shift] bits from the right, between two colours. */
    private static int blend(int from, int to, int shift, float part) {
        return Math.round(channel(from, shift) * (1 - part) + channel(to, shift) * part);
    }

    /** The colour of these channels, further away from grey. */
    private static int stronger(int red, int green, int blue) {
        double grey = .299 * red + .587 * green + .114 * blue;
        return rgb(
                clamp(grey + (red - grey) * SATURATION),
                clamp(grey + (green - grey) * SATURATION),
                clamp(grey + (blue - grey) * SATURATION));
    }

    /** The mean colour of a cover, made stronger. {@link #seed} follows it from now on. */
    public static int fromBitmap(Bitmap bitmap) {
        if (bitmap == null) return DEFAULT_COLOR;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        if (width <= 0 || height <= 0) return DEFAULT_COLOR;
        double red = 0;
        double green = 0;
        double blue = 0;
        double weight = 0;
        for (int row = 0; row < SAMPLES; row++) {
            int y = Math.min(height - 1, (2 * row + 1) * height / (2 * SAMPLES));
            for (int column = 0; column < SAMPLES; column++) {
                int x = Math.min(width - 1, (2 * column + 1) * width / (2 * SAMPLES));
                int pixel = bitmap.getPixel(x, y);
                double alpha = (pixel >>> 24) / 255.0;
                red += channel(pixel, 16) * alpha;
                green += channel(pixel, 8) * alpha;
                blue += channel(pixel, 0) * alpha;
                weight += alpha;
            }
        }
        if (weight == 0) return DEFAULT_COLOR;
        artworkColor = stronger(clamp(red / weight), clamp(green / weight), clamp(blue / weight));
        return artworkColor;
    }

    private static int rgb(int red, int green, int blue) {
        return OPAQUE | red << 16 | green << 8 | blue;
    }

    private static int channel(int color, int shift) {
        return (color >>> shift) & 255;
    }

    private static int clamp(double value) {
        return Math.max(0, Math.min(255, (int) Math.round(value)));
    }
}
