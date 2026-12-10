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

final class ProtectedContinuity {
    private int lastBuffers;
    private long lastPosition;
    private long lastProgressAt;

    static boolean remembered(long j, long j2, long j3, long j4) {
        return j2 > 0 && j >= j2 && j - j2 < 21600000 && j3 == j4;
    }

    static boolean restoreBrowserInterruption(boolean z, boolean z2, boolean z3, long j, long j2) {
        if (!z || !z2) {
            return false;
        }
        if (z3) {
            return true;
        }
        return j2 > 0 && j >= j2 && j - j2 <= 1000;
    }

    ProtectedContinuity() {
    }

    void reset(long j, long j2, int i) {
        this.lastProgressAt = j;
        this.lastPosition = j2;
        this.lastBuffers = i;
    }

    boolean stalled(long j, boolean z, int i, boolean z2, long j2, int i2, long j3, boolean z3) {
        long j4 = this.lastPosition;
        boolean z4 = j2 < j4 || i2 < this.lastBuffers;
        boolean z5 = j2 > j4 + 50 && i2 > this.lastBuffers;
        boolean z6 = !z || i != 0 || !z2 || z3 || j3 <= 0 || j2 >= j3 - 2000;
        if (z4 || z5 || z6) {
            this.lastProgressAt = j;
        }
        this.lastPosition = j2;
        this.lastBuffers = i2;
        return (z6 || z4 || j - this.lastProgressAt < 6000) ? false : true;
    }
}
