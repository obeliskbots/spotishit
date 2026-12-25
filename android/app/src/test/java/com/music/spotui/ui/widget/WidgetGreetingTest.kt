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

package com.music.spotui.ui.widget

import android.app.Application
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SourceLanguageTables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Calendar

/** The second line of the greeting widget names the DJ's preset in the listener's language. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetGreetingTest {
    private fun at(hour: Int) = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 30)
    }.timeInMillis

    /** The line as the widget shows it. */
    private fun shown(hour: Int) = Lang.view(WidgetFeed.greetingLine(false, at(hour)))

    @Test
    fun thePresetIsNamedInEveryLanguage() {
        for (tag in SourceLanguageTables.tags) {
            val table = SourceLanguageTables.read(tag)
            SourceLanguageTables.inLanguage(RuntimeEnvironment.getApplication(), tag) {
                for (hour in 0..23) {
                    val preset = DjWidgetBridge.presetForNow(at(hour))
                    val expected = if (preset == "For you") table["Tap DJ for a mix made for you"] else table.getValue(preset)
                    assertTrue("$tag at $hour: ${shown(hour)}", expected!! in shown(hour))
                }
            }
        }
    }

    @Test
    fun theEnglishLineIsWrittenAsBefore() {
        val lines = (0..23).map(::shown).toSet()
        val presets = listOf("late night", "chill", "feel good", "focus")
        assertEquals(presets.map { "Tap DJ for a $it mix" }.toSet() + "Tap DJ for a mix made for you", lines)
    }
}
