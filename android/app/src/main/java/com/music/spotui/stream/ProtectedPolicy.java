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

final class ProtectedPolicy {
    static boolean current(String str, long j, String str2, long j2) {
        return str != null && str.equals(str2) && j == j2;
    }

    static boolean duration(long j, long j2) {
        return j > 0 && j2 > 0 && Math.abs(j - j2) <= Math.max(2000L, j2 / 50);
    }

    static boolean gid(String str, String str2) {
        return str2 != null && str2.matches("[0-9a-f]{32}") && str2.equalsIgnoreCase(str);
    }

    static boolean asset(String str, String str2) {
        if (str == null || !str.matches("[0-9a-fA-F]{40}") || str2 == null) {
            return false;
        }
        return str2.startsWith("MP4_") || str2.startsWith("AAC_");
    }

    static boolean canStart(boolean z, boolean z2, long j, long j2) {
        return z && z2 && duration(j, j2);
    }

    private ProtectedPolicy() {
    }
}
