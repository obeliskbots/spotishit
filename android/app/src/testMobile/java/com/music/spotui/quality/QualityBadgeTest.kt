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
package com.music.spotui.quality

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.music.spotui.PagePictures
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.open
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The quality badge of Now Playing: the quality, the mark of the place and the source. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class QualityBadgeTest {
    private val green = Color(SourceColors.SPOTIFY_GREEN)

    @Test
    fun aSavedSongShowsItsQualityAndWhereItLies() {
        val marks = mapOf(QualityPlace.STREAM to emptyList(), QualityPlace.DRIVE to listOf("Google Drive"), QualityPlace.PHONE to listOf("Downloaded"))
        for ((place, mark) in marks) PhoneWindow(320, 568, 1.5f).open({
            QualityBadge(QualityTier.LOSSLESS, QualityMark.NONE, "Qobuz", green, place = place)
        }) {
            assertEquals(listOf("Lossless", "  ·  ", "Qobuz"), texts())
            assertEquals(mark, descriptions())
        }
    }

    @Test
    fun aSavedSongWithoutAKnownSourceHasTheColourOfDownloads() {
        val sources = mapOf("qobuz" to SourceColors.Source("qobuz", 0xFF8AB4FF))
        assertEquals(SourceColors.SPOTIFY_GREEN, SourceColors.forSource("Gone", emptyMap(), sources, saved = true))
        assertEquals(0xFF8AB4FF, SourceColors.forSource("Qobuz", emptyMap(), sources, saved = true))
    }

    @Test
    fun theBadgesAreDrawn() {
        RuntimeEnvironment.setQualifiers("w300dp-h220dp-xxhdpi")
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity).apply {
            setContent {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
                    QualityBadge(QualityTier.LOSSLESS, QualityMark.VERIFIED, "Qobuz", Color(0xFF8AB4FF), place = QualityPlace.DRIVE)
                    QualityBadge(QualityTier.HIGH, QualityMark.NONE, "YouTube", Color(0xFFFF6B6B), place = QualityPlace.DRIVE)
                    QualityBadge(QualityTier.HI_RES, QualityMark.VERIFIED, "Tidal", Color(0xFF2DD4BF), place = QualityPlace.PHONE)
                    QualityBadge(QualityTier.HIGH, QualityMark.NONE, "Downloaded", green, place = QualityPlace.PHONE)
                    QualityBadge(QualityTier.NONE, QualityMark.NONE, "Downloaded", green, place = QualityPlace.PHONE)
                    QualityBadge(QualityTier.LOSSLESS, QualityMark.NONE, "Qobuz", Color(0xFF8AB4FF))
                }
            }
        }
        activity.setContentView(view, ViewGroup.LayoutParams(900, 660))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        view.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(660, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 900, 660)
        PagePictures.save("quality-badges", PagePictures.of(view))
    }
}
