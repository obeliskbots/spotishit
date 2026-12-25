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
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.music.spotui.PagePictures
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings > Data and storage > Storage location: the phone or a folder of the listener's choice. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h500dp-xhdpi")
class StorageLocationPageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var card: CardProvider

    @Before
    fun insertCard() {
        card = CardProvider.insert(temporary.newFolder("card"))
    }

    @After
    fun forget() = DownloadFolder.choose(context, null)

    /** The page as the settings show it. */
    private class Page(val view: LinearLayout) {
        val texts: List<String> get() = view.all().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }.toList()

        fun row(name: String): View = view.all().first { it.hasOnClickListeners() && (it.contentDescription ?: "").startsWith(name) }

        private fun View.all(): Sequence<View> = sequence {
            yield(this@all)
            if (this@all is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).all())
        }
    }

    private fun open(): Page {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(ScrollView(activity).apply { addView(content) })
        MusicFolder.page(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) {
                assertEquals("Storage location", title)
                content.removeAllViews()
                build.run()
            }
            override fun content() = content
        }, "Data and storage")
        shadowOf(Looper.getMainLooper()).idle()
        return Page(content)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(what, done())
    }

    @Test
    fun thePhoneIsChosenAtFirst() {
        val page = open()
        assertEquals("Phone, selected", page.row("Phone").contentDescription)
        assertTrue("${page.texts}", "Choose folder" in page.texts)
        assertTrue("${page.texts}", MusicFolder.folder(context) in page.texts)
    }

    @Test
    fun aCardThatIsOutIsNamedAndThePhoneCanBeChosen() {
        assertTrue(DownloadFolder.take(context, CardProvider.TREE))
        val there = open()
        assertEquals("SD card/Music, selected", there.row("SD card/Music").contentDescription)
        assertFalse("${there.texts}", "Not available" in there.texts)

        card.out = true
        DownloadFolder.refresh(context)
        val out = open()
        assertTrue("${out.texts}", "Not available" in out.texts)
        assertEquals("Not available", MusicFolder.place(context))

        out.row("Phone").performClick()
        waitFor("the phone is chosen") { DownloadFolder.chosen(context) == null && out.row("Phone").contentDescription == "Phone, selected" }
        assertEquals(MusicFolder.folder(context), MusicFolder.place(context))
    }

    @Test
    fun thePageIsDrawn() {
        PagePictures.take(context, "storage-location-phone") { PagePictures.of(open().view) }
        DownloadFolder.take(context, CardProvider.TREE)
        PagePictures.take(context, "storage-location-card") { PagePictures.of(open().view) }
        card.out = true
        DownloadFolder.refresh(context)
        PagePictures.take(context, "storage-location-card-out") { PagePictures.of(open().view) }
    }
}
