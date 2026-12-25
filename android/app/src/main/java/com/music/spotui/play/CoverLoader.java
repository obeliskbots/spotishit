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

import android.widget.ImageView;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.music.spotui.stream.PlaybackArtwork;

/** Loads covers and portraits into the rows of lists made of Android views. */
public final class CoverLoader {
    private CoverLoader() {}

    /** Shows the picture [url] in [view], cropped to a square of [px], or clears the view. */
    public static void load(ImageView view, String url, int px) {
        if (PlaybackArtwork.image(view, url, px)) {
            return;
        }
        try {
            if (url == null || url.isEmpty()) {
                clear(view);
                return;
            }
            ((RequestBuilder) Glide.with(view).load(url).override(px, px).centerCrop()).into(view);
        } catch (Throwable error) {
            view.setImageDrawable(null);
        }
    }

    /** Empties [view] and ends a request for it that is still running. */
    static void clear(ImageView view) {
        try {
            Glide.with(view).clear(view);
        } catch (Throwable ignored) {
            // Glide refuses a page that has just been closed.
        }
        view.setImageDrawable(null);
    }
}
