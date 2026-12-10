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

import java.util.function.Consumer;

final class ProtectedCrashHandler implements Thread.UncaughtExceptionHandler {
    private final Thread.UncaughtExceptionHandler previous;
    private final Consumer<Throwable> recorder;

    ProtectedCrashHandler(Thread.UncaughtExceptionHandler uncaughtExceptionHandler, Consumer<Throwable> consumer) {
        this.previous = uncaughtExceptionHandler;
        this.recorder = consumer;
    }

    @Override
    public void uncaughtException(Thread thread, Throwable th) {
        try {
            this.recorder.accept(th);
            this.previous.uncaughtException(thread, th);
        } catch (Throwable unused) {
            this.previous.uncaughtException(thread, th);
        }
    }
}
