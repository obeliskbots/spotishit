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
import android.app.AlertDialog
import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Presets of the listener's own that are named like a headphone model of AutoEq. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PresetNameTest {
    private lateinit var activity: Activity
    private lateinit var content: LinearLayout

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        activity.setContentView(content)
        SavedEqualizers.saveProfile(activity, EqualizerProfile().apply { correct(MODEL, FloatArray(EqualizerPresets.BANDS.size) { 1f }, -2f) })
    }

    private fun showEqualizer() {
        content.removeAllViews()
        EqualizerPage.open(activity, object : SoundSettings.Host {
            override fun open(title: String?, parent: String?, build: Runnable) = build.run()
            override fun content() = content
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun texts(): List<TextView> = content.descendants().filterIsInstance<TextView>().toList()

    /** The buttons of the presets with this name; the row "Headphones" names the model too. */
    private fun chips(name: String) = texts().filter { it.text.toString() == name && it.isLongClickable }

    @Test
    fun aPresetSavedWhileAModelIsCorrectedIsTheListenersOwn() {
        showEqualizer()
        assertEquals("the correction is in use", 1, texts().count { it.text.toString() == "AutoEq" })
        texts().first { "Save as my preset" in it.text }.let { row -> generateSequence<View>(row) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick() }
        val form = ShadowDialog.getLatestDialog() as AlertDialog
        form.window!!.decorView.let { it as ViewGroup }.descendants().filterIsInstance<EditText>().first().setText(MODEL)
        form.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val name = SavedEqualizers.profile(activity).preset
        assertNotNull("the preset is saved", EqualizerPresets.presetBands(activity, name))
        assertEquals("AutoEq is no longer named", 0, texts().count { it.text.toString() == "AutoEq" })
        assertEquals(1, texts().count { it.text.toString() == "Your saved preset" })
        delete(name)
    }

    @Test
    fun aPresetSavedEarlierUnderTheNameOfTheModelCanBeDeleted() {
        EqualizerPresets.saveUserPreset(activity, MODEL, FloatArray(EqualizerPresets.BANDS.size) { 2f })
        showEqualizer()
        assertEquals("the name is listed once", 1, chips(MODEL).size)
        delete(MODEL)
    }

    @Test
    fun theCorrectionItselfIsNotAPreset() {
        showEqualizer()
        chips(MODEL).single().performLongClick()
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun aPresetWithTheNameOfTheModelIsNamedWhenItsCurveIsDragged() {
        EqualizerPresets.saveUserPreset(activity, MODEL, FloatArray(EqualizerPresets.BANDS.size) { 2f })
        showEqualizer()
        drag { graph -> EqualizerPresets.BANDS.indices.forEach { graph.listener.moved(it, 2f) } }
        assertTheListenersPresetIsNamed()
        // The page is opened again: what was saved tells the two apart as well.
        showEqualizer()
        assertTheListenersPresetIsNamed()
    }

    @Test
    fun aDragThatAndroidTakesOverLeavesTheCorrection() {
        EqualizerPresets.saveUserPreset(activity, MODEL, FloatArray(EqualizerPresets.BANDS.size) { 2f })
        showEqualizer()
        val graph = content.descendants().filterIsInstance<EqualizerGraph>().single()
        EqualizerPresets.BANDS.indices.forEach { graph.listener.moved(it, 2f) }
        graph.listener.taken()
        showEqualizer()
        assertEquals("AutoEq", 1, texts().count { it.text.toString() == "AutoEq" })
    }

    @Test
    fun aCorrectionSavedByAnEarlierVersionIsStillOne() {
        val saved = EqualizerProfile().apply { correct(MODEL, FloatArray(EqualizerPresets.BANDS.size) { 1f }, -2f) }.json()
        saved.remove("corrected")
        assertTrue(EqualizerProfile.parse(saved.toString()).corrected())
        saved.put("preset", "Custom")
        assertFalse(EqualizerProfile.parse(saved.toString()).corrected())
    }

    private fun drag(moves: (EqualizerGraph) -> Unit) {
        val graph = content.descendants().filterIsInstance<EqualizerGraph>().single()
        moves(graph)
        graph.listener.done()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertTheListenersPresetIsNamed() {
        assertEquals(MODEL, SavedEqualizers.profile(activity).preset)
        assertEquals("AutoEq is not named", 0, texts().count { it.text.toString() == "AutoEq" })
        assertEquals(1, texts().count { it.text.toString() == "Your saved preset" })
        assertEquals("only the preset has the name, not the row \"Headphones\"", 1, texts().count { it.text.toString() == MODEL })
    }

    private fun delete(name: String) {
        ShadowDialog.reset()
        chips(name).single().performLongClick()
        assertNotNull("the listener is asked", ShadowDialog.getLatestDialog())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(EqualizerPresets.presetBands(activity, name))
    }

    private fun ViewGroup.descendants(): Sequence<View> = sequence {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            yield(child)
            if (child is ViewGroup) yieldAll(child.descendants())
        }
    }

    private companion object {
        const val MODEL = "Sony WH-1000XM4"
    }
}
