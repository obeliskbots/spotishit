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

package com.music.spotui.data.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.UUID;

/** Framework component for playback position. */
public final class PlaybackPosition {
    private PlaybackPosition() {
    }

    public static void reset(SharedPreferences.Editor editor) {
        editor.putString("positionEpoch", UUID.randomUUID().toString()).putLong("positionMs", 0);
    }

    public static void save(Context context, long position) {
        if (position <= 0) return;
        SharedPreferences session = context.getSharedPreferences("PlaybackState", 0);
        String epoch = session.getString("positionEpoch", "");
        if (epoch.isEmpty()) {
            epoch = UUID.randomUUID().toString();
            if (!session.edit().putString("positionEpoch", epoch).commit()) {
                session.edit().putLong("positionMs", position).apply();
                return;
            }
        }
        context.getSharedPreferences("PlaybackPosition", 0).edit()
                .putString("positionEpoch", epoch).putLong("positionMs", position).apply();
    }

    public static long read(Context context, SharedPreferences session) {
        String epoch = session.getString("positionEpoch", "");
        SharedPreferences position = context.getSharedPreferences("PlaybackPosition", 0);
        if (!epoch.isEmpty() && epoch.equals(position.getString("positionEpoch", ""))) {
            return position.getLong("positionMs", session.getLong("positionMs", 0));
        }
        return session.getLong("positionMs", 0);
    }
}
