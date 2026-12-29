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

final class ProtectedSeekState {
    private long position;
    private long revision;

    static boolean cachedFailure(long j, long j2, long j3, long j4, long j5) {
        return j2 > 0 && j >= j2 && j3 > j && j3 - j2 <= 21600000 && j4 == j5 && j5 > 0;
    }

    ProtectedSeekState() {
    }

    long request(long j, long j2) {
        this.position = Math.max(0L, Math.min((j2 > 0 ? j2 - 1 : 0L), j));
        long j3 = this.revision + 1;
        this.revision = j3;
        return j3;
    }

    long position() {
        return this.position;
    }

    long revision() {
        return this.revision;
    }

    boolean current(long j) {
        return j == this.revision;
    }
}
