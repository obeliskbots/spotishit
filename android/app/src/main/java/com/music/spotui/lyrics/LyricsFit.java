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
import org.json.JSONObject;

/** Fits the times of loaded lyrics to the recording that plays. */
final class LyricsFit {
    private LyricsFit() {}

    /**
     * The lyrics as shown: the loaded file with the listener's timing for {@code song} added, the
     * automatic timing check undone when the listener turned it off, and the move in {@code fit}
     * measured for the playing recording applied. A "timingInfo" entry tells the renderer what was
     * done. Returns {@code loaded} itself when that fails, and null when nothing is loaded.
     */
    static JSONObject shown(Context context, JSONObject loaded, String song, LyricsRecording.Fit fit) {
        if (loaded == null) return null;
        try {
            boolean auto = context.getSharedPreferences("settings_prefs", 0)
                    .getBoolean("spicy_lyrics_auto_timing", true);
            JSONObject check = loaded.optJSONObject("timingCheck");
            double slope = 1;
            double intercept = 0;
            if (!auto && check != null && check.optBoolean("applied")) {
                double checkedSlope = check.optDouble("slope", 1);
                double checkedIntercept =
                        check.optDouble("interceptMs", check.optDouble("offsetMs", 0));
                if (checkedSlope > 0.5 && checkedSlope < 2) {
                    slope = 1 / checkedSlope;
                    intercept = -checkedIntercept / checkedSlope;
                }
            }
            long recordingShift = 0;
            if (auto && fit != null && "aligned".equals(fit.state)) {
                intercept = fit.slope * intercept + fit.interceptMs;
                slope = fit.slope * slope;
                recordingShift = Math.round(fit.interceptMs);
            }
            int offset = LyricsTrackOffsets.get(context, song);
            intercept += offset;
            boolean moved = slope != 1 || Math.round(intercept) != 0;
            JSONObject shown = moved
                    ? LyricsTiming.transformed(loaded, slope, intercept)
                    : LyricsJson.copyToLines(loaded);
            JSONObject info = new JSONObject()
                    .put("trackOffsetMs", offset)
                    .put("autoApplied", auto && check != null && check.optBoolean("applied"))
                    .put("autoChecked", check != null && check.optBoolean("checked"))
                    .put("autoReference", check == null ? "" : check.optString("reference"))
                    .put("autoOffsetMs", check == null ? 0 : check.optLong("offsetMs"))
                    .put("recording", fit == null ? "" : fit.state)
                    .put("recordingDeltaMs", fit == null ? 0 : fit.deltaMs)
                    .put("recordingShiftMs", recordingShift);
            shown.put("timingInfo", info);
            JSONObject translated = LyricsTranslator.shown(context, song, shown);
            return translated == null ? shown : translated;
        } catch (Throwable error) {
            return loaded;
        }
    }
}
