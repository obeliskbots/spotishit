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

package com.music.spotui.lyrics

import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.SourceLanguageTables
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Lyrics in the Classic style, as the view that draws them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpicyNativeLyricsViewTest {
    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var lyrics: SpicyNativeLyricsView

    @Before
    fun openLyrics() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        runLeftoverComposeWork()
        SpicyPerformance.foreground(true)
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        lyrics = lyricsView()
        activity.setContent { AndroidView({ lyrics }, Modifier.fillMaxSize()) }
        passFrames(100)
        // The windows of these tests never tell their views that they are visible.
        lyrics.dispatchWindowVisibilityChanged(View.VISIBLE)
        lyrics.setActive(true)
    }

    @After
    fun leave() {
        lyrics.setActive(false)
        controller.pause().stop().destroy()
        SpicyPerformance.foreground(false)
        passFrames(200)
    }

    @Test
    fun aPausedSongOpensAtItsLine() {
        pausedAt(100_000)
        passFrames(500)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(500)
        assertTrue("scrolled by ${scrolled()}", scrolled() > 1_000f)

        // The same lyrics once more, as when they are looked up again, have the same size.
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(500)
        assertTrue("scrolled by ${scrolled()}", scrolled() > 1_000f)
    }

    @Test
    fun knownLinesMoveOnWhileTheyAreLookedUpAgain() {
        playFrom(100_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), true, "Finding your lyrics…")
        passFrames(500)
        assertTrue("scrolled by ${scrolled()}", scrolled() > 1_000f)
    }

    @Test
    fun newLinesAreInTheirPlaceAsSoonAsTheyAreLaidOut() {
        lyrics.setActive(false)
        // Eight lines after a pause of 20 seconds, and one more after another pause.
        val lines = JSONArray()
        fun line(second: Int) = JSONObject().put("text", "At $second").put("start", second * 1_000L).put("end", second * 1_000L + 5_000L)
        repeat(8) { lines.put(line(20 + it * 5)) }
        lines.put(line(100))
        fun layOut(positionMs: Long): List<SpicyNativeMotion.RowState> {
            lyrics = lyricsView()
            lyrics.setLyrics("Song", "Artist", "id", JSONObject().put("mode", "Line").put("lines", lines), false, "")
            pausedAt(positionMs)
            layOutLyrics()
            return rows()
        }
        fun dots(rows: List<SpicyNativeMotion.RowState>) =
            rows.filter { it.kind == SpicyNativeMotion.RowKind.GAP }.map { !it.gapHidden && it.height > 0f }

        val beginning = layOut(2_000)
        assertEquals("the dots of the pauses", listOf(true, false), dots(beginning))
        assertTrue("the last line is sharp", beginning.last().blurPx > 0f)

        assertEquals("the dots of the pauses", listOf(false, true), dots(layOut(80_000)))
        assertTrue("scrolled by ${scrolled()}", scrolled() > 100f)
    }

    @Test
    fun aNewPageStaysWhereTheListenerScrolledTo() {
        lyrics.setActive(false)
        lyrics = lyricsView()
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        pausedAt(100_000)
        lyrics.restoreScroll(40.0)
        layOutLyrics()
        shadowOf(Looper.getMainLooper()).idle()
        controller.get().setContentView(lyrics)
        lyrics.dispatchWindowVisibilityChanged(View.VISIBLE)
        lyrics.setActive(true)
        passFrames(500)
        assertEquals(40f, scrolled(), 1f)
    }

    @Test
    fun wordsOfARightToLeftLineBeginAtTheRight() {
        val text = "\u0645\u0631\u062d\u0628\u0627 \u064a\u0627 \u0635\u062f\u064a\u0642\u064a"
        lyrics.setLyrics("Song", "Artist", "id", timedWords(text), false, "")
        passFrames(200)
        val words = rows().first { it.line.text == text }.visualSegments.first().tokens.filter { !it.isSeparator }
        assertTrue("words at ${words.map { it.layoutX }}", words[0].layoutX > words[1].layoutX && words[1].layoutX > words[2].layoutX)
    }

    @Test
    fun wrappedRowsOfASecondVoiceEndAtTheSameEdge() {
        val text = List(100) { "word" }.joinToString(" ")
        val lines = timedWords(text)
        lines.getJSONArray("lines").getJSONObject(0).put("opposite", true)
        lyrics.setLyrics("Song", "Artist", "id", lines, false, "")
        passFrames(200)
        // The space before a line break takes no room at the edge.
        val ends = rows().first { it.line.text == text }.visualSegments.map { row ->
            row.xOffset + row.tokens.last { !it.isSeparator }.let { it.layoutX + it.layoutWidth }
        }
        assertTrue("rows end at $ends", ends.size > 1 && ends.all { kotlin.math.abs(it - ends.last()) < 0.5f })
    }

    @Test
    fun theCreditsAreWholeWhenTheLinesGetTheRoomOfTheControls() {
        playFrom(1_000)
        lyrics.setLyrics("Song", "Artist", "id", song().put("source", "LRCLIB"), false, "")
        passFrames(1_000)
        val credits = views(lyrics).first { it.contentDescription == "Lyrics credits" }
        val content = credits.parent as View
        // The lines get the room of the controls in one layout pass, as in the player.
        val area = content.parent as View
        val height = area.height + 300
        area.measure(View.MeasureSpec.makeMeasureSpec(area.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        area.layout(0, 0, area.width, height)
        assertTrue(
            "credits end at ${credits.bottom}, drawn to ${content.height - content.paddingBottom}",
            credits.height > 0 && content.height - content.paddingBottom >= credits.bottom,
        )
    }

    @Test
    fun aRightToLeftLineStandsAtTheRight() {
        val text = "\u0645\u0631\u062d\u0628\u0627"
        val lines = JSONArray().put(JSONObject().put("text", text).put("start", 0L).put("end", 5_000L))
        lyrics.setLyrics("Song", "Artist", "id", JSONObject().put("mode", "Line").put("lines", lines), false, "")
        passFrames(200)
        val layout = rows().first { it.line.text == text }.staticLayout as StaticLayout
        assertTrue("from ${layout.getLineLeft(0)} of ${layout.width}", layout.getLineRight(0) >= layout.width - 1f && layout.getLineLeft(0) > 0f)
    }

    /** A line that is timed as a whole is sung from the side it is read from. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRightToLeftLineIsSungFromTheRight() {
        fun brightness(text: String): Pair<Int, Int> {
            lyrics.setActive(false)
            lyrics = lyricsView()
            val lines = JSONArray().put(JSONObject().put("text", text).put("start", 0L).put("end", 10_000L))
            lyrics.setLyrics("Song", "Artist", "id", JSONObject().put("mode", "Line").put("lines", lines), false, "")
            pausedAt(5_000)
            layOutLyrics()
            val view = views(lyrics).first { it.accessibilityNodeProvider != null }
            val draw = view.javaClass.getDeclaredMethod("drawRow", Canvas::class.java, SpicyNativeMotion.RowState::class.java).apply { isAccessible = true }
            val row = rows().first { it.line.text == text }
            row.actualGlow = 0f
            assertEquals(0.5f, row.actualFill, 0.05f)
            val picture = Bitmap.createBitmap(view.width, row.height.toInt() + 80, Bitmap.Config.ARGB_8888)
            draw.invoke(view, Canvas(picture).apply { translate(0f, 40f - row.top) }, row)
            val light = (0 until picture.width).map { x -> (0 until picture.height).maxOf { Color.alpha(picture.getPixel(x, it)) } }
            val ink = light.indexOfFirst { it > 60 }..light.indexOfLast { it > 60 }
            val part = (ink.last - ink.first) / 6
            return light.subList(ink.first, ink.first + part).max() to light.subList(ink.last - part, ink.last).max()
        }
        val word = "\u0645\u0631\u062d\u0628\u0627 "
        val (left, right) = brightness(word.repeat(12).trim())
        assertTrue("left $left, right $right", right > left + 40)
        val (first, last) = brightness("Never ".repeat(12).trim())
        assertTrue("left $first, right $last", first > last + 40)
    }

    @Test
    fun theFirstDragScrollsAfterTheControlsHaveFaded() {
        playFrom(100_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(4_000)
        val before = scrolled()
        drag(from = 1_000f, to = 600f)
        assertTrue("scrolled from $before to ${scrolled()}", scrolled() > before + 200f)
    }

    /** Lyrics are looked up again now and then; the answer is mostly the one already shown. */
    @Test
    fun theSameLyricsAgainLeaveAReaderWhereTheyAre() {
        playFrom(20_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(4_000)
        drag(from = 2_600f, to = 100f)
        val read = scrolled()
        assertTrue("scrolled to $read", read > 2_000f)
        val row = rows().first()
        lyrics.setLyrics("Song", "Artist", "id", song(), true, "Finding your lyrics…")
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(2_000)
        assertEquals("the lines stay where they were scrolled to", read, scrolled(), 2f)
        assertTrue("the lines are not made anew", rows().first() === row)
    }

    @Test
    fun aTouchBringsTheFadedControlsBack() {
        playFrom(100_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(4_000)
        assertTrue("alpha ${controls().alpha}", controls().alpha == 0f)
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 300f))
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_UP, 300f))
        passFrames(500)
        assertTrue("alpha ${controls().alpha}", controls().alpha == 1f)
    }

    /** Retry is seen without the controls, so it is no surprise that a tap on it retries. */
    @Test
    fun retryWorksWhileTheControlsAreFaded() {
        playFrom(100_000)
        lyrics.setLyrics("Song", "Artist", "id", null, false, "Nothing found")
        passFrames(4_000)
        assertTrue("alpha ${controls().alpha}", controls().alpha == 0f)
        val retry = SpicyNativeLyricsView::class.java.getDeclaredField("retryButton").apply { isAccessible = true }.get(lyrics) as View
        var taps = 0
        retry.setOnClickListener { taps++ }
        val at = IntArray(2).also(retry::getLocationInWindow)
        val y = at[1] - IntArray(2).also(lyrics::getLocationInWindow)[1] + retry.height / 2f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            lyrics.dispatchTouchEvent(MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, at[0] + retry.width / 2f, y, 0))
        }
        passFrames(500)
        assertEquals(1, taps)
        assertTrue("alpha ${controls().alpha}", controls().alpha == 1f)
    }

    @Test
    fun theControlsStayWithTalkBack() {
        val manager = lyrics.context.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        playFrom(100_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, 10f))
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_CANCEL, 10f))
        passFrames(5_000)
        assertTrue("alpha ${controls().alpha}", controls().alpha == 1f)
    }

    /** NetEase gives a comma no length of its own: "(21530,630,0)four(22160,0,0), (22160,450,0)join". */
    @Test
    fun aCommaIsLitWithTheWordBeforeIt() {
        fun word(from: Int, to: Int, start: Long, end: Long) = JSONObject().put("from", from).put("to", to).put("start", start).put("end", end)
        val words = JSONArray().put(word(1, 5, 21_530, 22_160)).put(word(5, 6, 22_160, 22_160)).put(word(7, 11, 22_160, 22_610))
        val line = JSONObject().put("text", "(four, join").put("start", 21_530L).put("end", 24_410L).put("words", words)
        fun lit(at: Long): String {
            pausedAt(at)
            lyrics.setLyrics("Song", "Artist", "id", JSONObject().put("mode", "Syllable").put("lines", JSONArray().put(line)), false, "")
            passFrames(500)
            return rows().single { it.kind == SpicyNativeMotion.RowKind.LEAD }.tokens.filter { it.text.isNotBlank() && it.actualFill > 0f }.joinToString("") { it.text }
        }
        assertEquals("before the line", "", lit(10_000))
        assertEquals("while the word is sung", "(four", lit(21_900))
        assertEquals("after it", "(four, join", lit(22_300))
    }

    /** TalkBack moves on from the last line on the screen by asking what holds the lines to scroll. */
    @Test
    fun talkBackReachesTheLinesFurtherDown() {
        pausedAt(20_000)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(500)
        val before = scrolled()
        val lines = SpicyNativeLyricsView::class.java.getDeclaredField("viewport").apply { isAccessible = true }.get(lyrics) as View
        assertTrue("shown as something that scrolls", lines.createAccessibilityNodeInfo().isScrollable)
        assertTrue(lines.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        passFrames(2_000)
        val after = scrolled()
        assertTrue("scrolled from $before to $after", after > before + lines.height / 2)
        assertTrue(lines.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
        assertTrue("scrolled back to ${scrolled()}", scrolled() < after)
    }

    /** As in the Studio style, a translated line is read with its translation. */
    @Test
    fun talkBackReadsTheTranslationOfALine() {
        pausedAt(0)
        val line = JSONObject().put("text", "Nie dokazuj").put("translation", "Don't tease me").put("start", 0L).put("end", 5_000L)
        lyrics.setLyrics("Song", "Artist", "id", JSONObject().put("mode", "Line").put("lines", JSONArray().put(line)), false, "")
        passFrames(500)
        assertEquals("Nie dokazuj\nTranslation: Don't tease me", describedLine(0).contentDescription.toString())
    }

    /** Lyrics without times stay where the reader leaves them, and a line has nothing to jump to. */
    @Test
    fun plainLyricsAreReadAtTheReadersOwnPace() {
        playFrom(100_000)
        val plain = JSONObject().put("mode", "Static").put("lines", JSONArray().apply {
            repeat(40) { put(JSONObject().put("text", "Line $it").put("start", -1L).put("end", -1L)) }
        })
        lyrics.setLyrics("Song", "Artist", "id", plain, false, "")
        passFrames(4_000)
        val top = scrolled()
        assertTrue("opens at its first line, not at $top", top < 100f)
        assertTrue("every line can be read", rows().all { it.kind == SpicyNativeMotion.RowKind.LEAD && !it.active })
        assertTrue("a line is not a button", !describedLine(0).isClickable)
        drag(from = 2_600f, to = 1_600f)
        val read = scrolled()
        assertTrue("scrolled to $read", read > top + 500f)
        passFrames(15_000)
        assertEquals("nothing moves the lines by itself", read, scrolled(), 2f)
    }

    /** What a screen reader is told about the line at this position. */
    /** The page is drawn in three parts, which must meet without a seam. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLinesFadeAtBothEndsOfThePage() {
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        passFrames(500)
        val lines = views(lyrics).first { it.accessibilityNodeProvider != null }.parent as View
        lines.setBackgroundColor(Color.WHITE)
        val page = lines.parent as View
        val picture = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(picture))

        for (y in 0 until page.height) {
            val at = (y + 0.5f) / page.height
            val shown = minOf(at / 0.03f, (0.96f - at) / 0.2f).coerceIn(0f, 1f)
            assertEquals("height $y of ${page.height}", shown * 255f, Color.alpha(picture.getPixel(1, y)).toFloat(), 2f)
        }
    }

    /** A line is recorded again only when its look changed, so the look has to cover all that is drawn. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLineWithTheSameLookIsDrawnTheSame() {
        val words = timedWords("Never stopping now")
        val line = words.getJSONArray("lines").getJSONObject(0)
        line.put("background", JSONArray().put(JSONObject(timedWords("ever on").getJSONArray("lines").getJSONObject(0).toString())))
        words.getJSONArray("lines").put(JSONObject().put("text", "Second line").put("start", 9_000L).put("end", 12_000L))
        playFrom(0)
        lyrics.setLyrics("Song", "Artist", "id", words, false, "")
        val view = views(lyrics).first { it.accessibilityNodeProvider != null }
        fun method(name: String, vararg types: Class<*>) = view.javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }
        val lookOf = method("lookOf", SpicyNativeMotion.RowState::class.java)
        val drawRow = method("drawRow", Canvas::class.java, SpicyNativeMotion.RowState::class.java)
        val before = HashMap<SpicyNativeMotion.RowState, Pair<Any, Bitmap>>()
        var same = 0
        var different = 0
        repeat(80) {
            passFrames(100)
            for (row in rows()) {
                val look = lookOf.invoke(view, row)!!
                val picture = Bitmap.createBitmap(view.width, row.height.toInt() + 80, Bitmap.Config.ARGB_8888)
                drawRow.invoke(view, Canvas(picture).apply { translate(0f, 40f - row.top) }, row)
                val last = before.put(row, look to picture)
                if (last != null && last.first == look) {
                    assertTrue("${row.line.text} at step $it", last.second.sameAs(picture))
                    same++
                } else {
                    different++
                }
            }
        }
        assertTrue("$same the same, $different different", same > 60 && different > 30)
    }

    /** On a TV the bar beside the lyrics has the cover, the title and the time. */
    @Test
    fun theWidePageOfATvHasTheLinesAndTheSettingsOnly() {
        lyrics.setActive(false)
        lyrics = lyricsView(stage = true)
        lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
        layOutLyrics()
        val named = views(lyrics).mapNotNull { it.contentDescription?.toString() }
        assertTrue("$named", "Lyrics settings" in named)
        assertFalse("$named", named.any { it == "Pause" || it == "Play" || it == "Track artwork" })
        assertFalse(views(lyrics).filterIsInstance<TextView>().any { it.text.toString() == "Song" })
        assertTrue("${rows().size} lines", rows().size > 10)
    }

    /** On a TV a line without times of its words is half as bright before it is sung as afterwards. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLineThatWaitsOnATvIsDimmerThanASungOne() {
        fun brightness(stage: Boolean): Pair<Int, Int> {
            lyrics.setActive(false)
            lyrics = lyricsView(stage)
            lyrics.setLyrics("Song", "Artist", "id", song(), false, "")
            pausedAt(100_000)
            layOutLyrics()
            val view = views(lyrics).first { it.accessibilityNodeProvider != null }
            val draw = view.javaClass.getDeclaredMethod("drawRow", Canvas::class.java, SpicyNativeMotion.RowState::class.java).apply { isAccessible = true }
            fun brightest(row: SpicyNativeMotion.RowState): Int {
                row.blurPx = 0f
                val picture = Bitmap.createBitmap(view.width, row.height.toInt() + 80, Bitmap.Config.ARGB_8888)
                draw.invoke(view, Canvas(picture).apply { translate(0f, 40f - row.top) }, row)
                // The first letters of a line that waits are a little brighter, so the end is looked at.
                val layout = row.staticLayout as StaticLayout
                val end = layout.getLineRight(0).toInt()
                return (end * 3 / 4 until end).maxOf { x -> (0 until picture.height).maxOf { Color.alpha(picture.getPixel(x, it)) } }
            }
            val lines = rows().filter { it.kind != SpicyNativeMotion.RowKind.GAP && it.staticLayout != null }
            val active = lines.indexOfFirst { it.active }
            return brightest(lines[active - 1]) to brightest(lines[active + 1])
        }
        val (sung, waiting) = brightness(stage = true)
        assertEquals("sung $sung, waiting $waiting", sung / 2f, waiting.toFloat(), 6f)
        val (sungOnPhone, waitingOnPhone) = brightness(stage = false)
        assertEquals("sung $sungOnPhone, waiting $waitingOnPhone", sungOnPhone.toFloat(), waitingOnPhone.toFloat(), 6f)
    }

    private fun describedLine(index: Int): AccessibilityNodeInfo =
        views(lyrics).firstNotNullOf { it.accessibilityNodeProvider }.createAccessibilityNodeInfo(index)!!

    private fun controls() = views(lyrics).first { it.contentDescription == "Pause" }.parent.parent as View

    /** The bridge belongs to a lyrics page; this one is never shown, so it asks for nothing. */
    private fun lyricsView(stage: Boolean = false): SpicyNativeLyricsView {
        val activity = controller.get()
        val page = SpicyLyrics.build(activity, false, null, "", "", "") as SpicyLyrics
        return SpicyNativeLyricsView(activity, false, stage, page.Bridge())
    }

    /** Lays the page out by itself, without a window that draws it. */
    private fun layOutLyrics() {
        lyrics.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
        lyrics.layout(0, 0, 1080, 900)
    }

    private fun rows(): List<SpicyNativeMotion.RowState> =
        SpicyNativeLyricsView::class.java.getDeclaredField("motion").apply { isAccessible = true }
            .let { (it.get(lyrics) as SpicyNativeMotion.MotionController).rows() }

    /** One line whose words follow each other every half second. */
    private fun timedWords(text: String): JSONObject {
        val words = JSONArray()
        var from = 0
        text.split(' ').forEachIndexed { index, word ->
            words.put(JSONObject().put("text", word).put("from", from).put("to", from + word.length).put("start", index * 500L).put("end", index * 500L + 500L))
            from += word.length + 1
        }
        val line = JSONObject().put("text", text).put("start", 0L).put("end", 5_000L).put("words", words)
        return JSONObject().put("mode", "Syllable").put("lines", JSONArray().put(line))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLayoutFromRightToLeftIsMirroredAsAWhole() {
        SourceLanguageTables.inLanguage(lyrics.context, "ar") {
            // Unit tests run without the manifest, which says so for the app.
            lyrics.context.applicationInfo.flags = lyrics.context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            lyrics.layoutDirection = View.LAYOUT_DIRECTION_RTL
            playFrom(50_000)
            lyrics.setLyrics("Stop The Wedding!", "Artist", "id", song(), false, "")
            passFrames(500)

            val title = views(lyrics).filterIsInstance<TextView>().first { "Stop The Wedding!" in it.text }
            // As the theme of the app sets it in such a language.
            title.textDirection = View.TEXT_DIRECTION_RTL
            passFrames(100)
            val text = title.text.toString()
            assertTrue("the mark stands before the title", title.layout.getPrimaryHorizontal(text.indexOf('!')) > title.layout.getPrimaryHorizontal(text.indexOf('S')))
            val art = views(lyrics).first { it.contentDescription == "Track artwork" }
            assertTrue("title ends at ${(title.parent as View).right}, cover begins at ${art.left}", art.left - (title.parent as View).right >= 20 * lyrics.resources.displayMetrics.density - 1)

            val bar = views(lyrics).first { it.contentDescription == "Playback progress. Drag to seek" }
            val progress = bar.javaClass.getDeclaredField("progress").apply { isAccessible = true }
            bar.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, bar.width * 0.25f, bar.height / 2f, 0))
            assertEquals(0.75f, progress.getFloat(bar), 0.01f)
            val picture = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888).also { bar.draw(Canvas(it)) }
            fun lit(part: Float) = Color.alpha(picture.getPixel((bar.width * part).toInt(), bar.height / 2))
            assertTrue("sung at the right ${lit(0.9f)}, left ${lit(0.1f)}", lit(0.9f) > 200 && lit(0.1f) < 100)
        }
    }

    /** Android 14 cut the end off a long title in a language that is written from right to left. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongTitleKeepsItsEndInArabic() {
        fun lastLine(direction: Int): Int {
            lyrics.setActive(false)
            lyrics = lyricsView()
            lyrics.context.applicationInfo.flags = lyrics.context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            lyrics.layoutDirection = direction
            lyrics.setLyrics("Midnight Rivers (feat. Velvet Horizons) - Extended ".repeat(5), "Artist", "id", song(), false, "")
            layOutLyrics()
            val title = views(lyrics).filterIsInstance<TextView>().first { "Midnight" in it.text }
            assertEquals(direction, title.layoutDirection)
            // As the theme of the app sets it in such a language.
            if (direction == View.LAYOUT_DIRECTION_RTL) title.textDirection = View.TEXT_DIRECTION_RTL
            title.measure(View.MeasureSpec.makeMeasureSpec(title.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            title.layout(0, 0, title.measuredWidth, title.measuredHeight)
            val picture = Bitmap.createBitmap(title.width, title.height, Bitmap.Config.ARGB_8888).also { title.draw(Canvas(it)) }
            val top = title.layout.getLineTop(title.maxLines - 1)
            assertTrue(title.layout.getEllipsisCount(title.maxLines - 1) > 0)
            val ink = (0 until title.width).filter { x -> (top until title.height).any { Color.alpha(picture.getPixel(x, it)) > 60 } }
            return ink.last() - ink.first()
        }
        assertEquals(lastLine(View.LAYOUT_DIRECTION_LTR).toFloat(), lastLine(View.LAYOUT_DIRECTION_RTL).toFloat(), 20f)
    }

    private var downAt = 0L

    private fun touch(action: Int, y: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        return MotionEvent.obtain(downAt, now, action, 200f, y, 0)
    }

    private fun drag(from: Float, to: Float) {
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_DOWN, from))
        repeat(10) {
            passFrames(FRAME_MS)
            lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_MOVE, from + (to - from) * (it + 1) / 10))
        }
        passFrames(200)
        lyrics.dispatchTouchEvent(touch(MotionEvent.ACTION_CANCEL, to))
    }

    private fun playFrom(ms: Long) = SystemClock.elapsedRealtime().let {
        lyrics.setPlayback(ms, 200_000, true, false, false, 1f, "id", it, it)
    }

    private fun pausedAt(ms: Long) = SystemClock.elapsedRealtime().let {
        lyrics.setPlayback(ms, 200_000, false, false, false, 1f, "id", it, it)
    }

    /** How far the lines are scrolled up. */
    private fun scrolled(): Float = views(lyrics).minOf(View::getTranslationY).let { -it }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    /** Forty lines of five seconds each. */
    private fun song() = JSONObject().put("mode", "Line").put("lines", JSONArray().apply {
        repeat(40) { put(JSONObject().put("text", "Line $it").put("start", it * 5_000L).put("end", (it + 1) * 5_000L)) }
    })

    private fun passFrames(ms: Long) = repeat((ms / FRAME_MS).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
