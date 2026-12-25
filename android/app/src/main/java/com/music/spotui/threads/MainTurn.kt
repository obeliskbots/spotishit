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

package com.music.spotui.threads

import android.os.Handler
import android.os.Looper
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Goes on as soon as the main thread has ended the message it works on, ahead of everything that
 * waits there, such as the next picture. For a caller on the main thread that has to let the code
 * that called it finish first; coming back from a worker would mean to wait in line.
 */
suspend fun afterThisMessage(): Unit = suspendCancellableCoroutine { turn ->
    Handler(Looper.getMainLooper()).postAtFrontOfQueue { turn.resume(Unit) }
}
