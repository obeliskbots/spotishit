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

package com.music.spotui.audio;

import android.util.Log;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

/**
 * Sets the volume of the app's players, so a version switch can keep a new player silent while
 * the outgoing one plays ([holdAllBut]).
 *
 * Every volume change of a player goes through [exo]: crossfades, Direct sessions, standby
 * players and the calls that {@link com.music.spotui.stream.PlaybackReflect} forwards. The system
 * volume is never changed here.
 */
public final class PlayerVolume {
    private static final String TAG = "SpotishitVolume";
    /** While true, every player other than [holdKeep] is kept silent; see [holdAllBut]. */
    private static boolean holding;
    private static Player holdKeep;

    private PlayerVolume() {
    }

    /** Gives [player] the volume [volume] (0 to 1), or 0 while a hold keeps it silent. */
    public static void exo(Player player, float volume) {
        if (player == null) {
            return;
        }
        try {
            player.setVolume(held(player) ? 0f : Math.max(0f, Math.min(1f, volume)));
        } catch (RuntimeException released) {
            Log.w(TAG, "volume apply failed: " + released);
        }
    }

    /**
     * Keeps every player other than [keep] silent until [releaseHold]. Used while a version switch
     * starts the other version of a song in a new player and the outgoing sound keeps playing:
     * the new player must stay silent until the two are blended. The caller sets the volumes after
     * [releaseHold].
     */
    public static synchronized void holdAllBut(Player keep) {
        holding = true;
        holdKeep = keep;
    }

    /** Whether [player] is kept silent by [holdAllBut]. */
    public static synchronized boolean held(Player player) {
        return holding && player != null && player != holdKeep;
    }

    /** Ends [holdAllBut]; the caller sets the volumes. */
    public static synchronized void releaseHold() {
        holding = false;
        holdKeep = null;
    }

    /**
     * Routes a reflective `setVolume` call on an ExoPlayer through [exo], so a hold also covers
     * players whose volume is set by reflection. Returns whether the call was handled.
     */
    public static boolean intercept(Object target, String name, Object[] args) {
        if (!(target instanceof ExoPlayer) || !"setVolume".equals(name) || args == null || args.length != 1 || !(args[0] instanceof Float)) {
            return false;
        }
        exo((ExoPlayer) target, (Float) args[0]);
        return true;
    }
}
