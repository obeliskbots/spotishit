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
import android.app.Dialog
import android.os.Bundle
import android.os.Looper
import com.music.spotui.drive.DriveStore
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.vibes.Vibes
import java.time.Duration
import java.util.function.Supplier
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

/** The pages the app opens by itself: each stays due until the listener closes it, and a start opens at most one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WhatsNewShownTest {
    private val language = RuntimeEnvironment.getApplication().getSharedPreferences("spotishit_language", 0)

    @Before
    fun chooseLanguage() {
        language.edit().putBoolean("chosen", true).commit()
        WhatsNew.holiday = Supplier { "Christmas" }
        // The offer of Google Drive comes last and asks for Google Play services, which a test has not.
        DriveStore.markIntroShown(context)
        noPageWasClosed()
    }

    @After
    fun today() {
        WhatsNew.holiday = Supplier { Vibes.holidayName() }
        noPageWasClosed()
    }

    private fun noPageWasClosed() = ReflectionHelpers.setStaticField(WhatsNew::class.java, "closedOne", false)

    /** Starts the app; [state] is what a window that is made anew was given. Returns the page that lies over it. */
    private fun started(state: Bundle? = null): Dialog? {
        ShadowDialog.reset()
        WhatsNew.launched(Robolectric.buildActivity(Activity::class.java).setup().get(), state)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return ShadowDialog.getLatestDialog()
    }

    private fun Dialog.close() {
        dismiss()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun aStartAfterAnUpdateShowsOnePageAndTheNextStartTheOther() {
        val notes = started()!!
        notes.close()
        assertSame("nothing follows the notes", notes, ShadowDialog.getLatestDialog())
        assertNull("the same start in a new window", started(Bundle()))

        val christmas = started()!!
        assertFalse(WhatsNew.notesDue(context))
        assertTrue("not closed yet", WhatsNew.christmasDue(context))
        assertTrue("a window made anew shows it again", started(Bundle())!!.isShowing)
        christmas.close()
        assertNull(started())
    }

    @Test
    fun theChristmasPageIsLeftOutAfterChristmas() {
        started()!!.close()
        WhatsNew.holiday = Supplier { null }
        assertNull(started())
    }

    @Test
    fun aNewInstallShowsNothingAfterItsSetup() {
        assertTrue(WhatsNew.notesDue(context))
        OnboardingState.finish(context)
        assertFalse("nothing is new to a new listener", WhatsNew.notesDue(context))
    }

    private fun opened(activity: Activity): Dialog {
        WhatsNew.show(activity)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return ShadowDialog.getLatestDialog()
    }

    @Test
    fun aWindowMadeAnewShowsTheNotesAgain() {
        val first = opened(Robolectric.buildActivity(Activity::class.java).setup().get())
        assertTrue(first.isShowing)

        // Another text size makes the window anew; its dialogs go without being closed.
        val next = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue("not closed yet", WhatsNew.notesDue(next))
        val second = opened(next)
        assertNotSame(first, second)

        second.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("closed by the listener", WhatsNew.notesDue(next))
    }

    /** Someone who comes from a version without other languages is asked for theirs before the notes open. */
    @Test
    fun theNotesFollowTheChoiceOfALanguage() {
        language.edit().clear().commit()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        LanguagePicker.welcome(activity)
        val question = ShadowDialog.getLatestDialog()
        assertSame("the notes do not cover the question", question, opened(activity))

        language.edit().putBoolean("chosen", true).commit()
        question.dismiss()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNotSame("the notes open", question, ShadowDialog.getLatestDialog())
    }
}
