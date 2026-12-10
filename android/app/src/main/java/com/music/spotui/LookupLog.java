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

package com.music.spotui;

import android.util.Log;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reports reflective lookups that did not find the class or member they named.
 *
 * <p>Several framework components reach Compose and application code by name. When a name no longer
 * exists the lookup returns a default value and the screen quietly differs from the shipped build,
 * so the failures are written to logcat under the {@code SpotishitLookup} tag. Every distinct
 * description is written once: a healthy run logs nothing, and a broken name costs one string
 * comparison after it has been reported.</p>
 */
public final class LookupLog {
    /** Logcat tag used by every failed lookup. */
    public static final String TAG = "SpotishitLookup";
    private static final int LIMIT = 512;
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private LookupLog() {
    }

    /**
     * Records one failed lookup. The description should name what was looked up, for example
     * {@code method com.music.spotui.di.SongPlayer#getPlayingState/0}.
     */
    public static void missing(String description) {
        if (REPORTED.size() >= LIMIT || !REPORTED.add(description)) {
            return;
        }
        Log.d(TAG, "missing " + description);
    }

    /** Records a member lookup that found no method with the given name and argument count. */
    public static void missingMethod(Class<?> type, String name, int count) {
        missing("method " + type.getName() + "#" + name + "/" + count);
    }

    /** Records a field lookup that found no field with the given name. */
    public static void missingField(Class<?> type, String name) {
        missing("field " + type.getName() + "#" + name);
    }

    /** Records a class lookup that found no class with the given name. */
    public static void missingClass(String name) {
        missing("class " + name);
    }
}
