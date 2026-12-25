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

package com.music.spotui.stream

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.music.spotui.data.entity.SongsModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The covers of downloaded songs from an extension with a library, which come as files of the app's cache. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class DownloadedCoverTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun aDownloadKeepsItsCoverWhenTheCacheIsCleared() {
        val app = RuntimeEnvironment.getApplication()
        val cover = File(folder.root, "cover.img")
        cover.outputStream().use { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val audio = File(folder.root, "song.flac").apply { writeText("sound") }
        val song = SongsModel(id = 1, title = "Song", album = "", singer = "", coverUri = cover.path, url = "server:extension/1")

        PlaybackArtwork.downloaded(app, song, audio.path)
        val until = System.currentTimeMillis() + 30_000
        while (PlaybackArtwork.existingArtwork(cover.path) == null && System.currentTimeMillis() < until) Thread.sleep(20)
        cover.delete()

        val kept = PlaybackArtwork.model(cover.path) as? File
        assertNotNull("the cover is kept with the downloads", kept)
        val picture = BitmapFactory.decodeFile(kept!!.path)
        assertEquals(40 to 30, picture.width to picture.height)
    }
}
