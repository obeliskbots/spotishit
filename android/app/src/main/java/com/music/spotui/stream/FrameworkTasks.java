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

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class FrameworkTasks {
    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static final Executor WORK = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> new Thread(task, "Spotishit-Links"),
            new ThreadPoolExecutor.DiscardOldestPolicy());

    private FrameworkTasks() { }

    static void message(Context context, String text) {
        MAIN.post(() -> Lang.toast(context, text, Toast.LENGTH_LONG).show());
    }
}
