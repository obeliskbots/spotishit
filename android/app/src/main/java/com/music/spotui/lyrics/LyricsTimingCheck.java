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
import android.util.Log;
import com.music.spotui.stream.LyricsProviders;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Compares the times of found lyrics with those of other sources and corrects them. */
final class LyricsTimingCheck {
    private LyricsTimingCheck() {}

    /**
     * Version of the timing check; raising it checks every saved file again. Version 2 no longer
     * changes the speed of lyrics found by the recording's own identifier.
     */
    static final int VERSION = 2;

    /** Whether the times of {@code data} have not been compared with other sources yet. */
    static boolean due(JSONObject data, long now) {
        if (data == null
                || "Static".equals(data.optString("mode"))
                || "Instrumental".equals(data.optString("mode"))) {
            return false;
        }
        String source = data.optString("source");
        if (source.equals("Spotify") || source.startsWith("Local") || data.optBoolean("imported")) {
            return false;
        }
        JSONObject check = data.optJSONObject("timingCheck");
        if (check == null || check.optInt("version") < VERSION) return true;
        if (check.optBoolean("checked")) return false;
        // A time ahead of now was noted while the device had a wrong date, and counts as long ago.
        long age = now - check.optLong("at");
        return age < 0 || age > 24L * 60 * 60 * 1000;
    }

    /**
     * Compares {@code data} with the catalog's own line timing for the track and with the other
     * provider results of the last lookup, and returns a corrected copy when they agree that every
     * line is early or late (see {@link LyricsTiming#verify}). The result is recorded in
     * "timingCheck" so a saved file is checked once. A correction made by an earlier version of the
     * check is undone first, so the file is judged as the provider sent it. Returns null when
     * nothing changed.
     */
    static JSONObject check(Context context, String spotifyId, JSONObject data, long now) {
        try {
            data = undoEarlierCorrection(data);
            List<LyricsTiming.Reference> references = new ArrayList<LyricsTiming.Reference>();
            boolean reachable = true;
            try {
                JSONObject own = SpicyData.sources.spotify(context, spotifyId);
                if (own != null && "Line".equals(own.optString("mode"))) {
                    references.add(new LyricsTiming.Reference(own, "Spotify", true));
                }
            } catch (Exception error) {
                reachable = false;
            }
            references.addAll(LyricsProviders.references(spotifyId));
            LyricsTiming.Verdict verdict =
                    LyricsTiming.verify(data, references, LyricsProviders.exact(data));
            JSONObject result = verdict.apply
                    ? LyricsTiming.transformed(data, verdict.fit.slope, verdict.fit.interceptMs)
                    : new JSONObject(data.toString());
            JSONObject check = new JSONObject()
                    .put("version", VERSION)
                    .put("at", now)
                    .put("checked", verdict.checked || reachable)
                    .put("reference", verdict.reference)
                    .put("applied", verdict.apply)
                    .put("agreeing", verdict.agreeing);
            if (verdict.fit != null) {
                check.put("offsetMs", verdict.fit.offsetMs)
                        .put("interceptMs", verdict.fit.interceptMs)
                        .put("slope", verdict.fit.slope)
                        .put("matched", verdict.fit.matched)
                        .put("lines", verdict.fit.lines);
            }
            result.put("timingCheck", check);
            Log.i(
                    SpicyData.LOG_TAG,
                    "Timing check "
                            + spotifyId
                            + " source="
                            + data.optString("source")
                            + " reference="
                            + verdict.reference
                            + " applied="
                            + verdict.apply
                            + (verdict.fit == null ? "" : " " + verdict.fit));
            return result;
        } catch (Throwable error) {
            SpicyData.warn("Timing check failed", error);
            return null;
        }
    }

    /**
     * {@code data} with the correction of an earlier timing check reversed, when that check was
     * made by an older version and moved the lyrics. The saved times are slope * t + intercept, so
     * the provider's times are (t - intercept) / slope. Times that the earlier check clamped at
     * zero stay at zero.
     */
    static JSONObject undoEarlierCorrection(JSONObject data) {
        JSONObject check = data == null ? null : data.optJSONObject("timingCheck");
        if (check == null
                || !check.optBoolean("applied")
                || check.optInt("version") >= VERSION) {
            return data;
        }
        double slope = check.optDouble("slope", 1);
        double intercept = check.optDouble("interceptMs", 0);
        if (!(slope > 0) || Double.isNaN(intercept)) return data;
        JSONObject reverted = LyricsTiming.transformed(data, 1 / slope, -intercept / slope);
        reverted.remove("timingCheck");
        return reverted;
    }
}
