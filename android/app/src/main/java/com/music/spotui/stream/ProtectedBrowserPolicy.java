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

final class ProtectedBrowserPolicy {
    private volatile boolean dismissed;

    ProtectedBrowserPolicy() {
    }

    void open() {
        this.dismissed = false;
    }

    void dismiss() {
        this.dismissed = true;
    }

    boolean allowShow() {
        return !this.dismissed;
    }

    boolean visible(boolean z) {
        return z && !this.dismissed;
    }

    static float hiddenOffset(int i, int i2) {
        return Math.max(1, Math.max(i, i2)) + 32.0f;
    }
}
