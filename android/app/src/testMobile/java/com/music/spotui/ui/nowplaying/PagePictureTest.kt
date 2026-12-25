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
package com.music.spotui.ui.nowplaying

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import java.time.Duration
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The picture of the page behind Now Playing, which takes as much memory as a whole window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PagePictureTest {
    private var shown by mutableStateOf(true)

    private fun pass(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    @Test
    fun thePictureIsFreedOnceNothingDrawsItAnyMore() {
        val scope = MainScope()
        val picture = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        scope.freeAfterUse(picture) { shown }
        pass(5_000L)
        assertFalse("it is still drawn", picture.isRecycled)
        shown = false
        pass(20L)
        assertFalse("a frame that began with it may not be done", picture.isRecycled)
        pass(200L)
        assertTrue(picture.isRecycled)
        scope.cancel()
    }
}
