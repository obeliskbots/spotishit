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

final class ProtectedRequestClock {
    private String query;
    private long sequence;
    private long startedAt;
    private boolean waiting;

    ProtectedRequestClock() {
    }

    synchronized long select(String str, long j) {
        if (this.waiting && str != null && str.equals(this.query)) {
            long j2 = this.startedAt;
            if (j < j2 || j - j2 > 120000) {
                this.query = str;
                this.startedAt = j;
                this.waiting = true;
                this.sequence++;
            }
        } else {
            this.query = str;
            this.startedAt = j;
            this.waiting = true;
            this.sequence++;
        }
        return this.sequence;
    }

    synchronized long elapsed(String str, long j) {
        if (str == null || !str.equals(this.query)) {
            return -1L;
        }
        long j2 = this.startedAt;
        if (j >= j2) {
            return j - j2;
        }
        return -1L;
    }

    synchronized void output(String str) {
        if (str == null || !str.equals(this.query)) {
            return;
        }
        this.waiting = false;
    }
}
