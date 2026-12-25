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
package com.music.spotui.replay

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.music.spotui.PagePictures
import com.music.spotui.R
import com.music.spotui.replay.ui.ReplayStories
import com.music.spotui.replay.ui.ReplayStoryPage
import com.music.spotui.replay.ui.renderReplayPoster
import com.music.spotui.replay.ui.saveToGallery
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** How a Replay is drawn: the story's cards and the picture that is shared or saved. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ReplayPictureTest {
    private val app = RuntimeEnvironment.getApplication()
    private val before = Locale.getDefault()

    @After
    fun tearDown() = Locale.setDefault(before)

    /** Without spaces between the words the whole sentence stood on one line and left the picture at its side. */
    @Test
    fun aSentenceWithoutSpacesStaysInThePicture() {
        Locale.setDefault(Locale.JAPAN)
        val texts = mapOf(
            R.string.rp_replay_artist_start_year to "今年のあなたの音楽の中心には、いつもひとりの",
            R.string.rp_replay_artist_focus to "アーティスト",
            R.string.rp_replay_artist_end to "がいました。何度も戻ってきたその声を聴いてみましょう。",
        )
        val picture = poster(texts, ReplayStoryPage.ARTISTS)
        assertEquals("letters in the margin", 0, brightPixels(picture, picture.width - 60 until picture.width))
    }

    /** The words of a sentence that is read from the right were set from the left, in the wrong order. */
    @Test
    fun aSentenceReadFromTheRightBeginsThere() {
        Locale.setDefault(Locale("ar"))
        val texts = mapOf(
            R.string.rp_replay_artist_start_year to "ا",
            R.string.rp_replay_artist_focus to "ممممممممم",
            R.string.rp_replay_artist_end to "ا",
        )
        val picture = poster(texts, ReplayStoryPage.ARTISTS)
        val columns = (0 until picture.width).filter { x -> brightPixels(picture, x..x) > 0 }
        assertTrue("the sentence ends at ${columns.last()}", columns.last() > picture.width - 100)
    }

    /** On most phones a genre such as "progressive house" was broken in the middle of its first word. */
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun noWordOfTheFirstGenreIsBrokenInTwo() {
        val name = "progressive house"
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val view = ComposeView(GivenTexts(controller.get()))
        view.setContent {
            ReplayStories(replaySummary(genres = listOf(replayEntry(name, 1))), ReplayStoryPage.GENRES, onClose = {}, onShare = {}, paused = true)
        }
        controller.get().setContentView(view)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val layout = textLayout((view.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode, name)
        val lines = (0 until layout.lineCount).map { name.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
        assertEquals(name, lines.joinToString(" "))
        controller.pause().stop().destroy()
    }

    /** With a full storage the button said "Saved", and half a picture stayed in the gallery. */
    @Test
    fun aPictureThatCouldNotBeWrittenIsNotSavedAndLeavesNothing() {
        val resolver = shadowOf(app.contentResolver)
        val row = MediaStore.Images.Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath("1").build()
        resolver.registerOutputStream(row, object : OutputStream() {
            override fun write(byte: Int) = throw IOException("ENOSPC")
        })
        val saved = runBlocking { saveToGallery(app, Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888), "2026") }
        assertEquals("rows made", 1, resolver.insertStatements.size)
        assertFalse(saved)
        assertEquals(listOf(row), resolver.deletedUris)
    }

    /** How the text [text] below [node] is set. */
    private fun textLayout(node: SemanticsNode, text: String): TextLayoutResult {
        fun find(from: SemanticsNode): SemanticsNode? =
            from.takeIf { it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text } ?: from.children.firstNotNullOfOrNull(::find)
        val results = mutableListOf<TextLayoutResult>()
        checkNotNull(find(node)).config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    private fun poster(texts: Map<Int, String>, page: ReplayStoryPage): Bitmap {
        val picture = runBlocking { renderReplayPoster(GivenTexts(app, texts), replaySummary(), "Listener", "01/26", page) }
        PagePictures.save("poster-${Locale.getDefault().language}", picture)
        return picture
    }

    /** How many pixels of the headline in [columns], whose lighter part is drawn half transparent, are much brighter than the background. */
    private fun brightPixels(picture: Bitmap, columns: IntRange): Int = columns.sumOf { x ->
        (HEADLINE_TOP until HEADLINE_BOTTOM).count { y ->
            val pixel = picture.getPixel(x, y)
            minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 150
        }
    }

    private companion object {
        const val HEADLINE_TOP = 300
        const val HEADLINE_BOTTOM = 400
    }
}
