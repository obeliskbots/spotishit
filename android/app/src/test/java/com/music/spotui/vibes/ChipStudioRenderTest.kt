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
package com.music.spotui.vibes

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Opens the Customize editor on the Filter chips part, as Settings search does, and draws it: the
 * Home preview with the live chip bar and the panel of chip styles must compose, lay out and draw.
 * When the `CHIPS_RENDER_OUT` environment variable names a folder, the picture is written there.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ChipStudioRenderTest {

    @Test
    fun customizeOpensOnFilterChipsAndDraws() {
        val context = RuntimeEnvironment.getApplication()
        val intent = Intent(context, VibeStudioActivity::class.java).putExtra("part", "chips")
        val controller = Robolectric.buildActivity(VibeStudioActivity::class.java, intent).setup()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        // Lets the entrance motion of the panel and the chips settle.
        repeat(8) { looper.idleFor(Duration.ofMillis(250)) }
        val root = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1080, 2340)
        looper.idle()
        val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        controller.pause().stop().destroy()

        System.getenv("CHIPS_RENDER_OUT")?.takeIf { it.isNotBlank() }?.let { folder ->
            File(folder).mkdirs()
            File(folder, "studio_chips.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        // The screen is not one flat colour: the preview and the panel were drawn.
        val colours = HashSet<Int>()
        for (y in 0 until 2340 step 24) for (x in 0 until 1080 step 24) colours += bitmap.getPixel(x, y)
        assertTrue("Expected a drawn editor, found ${colours.size} colours", colours.size > 40)
    }
}
