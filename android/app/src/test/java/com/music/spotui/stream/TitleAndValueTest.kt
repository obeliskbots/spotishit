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

import android.app.Activity
import android.app.Application
import android.text.StaticLayout
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Rows that show a title with its value, on small phones and with large text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class TitleAndValueTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun reset() = RuntimeEnvironment.setFontScale(1f)

    @Test
    fun aSettingsRowKeepsTheWordsOfItsTitle() = eachSize { activity, width ->
        for ((title, value) in listOf(
            "Datensparmodus" to "Aus", "Erscheinungsbild" to "Warmes Vinyl", "Balance und Mono" to "Stereo · Zentriert",
            "Layout der aktuellen Wiedergabe" to "Eigene", "Startseiten-Layout" to "Eigene Reihenfolge",
        )) {
            val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val shown = SettingsKit.row(group, null, title, value) {}
            lay(group, width)
            // Without the margins of the group, the padding of the row and the chevron.
            assertWhole(group, title, line = width - 82)
            assertTrue("$title at $width: the value is not shown", shown.width >= shown.paint.measureText(value.take(3)))
        }
    }

    @Test
    fun theSpeedCardKeepsTheWordsOfItsTitle() = SourceLanguageTables.inLanguage(context, "de") {
        eachSize { activity, width ->
            val card = SpeedCard.Card(activity)
            lay(card, width)
            // Without the padding of the card, the icon and the arrow.
            assertWhole(card, "Geschwindigkeit und Tonhöhe", line = width - 110)
            assertTrue("the speed is cut", text(card, "1.00×").let { it.width >= it.paint.measureText("1.00×") })
        }
    }

    @Test
    fun theTitleOfAPageKeepsItsWords() = eachSize { activity, width ->
        for (name in listOf("Erscheinungsbild", "Layout der aktuellen Wiedergabe", "Datensparmodus")) {
            val group = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            group.addView(SettingsKit.pageTitle(activity, name))
            lay(group, width + 32)
            val title = text(group, name)
            assertWhole(group, name, line = title.width - title.paddingLeft - title.paddingRight)
            assertEquals("$name at $width is cut", 0, title.layout.getEllipsisCount(title.lineCount - 1))
        }
    }

    @Test
    fun aPageTitleWithRoomHasItsUsualSize() {
        val group = LinearLayout(activity(1f)).apply { orientation = LinearLayout.VERTICAL }
        group.addView(SettingsKit.pageTitle(group.context, "Layout der aktuellen Wiedergabe"))
        lay(group, 411)
        assertEquals(30f, text(group, "Layout der aktuellen Wiedergabe").textSize, 0f)
    }

    @Test
    fun theValueStaysBesideATitleThatHasRoom() {
        val group = LinearLayout(activity(1f)).apply { orientation = LinearLayout.VERTICAL }
        val value = SettingsKit.row(group, null, "Sound", "Flat") {}
        lay(group, 330)
        val title = text(group, "Sound")
        assertEquals("on one line", title.top + title.height / 2f, value.top + value.height / 2f, 1f)
        assertEquals("at its end", (value.parent as View).width, value.right)
    }

    private fun activity(text: Float): Activity {
        RuntimeEnvironment.setFontScale(text)
        return Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    /** Calls [check] with the width of a card on screens of 300, 320, 360 and 411 dp. */
    private fun eachSize(check: (Activity, Int) -> Unit) {
        for (text in listOf(1f, 1.3f, 1.5f)) for (screen in listOf(300, 320, 360, 411)) check(activity(text), screen - 32)
    }

    private fun lay(view: View, width: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, width, view.measuredHeight)
    }

    /** Checks that [title] is not cut when it has room on a [line] of its own, and that no line ends inside a word that has room on it. */
    private fun assertWhole(root: ViewGroup, title: String, line: Int) {
        val view = text(root, title)
        val layout = view.layout
        val needs = StaticLayout.Builder.obtain(title, 0, title.length, view.paint, line).build().lineCount
        assertTrue("$title at $line is cut", needs > view.maxLines || layout.getEllipsisCount(layout.lineCount - 1) == 0)
        for (i in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(i)
            val word = title.substring(title.lastIndexOf(' ', end - 1) + 1, title.indexOf(' ', end).let { if (it < 0) title.length else it })
            val broken = title[end - 1] != ' ' && title[end - 1] != '-'
            assertTrue("$title at $line is broken inside $word", !broken || view.paint.measureText(word) > line)
        }
    }

    private fun text(root: ViewGroup, says: String): TextView = all(root).filterIsInstance<TextView>().first { it.text.toString() == says }

    private fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } }.orEmpty())
}
