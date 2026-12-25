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
package com.music.spotui.video

import android.app.Application
import android.os.Looper
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The copy that covers a video's empty surface when the app comes back into view. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class HeldPictureTest {
    private val copy = ImageBitmap(2, 2)
    private var shown by mutableStateOf(true)
    private var video by mutableIntStateOf(1)
    private var held: ImageBitmap? = null

    private val app = Robolectric.buildActivity(ComponentActivity::class.java).also { app ->
        runLeftoverComposeWork()
        app.setup()
        val view = SurfaceView(app.get())
        app.get().setContent { held = rememberHeldPicture(view, shown, video) { copy } }
        settle()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    @After
    fun close() {
        app.pause().stop().destroy()
    }

    private fun leave() {
        app.pause()
        settle()
        assertNull("the video itself is still on screen", held)
        app.stop()
        shown = false
        settle()
    }

    private fun comeBack() {
        app.start().resume()
        settle()
    }

    @Test
    fun theCopyCoversTheEmptySurfaceUntilTheVideoIsBack() {
        leave()
        comeBack()
        assertSame(copy, held)
        shown = true
        settle()
        assertNull(held)
    }

    @Test
    fun aCopyOfAnotherVideoIsNotShown() {
        leave()
        video++
        comeBack()
        assertNull(held)
    }

    @Test
    fun anEmptySurfaceIsNotCopied() {
        shown = false
        settle()
        app.pause().stop()
        settle()
        comeBack()
        assertNull(held)
    }

    @Test
    fun aCopyLastsWhileTheAppIsLeftAgainBeforeTheVideoIsBack() {
        leave()
        comeBack()
        app.pause().stop()
        settle()
        comeBack()
        assertSame(copy, held)
    }
}
