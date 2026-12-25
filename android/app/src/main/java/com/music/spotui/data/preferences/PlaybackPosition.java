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
import android.util.Log;
import com.music.spotui.data.AtomicFiles;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/**
 * The position in the song of the stored session. It is stored every ten seconds while music plays,
 * so it has a small file of its own, which always has the same length and is overwritten in one piece,
 * without the buffers and the change of files of a preference file. The file names the session it
 * belongs to by a random word, its epoch.
 */
public final class PlaybackPosition {
    private static final String EPOCH = "positionEpoch";
    private static final String POSITION = "positionMs";

    private PlaybackPosition() {
    }

    public static void reset(SharedPreferences.Editor editor) {
        editor.putString(EPOCH, UUID.randomUUID().toString()).putLong(POSITION, 0);
    }

    public static void save(Context context, long position) {
        if (position <= 0) return;
        SharedPreferences session = context.getSharedPreferences("PlaybackState", 0);
        String epoch = session.getString(EPOCH, "");
        if (epoch.isEmpty()) {
            epoch = UUID.randomUUID().toString();
            if (!session.edit().putString(EPOCH, epoch).commit()) {
                session.edit().putLong(POSITION, position).apply();
                return;
            }
        }
        try (RandomAccessFile file = new RandomAccessFile(file(context), "rw")) {
            file.write(String.format(Locale.ROOT, "%s %012d", epoch, position).getBytes(StandardCharsets.US_ASCII));
        } catch (IOException error) {
            Log.w("PlaybackPosition", "Position not stored", error);
        }
    }

    public static long read(Context context, SharedPreferences session) {
        String epoch = session.getString(EPOCH, "");
        long saved = session.getLong(POSITION, 0);
        if (epoch.isEmpty()) return saved;
        try {
            String stored = new String(AtomicFiles.readBytes(file(context)), StandardCharsets.US_ASCII);
            if (stored.startsWith(epoch + ' ')) return Long.parseLong(stored.substring(epoch.length() + 1));
        } catch (IOException | NumberFormatException ignored) {
            // No position was stored for this session yet, or its file is incomplete.
        }
        // Up to 2.2.1 the position was in a preference file.
        SharedPreferences old = context.getSharedPreferences("PlaybackPosition", 0);
        return epoch.equals(old.getString(EPOCH, "")) ? old.getLong(POSITION, saved) : saved;
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "playback-position");
    }
}
