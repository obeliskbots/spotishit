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

import com.music.spotui.audio.PlaybackVisualizer;
import com.music.spotui.audio.PlaybackVisualizerFrame;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** How loud the music is now, for the moving background of the lyrics page. */
final class LyricsSound {
    private LyricsSound() {}

    /** Adds how loud each range of the sound is now, from 0 to 1, for the page's background. */
    static void put(JSONObject state) throws JSONException {
        JSONArray levels = new JSONArray();
        float beat = 0;
        try {
            PlaybackVisualizerFrame sound = PlaybackVisualizer.INSTANCE.getFrames().getValue();
            beat = sound.getBeat();
            float[] ranges = {
                sound.getBass(),
                sound.getLowMid(),
                sound.getMid(),
                sound.getHighMid(),
                sound.getTreble()
            };
            for (float range : ranges) levels.put(Math.max(0, Math.min(1, (double) range)));
        } catch (Throwable ignored) {
        }
        state.put("levels", levels).put("beat", Math.max(0, Math.min(1, beat)));
    }
}
