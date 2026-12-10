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

package com.music.spotui.lyrics;

import java.util.List;

/** Framework component for session queue. */
public final class SessionQueue {
    static final int BEFORE = 8;
    static final int SPAN = 40;

    private SessionQueue() {}

    public static int start(List<?> queue, int current) {
        if (queue == null || queue.size() <= SPAN) return 0;
        int size = queue.size();
        int index = Math.max(0, Math.min(current, size - 1));
        return Math.max(0, Math.min(index - BEFORE, size - SPAN));
    }

    public static <T> List<T> window(List<T> queue, int start) {
        if (queue == null || queue.size() <= SPAN) return queue;
        return queue.subList(start, Math.min(queue.size(), start + SPAN));
    }
}
