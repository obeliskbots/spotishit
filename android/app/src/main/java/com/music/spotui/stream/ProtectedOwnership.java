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

package com.music.spotui.stream;

import java.util.Map;

public final class ProtectedOwnership {
    private ProtectedOwnership() {
    }

    static boolean matches(String str, long j, String str2, long j2, int i, boolean z) {
        return str != null && str.equals(str2) && j == j2 && j > 0 && i != 3 && z;
    }

    private static Object field(Object obj, String str) throws Exception {
        return PlaybackReflect.field(obj, str);
    }

    public static boolean nativeOwns() {
        return ProtectedSpotify.owns() || providerState() >= 0;
    }

    public static boolean preparing() {
        return ProtectedSpotify.preparing() || providerState() == 0;
    }

    private static int providerState() {
        int iIntValue;
        try {
            Class<?> cls = Class.forName("com.music.spotui.di.SongPlayer");
            String str = (String) field(cls, "currentRequest");
            long jLongValue = ((Number) field(cls, "currentRequestToken")).longValue();
            Class<?> cls2 = Class.forName("com.music.spotui.stream.NbStream");
            synchronized (field(cls2, "LOCK")) {
                Object obj = ((Map) field(cls2, "BY_QUERY")).get(str);
                iIntValue = (obj == null || !matches(str, jLongValue, (String) field(obj, "query"), ((Number) field(obj, "token")).longValue(), ((Number) field(obj, "state")).intValue(), Boolean.TRUE.equals(field(obj, "play")))) ? -1 : ((Number) field(obj, "state")).intValue();
            }
            return iIntValue;
        } catch (Throwable unused) {
            return -1;
        }
    }
}
