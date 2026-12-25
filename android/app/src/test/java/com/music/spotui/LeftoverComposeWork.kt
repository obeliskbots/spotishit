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
package com.music.spotui

import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.ContinuationInterceptor

/**
 * Lets Compose run again after an earlier test ended with work posted to its dispatcher.
 *
 * Compose has one dispatcher for the whole process. The message queue is emptied between the
 * tests while the dispatcher still counts that work, or a frame, as posted, and it never posts
 * anything again. One frame clears that. Called before a test shows its content. The frame has
 * the time of the tests' own clock, as the frames after it do: an animation that starts in a frame
 * of a later time would never end.
 */
internal fun runLeftoverComposeWork() {
    val dispatcher = checkNotNull(AndroidUiDispatcher.Main[ContinuationInterceptor])
    val callback = dispatcher.javaClass.getDeclaredField("dispatchCallback").apply { isAccessible = true }
    (callback.get(dispatcher) as Choreographer.FrameCallback).doFrame(SystemClock.uptimeMillis() * 1_000_000)
}
