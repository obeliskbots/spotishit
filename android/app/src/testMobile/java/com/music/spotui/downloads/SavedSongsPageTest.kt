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
package com.music.spotui.downloads

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.music.spotui.PagePictures
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addDownload
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.ui.IconActivity
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.components.StorageBar
import com.music.spotui.ui.components.StorageColors
import com.music.spotui.ui.components.StoragePart
import com.music.spotui.ui.open
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the pages of the downloads and of the songs in Google Drive show above and between their songs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SavedSongsPageTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private val parts = listOf(
        StoragePart("Other apps", 88_000L, "88 GB", StorageColors.Others),
        StoragePart("Downloads", 12_000L, "12 GB", DownloadColors.Accent),
        StoragePart("Cache", 1L, "1 MB", StorageColors.Second),
        StoragePart("Lossy", 0L, "0 MB", StorageColors.Second),
    )

    private fun song(name: String) = SongsModel(id = name.hashCode(), title = name, album = "", singer = "Ada", coverUri = "", url = "song:$name", durationMs = 200_000)

    @Composable
    private fun Page() = Column(Modifier.padding(vertical = 24.dp), Arrangement.spacedBy(12.dp)) {
        StorageBar(parts, total = 128_000L, free = "28 GB", Modifier.padding(horizontal = 16.dp))
        SongOnItsWay(song("Harbour Lights"), board)
        SongOnItsWay(song("Paper Boats"), board, percent = 12)
        SongOnItsWay(song("Night Train"), board)
        SongOnItsWay(song("Slow Tide"), board)
    }

    private val board = DownloadBoard().apply {
        for (name in listOf("Harbour Lights", "Night Train", "Slow Tide")) running("song:$name")
        work("song:Harbour Lights", DownloadBoard.Work.Sending)
        progress("song:Harbour Lights", 0.8f)
        work("song:Night Train", DownloadBoard.Work.Waiting("Qobuz", System.currentTimeMillis() + 65_000L))
        progress("song:Slow Tide", 1f)
        work("song:Slow Tide", DownloadBoard.Work.Saving)
    }

    @Test
    fun theBarNamesWhatFillsTheStorage() {
        for (window in listOf(PhoneWindow(411, 830), PhoneWindow(320, 568, 2f))) window.open({ Page() }) {
            val texts = texts()
            assertEquals("$window", listOf("Other apps", "88 GB", "Downloads", "12 GB", "Cache", "1 MB", "Free space", "28 GB"), texts.take(8))
            assertTrue("$texts", "Uploading · 80%" in texts && "12%" in texts && "Saving" in texts && texts.any { it.matches(Regex("Qobuz · [01]:\\d\\d")) })
            assertEquals("$window", emptyList<String>(), shortened())
        }
    }

    @Test
    fun aDownloadTellsItsQuality() {
        val file = File(context.filesDir, "a.m4a").apply { writeBytes(ByteArray(6_400_000)) }
        val song = song("a")
        assertNull(DownloadSources.formatOf(context, song.url))
        addDownload(context, song, file.path)
        try {
            assertEquals("from its size and length", "AAC 256 kbps", DownloadSources.formatOf(context, song.url))
            DownloadSources.record(context, song.url, DownloadSources.Source("qobuz", "Qobuz", "flac", "flac", 24, 96_000, 0, lossless = true, savedAt = 0L))
            assertEquals("FLAC 24-bit · 96 kHz", DownloadSources.formatOf(context, song.url))
        } finally {
            removeDownload(context, song.id.toString())
            DownloadSources.remove(context, song.url)
        }
    }

    @Test
    fun thePartsAreDrawn() {
        RuntimeEnvironment.setQualifiers("w400dp-h400dp-xhdpi")
        PagePictures.take(context, "saved-songs") {
            val activity = Robolectric.buildActivity(IconActivity::class.java).setup().get()
            val view = ComposeView(activity).apply { setContent { Page() } }
            activity.setContentView(view, ViewGroup.LayoutParams(800, 800))
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 800, 800)
            PagePictures.of(view)
        }
    }
}
