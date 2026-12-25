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

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A look being tried in the Customize editor when Android ends the app's process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomizeKeptTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        CustomizeMode.ui = null
        Appearance.resetAll(context)
    }

    @Test
    fun `the editor continues and Cancel still puts back the old look`() {
        Appearance.applyPalette(context, "My own", Appearance.grow(0xFF3366CC.toInt()))
        val own = Appearance.capture(context)
        val first = open(null)
        Customize.open(first.get())
        val ui = checkNotNull(CustomizeMode.ui)
        ui.show(Part.SEEK)
        Editor(ui, context).design(Design.ALL.first { it.name == "Pitch Black" })
        assertNotEquals(own, Appearance.capture(context))

        val state = save(first)
        CustomizeMode.ui = null
        open(state)

        val again = checkNotNull(CustomizeMode.ui) { "The editor did not continue" }
        assertEquals(EditorPage.PLAYING, again.page)
        assertEquals(Part.SEEK, again.part)
        Editor(again, context).discard()
        assertEquals(own, Appearance.capture(context))
    }

    @Test
    fun `without an open editor nothing opens`() {
        open(save(open(null)))
        assertNull(CustomizeMode.ui)
    }

    /** What an update of the app may leave behind is no reason to fail. */
    @Test
    fun `a look that cannot be read is left out`() {
        val kept = EditorUi(Appearance.capture(context)).write()
        kept.putByteArray("start", byteArrayOf(1, 2, 3))
        assertNull(EditorUi.read(kept))
    }

    private fun open(state: Bundle?) = Robolectric.buildActivity(ComponentActivity::class.java).create(state).also {
        Customize.register(it.get(), CustomizeStage(it.get()))
    }

    /** The state of the activity as the system hands it back: read again from a parcel. */
    private fun save(activity: org.robolectric.android.controller.ActivityController<ComponentActivity>): Bundle {
        val state = Bundle()
        activity.start().resume().pause().stop().saveInstanceState(state)
        val parcel = Parcel.obtain()
        parcel.writeBundle(state)
        parcel.setDataPosition(0)
        return checkNotNull(parcel.readBundle(javaClass.classLoader)).also { parcel.recycle() }
    }
}
