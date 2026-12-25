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

package com.music.spotui.dj

import android.app.Application
import android.graphics.BitmapFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Checks the cover file of the DJ's songs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DjCoverFileTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun aCoverThatWasCutOffIsDrawnAgain() {
        val cover = File(DjArt.coverFile(context))
        val whole = cover.readBytes()
        cover.writeBytes(whole.copyOf(whole.size / 2))

        assertArrayEquals(whole, File(DjArt.coverFile(context)).readBytes())
        assertEquals(480, BitmapFactory.decodeFile(cover.path).width)
    }

    @Test
    fun aWholeCoverIsKept() {
        val cover = File(DjArt.coverFile(context))
        cover.setLastModified(1_000_000L)

        DjArt.coverFile(context)

        assertEquals(1_000_000L, cover.lastModified())
    }
}
