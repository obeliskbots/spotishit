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
import android.content.Context
import com.music.spotui.MyApplication
import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.update.AppNotice
import java.text.Bidi
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks how [Lang] finds the translation of a text, and that names are shown as they are written. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LangTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val bundledTable = Lang.bundledTable
    private val defaultLocale = Locale.getDefault()

    private val spanish = mapOf(
        "Home" to "Inicio",
        "Playlist" to "Playlist",
        "Off" to "No",
        "Liked Songs" to "Canciones que te gustan",
        "Live radio" to "Radio en directo",
        "{} songs" to "{} canciones",
        "Unknown artist" to "Artista desconocido",
        "{} radio" to "Radio de {}",
        "{} and {} others" to "{} y {} más",
        "Songs like {}" to "Canciones como {}",
        "Added {} songs to {}" to "{1}: {0} canciones añadidas",
        "No songs found for “{}”" to "No hay canciones para “{}”",
        "Everything you play appears in {} from now on" to "Todo lo que escuches aparecerá en {}",
    )

    @Before
    fun setUp() {
        Lang.bundledTable = Lang.TableReader { _, _ -> SourceLanguageTables.of(spanish) }
        Lang.load(context, "es")
    }

    @After
    fun tearDown() {
        Lang.load(context, Lang.DEFAULT)
        Lang.bundledTable = bundledTable
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun aTemplateIsFoundByItsOwnText() {
        assertEquals("{} canciones", Lang.t("{} songs"))
        assertEquals("12 canciones", Lang.format("{} songs", 12))
        assertEquals("Mix: 3 canciones añadidas", Lang.format("Added {} songs to {}", 3, "Mix"))
    }

    @Test
    fun valuesOfAFormatStayAsTheyAre() {
        assertEquals("Canciones como Home", Lang.format("Songs like {}", "Home"))
        assertEquals("Radio de {}", Lang.format("{} radio", "{}"))
    }

    @Test
    fun composeTranslatesTextsWithNumbersAndCertainTexts() {
        assertEquals("1.204 canciones", Lang.t("1.204 songs"))
        assertEquals("Todo lo que escuches aparecerá en Canciones que te gustan", Lang.t("Everything you play appears in Liked Songs from now on"))
        assertEquals("Playlist · 12 canciones", Lang.t("Playlist · 12 songs"))
    }

    @Test
    fun composeLeavesTitlesThatOnlyLookLikeAText() {
        assertEquals("Love songs", Lang.t("Love songs"))
        assertEquals("Songs like Yesterday", Lang.t("Songs like Yesterday"))
    }

    @Test
    fun namesAreShownAsWritten() {
        assertEquals("Home", Lang.t(Lang.name("Home")))
        assertEquals("Home", Lang.view(Lang.name("Home")))
        assertEquals("Tyler, The Creator", Lang.view(Lang.name("Tyler, The Creator")))
        assertEquals("Playlist · Home", Lang.t("Playlist · " + Lang.name("Home")))
        assertEquals("Love radio", Lang.view(Lang.name("Love radio")))
        assertEquals("Canciones que te gustan", Lang.t(Lang.name("Liked Songs")))
        assertEquals("Radio en directo", Lang.t(Lang.name("Live radio")))
        assertEquals("Artista desconocido · Home", Lang.t(Lang.name(Lang.format("{} · {}", "Unknown artist", "Home"))))
    }

    @Test
    fun ownTextsMayHoldNames() {
        assertEquals("Canciones como Home", Lang.view("Songs like " + Lang.name("Home")))
        assertEquals("No hay canciones para “Off”", Lang.view("No songs found for “Off”"))
        assertEquals("Canciones que te gustan y 3 más", Lang.view("Liked Songs and 3 others"))
    }

    /** Android puts the phone's language in place of the app's before it reports a turned or resized window. */
    @Test
    fun datesKeepTheLanguageOfTheAppWhenTheWindowChanges() {
        Locale.setDefault(Locale.US)
        MyApplication().onConfigurationChanged(context.resources.configuration)
        assertEquals("es", Locale.getDefault().language)
    }

    /** It does the same when another window of the app opens, without reporting anything. */
    @Test
    fun datesKeepTheLanguageOfTheAppWhenAnotherWindowOpens() {
        // Other tests of this process may have installed it for their own application.
        AppNotice::class.java.getDeclaredField("installed").apply { isAccessible = true }.setBoolean(null, false)
        AppNotice.install(context.applicationContext as Application)
        Locale.setDefault(Locale.US)
        Robolectric.buildActivity(Activity::class.java).create()
        assertEquals("es", Locale.getDefault().language)
    }

    @Test
    fun anUnknownTextStaysEnglish() {
        assertEquals("Something else", Lang.t("Something else"))
        assertEquals("Something else", Lang.view("Something else"))
        assertEquals("5 things", Lang.format("{} things", 5))
    }

    @Test
    fun languagesOfLyricsAreNamedInTheAppLanguage() {
        assertEquals("japonés", LyricsTranslator.shownName("ja"))
        assertEquals("", LyricsTranslator.shownName(""))
    }

    @Test
    fun englishNeedsNoTable() {
        Lang.load(context, Lang.DEFAULT)
        assertEquals("Home", Lang.name("Home"))
        assertEquals("Added 3 songs to Mix", Lang.format("Added {} songs to {}", 3, "Mix"))
        assertEquals("Songs like Home", Lang.view("Songs like Home"))
    }

    @Test
    fun latinTextsStayTogetherInALanguageWrittenFromRightToLeft() {
        Lang.bundledTable = Lang.TableReader { _, _ ->
            SourceLanguageTables.of(mapOf("Home" to "الرئيسية", "Automatic" to "تلقائي", "{} of {}" to "{} من {}"))
        }
        Lang.load(context, "ar")
        assertEquals("\u200EHappy Hits!\u200E", Lang.t("Happy Hits!"))
        assertEquals("\u200EVOGUE (feat. Tame Impala)\u200E", Lang.t(Lang.name("VOGUE (feat. Tame Impala)")))
        assertEquals("Bad Bunny", Lang.t("Bad Bunny"))
        assertEquals("الرئيسية", Lang.t("Home"))
        assertEquals("تلقائي · \u200E5.9 GB\u200E", Lang.view("Automatic · 5.9 GB"))
        assertEquals("\u200E2.3 GB\u200E من \u200E5.9 GB\u200E", Lang.view("2.3 GB of 5.9 GB"))
    }

    @Test
    fun aNumberAfterALatinNameStandsBehindItInALanguageWrittenFromRightToLeft() {
        Lang.bundledTable = Lang.TableReader { _, _ -> SourceLanguageTables.of(mapOf("{} songs" to "{} أغنية")) }
        Lang.load(context, "ar")
        for ((shown, seen) in mapOf(
            Lang.t("Test Artist 2 · 8 songs") to "أغنية 8 · Test Artist 2",
            Lang.t("Test Artist 2 · 5 س 28 د") to "د 28 س 5 · Test Artist 2",
            Lang.t("\u2068Test Artist 2\u2069 • 25\u200F/12\u200F/2026 9:18 ص • 3 س") to "س 3 • ص 9:18 2026/12/25 • Test Artist 2",
        )) assertEquals(seen, fromLeftToRight(shown))
        assertEquals("Test Artist 2 · 5.9 GB", fromLeftToRight(Lang.t("Test Artist 2 · 5.9 GB")))
    }

    /** The words of a line in the order in which they stand on screen, for a line that runs from the right. */
    private fun fromLeftToRight(line: String): String {
        val order = Bidi(line, Bidi.DIRECTION_RIGHT_TO_LEFT)
        val runs = Array(order.runCount) { line.substring(order.getRunStart(it), order.getRunLimit(it)) }
        val levels = ByteArray(order.runCount) { order.getRunLevel(it).toByte() }
        val texts = Array(runs.size) { if (levels[it] % 2 == 0) runs[it] else words(runs[it]) }
        Bidi.reorderVisually(levels, 0, texts, 0, texts.size)
        return texts.joinToString("").replace(Regex("[\\u200E\\u200F\\u2066-\\u2069]"), "")
    }

    /** The words of a part that runs from the right, the last one first; each stays readable. */
    private fun words(part: String) = Regex("[\\p{L}\\p{N}]+|.").findAll(part).map { it.value }.toList().reversed().joinToString("")
}
