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

package com.music.spotui.ui.window

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.home.homeCard
import com.music.spotui.ui.screens.HomeShortcutGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the pages use the width of a window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageWidthTest {
    /** A page [pageWidth] wide with a header and a row in a list, as the pages of the app have them. */
    private fun list(width: Int, height: Int, pageWidth: Int = width) = WindowHost(width, height) {
        val page = if (windowLayout().wide) pageWidth.dp else 0.dp
        CompositionLocalProvider(LocalPageWidth provides page) {
            Box {
                LazyColumn(Modifier.width(pageWidth.dp), contentPadding = pagePadding(bottom = 20.dp)) {
                    item {
                        Box(Modifier.acrossPage().fillMaxWidth().height(50.dp).named("header")) {
                            Box(Modifier.insidePage().fillMaxWidth().height(10.dp).named("title"))
                        }
                    }
                    item { Box(Modifier.fillMaxWidth().height(50.dp).named("row")) }
                }
            }
        }
    }

    @Test
    fun rowsStayInTheMiddleOfAWidePageAndHeadersGoAcrossIt() {
        for ((width, height) in listOf(800 to 1280, 1280 to 800, 841 to 673)) {
            val shown = list(width, height)
            val side = (width - 640) / 2f
            for (part in listOf("row", "title")) {
                assertEquals("$part at $width", side, shown[part].left, 1f)
                assertEquals("$part at $width", width - side, shown[part].right, 1f)
            }
            assertEquals(0f, shown["header"].left, 0f)
            assertEquals(width.toFloat(), shown["header"].right, 0f)
        }
    }

    @Test
    fun aPageBesideThePaneLooksLikeOnAPhone() {
        val shown = list(800, 1280, pageWidth = 424)
        for (part in listOf("row", "title", "header")) {
            assertEquals(part, 0f, shown[part].left, 1f)
            assertEquals(part, 424f, shown[part].right, 1f)
        }
    }

    @Test
    fun phonesKeepTheirPages() {
        for ((width, height) in listOf(360 to 800, 411 to 914, 914 to 411)) {
            val shown = WindowHost(width, height) {
                assertSame(Modifier, Modifier.insidePage())
                assertSame(Modifier, Modifier.acrossPage())
                assertSame(Modifier, Modifier.insideWindow())
                assertSame(Modifier, Modifier.uprightClip())
                assertEquals(0.dp, pageSide())
                assertEquals(2, columnsOnPage(2, atMost = 4))
                assertEquals(3, columnsOnPage(3))
                assertEquals(150.dp, homeCard().width)
                Box(Modifier.pictureAcross(2f).named("picture"))
            }
            assertEquals(width / 2f, shown["picture"].height, 1f)
        }
    }

    @Test
    fun aWidePageHasMoreColumnsAndLargerCovers() {
        for ((width, height, columns) in listOf(Triple(800, 1280, 4), Triple(1280, 800, 4), Triple(673, 841, 3), Triple(600, 960, 3))) {
            WindowHost(width, height) {
                assertEquals("$width", columns, columnsOnPage(2, atMost = 4))
                assertEquals(200.dp, homeCard().cover)
            }
        }
    }

    @Test
    fun theShortcutsOfHomeStandInFourColumnsOnATablet() {
        for ((width, height, columns) in listOf(Triple(1280, 800, 4), Triple(800, 1280, 4), Triple(411, 914, 2), Triple(360, 800, 2))) {
            val names = (1..8).map { "Shortcut $it" }
            val host = WindowHost(width, height) {
                HomeShortcutGrid(rememberNavController(), names.map { HomeItem.Album(it, "", "") })
            }
            assertEquals("$width", columns, names.map { host.text(it).left.toInt() }.distinct().size)
        }
    }

    @Test
    fun pagesOfViewsKeepTheSameWidth() {
        for ((width, height, expected) in listOf(Triple(1280, 800, 640), Triple(800, 1280, 640), Triple(411, 914, 411), Triple(914, 411, 914))) {
            val host = WindowHost(width, height) { }
            val inner = View(host.activity)
            val page = PageScrollView(host.activity).apply { addView(FrameLayout(host.activity).apply { addView(inner) }) }
            page.setPadding(0, 0, 0, 30)
            page.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            page.layout(0, 0, width, height)
            assertEquals("$width x $height", expected, page.getChildAt(0).width)
            assertEquals("$width x $height", (width - expected) / 2, page.getChildAt(0).left)
            assertEquals(30, page.paddingBottom)
        }
    }
}
