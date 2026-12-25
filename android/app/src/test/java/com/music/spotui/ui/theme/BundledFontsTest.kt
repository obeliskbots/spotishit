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

package com.music.spotui.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Verifies that each bundled font has a file, which draws the weights that the app offers for it. */
class BundledFontsTest {
    private val sources = listOf("src/main", "app/src/main").map(::File).first { it.isDirectory }
    private val bundled = AppFonts.BUILT_IN.filter { it.asset != null }

    /** The file that the packed-assets plugin packages as [font]. */
    private fun source(font: AppFont): File = File(sources, "packed/${font.asset!!.removeSuffix(".xz")}")

    @Test
    fun everyFontHasAFileWithItsWeights() {
        for (font in bundled) {
            val file = FontFile.read(source(font))
            assertNotNull("${font.name} has no readable file", file)
            assertTrue("${font.name} starts at ${file!!.lightest}", file.lightest <= font.lightest)
            assertTrue("${font.name} ends at ${file.boldest}", file.boldest >= font.boldest)
        }
    }

    @Test
    fun everyFileBelongsToAFont() {
        assertEquals(bundled.map { source(it).name }.sorted(), File(sources, "packed/fonts").list()!!.sorted())
    }
}
