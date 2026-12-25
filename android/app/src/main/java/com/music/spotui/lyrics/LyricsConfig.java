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
import android.content.SharedPreferences;
import com.music.spotui.BuildConfig;
import com.music.spotui.cache.BackgroundBudget;
import com.music.spotui.stream.Tune;
import org.json.JSONException;
import org.json.JSONObject;

/** The listener's lyrics settings in the form every renderer reads. */
final class LyricsConfig {
    private LyricsConfig() {}

    static JSONObject of(Context context) throws JSONException {
        SharedPreferences prefs = context.getSharedPreferences("settings_prefs", 0);
        JSONObject config = new JSONObject()
                .put(
                        "style",
                        BuildConfig.IS_TV
                                ? ""
                                : SpicyLyrics.studioStyle(context) ? "studio" : "classic")
                .put("offset", prefs.getInt("spicy_lyrics_offset", 0))
                .put("scrollLead", prefs.getInt("spicy_lyrics_scroll_lead", 0))
                .put("smooth", prefs.getBoolean("spicy_lyrics_smooth_scroll", true))
                .put("horizontal", prefs.getBoolean("spicy_lyrics_horizontal", false))
                .put("romanized", prefs.getBoolean("spicy_lyrics_romanized", false))
                .put(
                        "seekCompensation",
                        prefs.getBoolean("spicy_lyrics_seek_compensation", true))
                .put(
                        "catalogConfigured",
                        SpicyCatalog.clientKey(context).startsWith("sl_pk_"))
                .put("catalogShared", SpicyCatalog.usesSharedKey(context))
                .put("translate", LyricsTranslator.enabled(context))
                .put("translate_online", LyricsTranslator.onlineAllowed(context))
                .put("translate_to", LyricsTranslator.storedTarget(context));
        Tune.lyrics(config);
        config.put("lightEffects", BackgroundBudget.lowEndDevice(context));
        return config;
    }
}
