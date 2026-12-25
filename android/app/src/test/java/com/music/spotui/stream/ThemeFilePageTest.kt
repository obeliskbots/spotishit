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
import android.content.Intent
import android.net.Uri
import android.os.Looper
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Saving a colour theme to a chosen file and opening one, away from the main thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThemeFilePageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Editor : ThemeFiles.Receiver {
        var name: String? = null
        var colors: IntArray? = null
        var notice: String? = null

        override fun opened(name: String?, colors: IntArray?) {
            this.name = name
            this.colors = colors
        }

        override fun notice(text: String?) {
            notice = text
        }
    }

    private val context = RuntimeEnvironment.getApplication()
    private val editor = Editor()
    private val nord = ThemeStore.palette(ThemeStore.paletteNamed("Nord")!!)

    /** The page the editor has just started, with the picker's answer [file]. */
    private fun answered(file: Uri?): ThemeFiles {
        val page = Robolectric.buildActivity(ThemeFiles::class.java, shadowOf(context).nextStartedActivity).setup().get()
        val picker = shadowOf(page).nextStartedActivityForResult.intent
        val result = if (file == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
        shadowOf(page).receiveResult(picker, result, Intent().setData(file))
        return page
    }

    private fun waitForEnd(page: Activity) {
        repeat(1000) {
            shadowOf(Looper.getMainLooper()).idle()
            if (page.isFinishing) return
            Thread.sleep(5)
        }
        throw AssertionError("not done in time")
    }

    @Test
    fun aSavedThemeOpensAgain() {
        val file = Uri.fromFile(File(folder.root, "nord.json"))
        ThemeFiles.save(context, "Nord at night", nord, editor)
        val page = answered(file)
        assertFalse("Android lets the app write the file while the page is open", page.isFinishing)
        waitForEnd(page)
        assertEquals("Theme saved to a file", editor.notice)

        ThemeFiles.open(context, editor)
        waitForEnd(answered(file))
        assertEquals("Nord at night", editor.name)
        assertArrayEquals(nord, editor.colors)
    }

    @Test
    fun aFileIsReadAwayFromTheMainThread() {
        var reader: Thread? = null
        val file = Uri.parse("content://files/theme")
        shadowOf(context.contentResolver).registerInputStreamSupplier(file) {
            object : InputStream() {
                override fun read(): Int = -1.also { reader = Thread.currentThread() }
            }
        }
        ThemeFiles.open(context, editor)
        waitForEnd(answered(file))
        assertEquals("Not a Spotishit theme", editor.notice)
        assertNotSame(Looper.getMainLooper().thread, reader)
    }

    @Test
    fun aPickerThatIsClosedChangesNothing() {
        ThemeFiles.open(context, editor)
        assertTrue(answered(null).isFinishing)
        assertEquals(null, editor.notice)
    }
}
