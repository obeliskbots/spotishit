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
package com.music.spotui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import com.music.spotui.stream.ThemeStore
import java.io.File

/**
 * Pictures of pages in the default theme and in one with the lightest background, for a look at a new page. They are written
 * when the `PAGE_PICTURES` environment variable names a folder.
 */
object PagePictures {
    private val folder: File? = System.getenv("PAGE_PICTURES")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }

    /** Runs [draw], which gives a picture of the page, once for each theme. */
    fun take(context: Context, name: String, draw: () -> Bitmap) {
        val light = ThemeStore.generate(0xFF2F7F86.toInt(), 1f, 0.3f, 0.5f, 0)
        for ((theme, palette) in listOf("dark" to ThemeStore.DEFAULT_PALETTE, "light" to light.joinToString(" ") { "%06X".format(it and 0xFFFFFF) })) {
            ThemeStore.apply(context, theme, palette)
            try {
                save("$name-$theme", draw())
            } finally {
                ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
            }
        }
    }

    fun save(name: String, picture: Bitmap) {
        folder?.let { File(it, "$name.png").outputStream().use { out -> picture.compress(Bitmap.CompressFormat.PNG, 100, out) } }
    }

    /** [view] as it is drawn on the background of the app. */
    fun of(view: View): Bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply { drawColor(ThemeStore.map(ThemeStore.DEFAULT[0])) }.let(view::draw)
    }
}
