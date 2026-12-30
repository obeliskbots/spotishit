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

final class ProtectedTimeline {
    private double expected;
    private long last;
    private float rate = 1.0f;
    private long trusted;

    ProtectedTimeline() {
    }

    void reset(long j, long j2) {
        this.last = j;
        this.trusted = j2;
        this.expected = j2;
        this.rate = 1.0f;
    }

    boolean invalid(long j, long j2, float f) {
        if (j < this.last || j2 < 0 || !Float.isFinite(f) || f <= 0f) return true;
        double upper = this.expected + (j - this.last) * (double) Math.max(this.rate, f);
        if (j2 > upper + 2000.0 || j2 < this.trusted - 1000L) return true;
        // Do not accumulate unused time while the player is buffering.
        this.expected = Math.min(upper, (double) j2);
        this.last = j;
        this.rate = f;
        this.trusted = j2;
        return false;
    }

    long trusted() {
        return Math.max(0L, this.trusted);
    }
}
