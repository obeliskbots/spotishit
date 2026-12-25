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

package com.music.spotui.ui

import android.animation.ValueAnimator
import android.app.Application
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.music.spotui.bedtime.Bedtime
import com.music.spotui.PagePictures
import com.music.spotui.modes.AppModes
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.ui.bedtime.BedtimeSetup
import com.music.spotui.ui.drive.DrivePage
import com.music.spotui.ui.onboarding.OnboardingScreen
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.PermissionsScreen
import com.music.spotui.ui.onboarding.ballBeside
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.screens.SpotifySignInFlow
import com.music.spotui.update.ReleaseNotesPage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every step of the first start, and the notes after an update, in small windows, lying phones, with large
 * text, navigation buttons and in other languages: each control can be reached and touched, and no text is shortened or broken.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class FirstStartFitsTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val windows = listOf(
        PhoneWindow(320, 568, buttons = 48), PhoneWindow(360, 640, 1.3f, buttons = 48),
        PhoneWindow(320, 568, 2f, buttons = 48), PhoneWindow(640, 320, 1.3f),
    )

    @Before
    fun prepare() {
        // Pages stand still, as with Android's animations switched off.
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        animatorScale(0f)
        // What Google Play services look for in the manifest, which unit tests do not have.
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData =
            Bundle().apply { putInt("com.google.android.gms.version", 12_451_000) }
    }

    @After
    fun reset() {
        AppModes.setModes(app, spotify = true, local = false, chosen = false)
        app.getSharedPreferences(Bedtime.PREFS, 0).edit().clear().commit()
        Bedtime.resetForTest()
        animatorScale(1f)
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun welcome() = fits { OnboardingScreen(rememberNavController()) }

    @Test
    fun language() = fits({ press(Lang.t("Get started")) }) { OnboardingScreen(rememberNavController()) }

    @Test
    fun modes() {
        OnboardingState.saveStep(app, "MODES")
        fits { OnboardingScreen(rememberNavController()) }
    }

    /** On a phone of 16:9 the second mode lay below the edge, where nothing told that it is there. */
    @Test
    fun bothListeningModesAreSeenAtOnce() {
        OnboardingState.saveStep(app, "MODES")
        val window = PhoneWindow(411, 731, buttons = 48)
        for (language in listOf("en", "de")) inLanguage(language) {
            val local = window.open({ OnboardingScreen(rememberNavController()) }) {
                ready {}
                controls().filter { it.name.startsWith(Lang.t("Local")) }
            }
            assertEquals(language, 1, local.size)
            // In a language with long words the end of its card may lie below the edge.
            val seen = local.single().run { seen.height / whole.height }
            assertTrue("$language $seen", seen >= if (language == "en") 1f else 0.7f)
        }
        // Phones on which the page fits are drawn as before.
        lateinit var balls: List<Dp>
        PhoneWindow(411, 890).open({ balls = listOf(ballBeside(58.dp, 764.dp, 780.dp), ballBeside(58.dp, 764.dp, 660.dp)) }) {}
        assertEquals(listOf(58.dp, 0.dp), balls)
    }

    /** Choosing a language restarts the app at the modes; from there Back still leads to the choice, for a wrong tap. */
    @Test
    fun aWrongLanguageIsCorrectedWithBack() = inLanguage("de") {
        app.getSharedPreferences("spotishit_language", 0).edit().putString("tag", "de").putBoolean("chosen", true).commit()
        OnboardingState.saveStep(app, "MODES")
        lateinit var activity: ComponentActivity
        val texts = PhoneWindow(411, 890).open({ activity = it; OnboardingScreen(rememberNavController()) }) {
            ready { activity.onBackPressedDispatcher.onBackPressed() }
            texts()
        }
        assertTrue("$texts", Lang.t("Choose your language") in texts)
        // Tests run without the list of languages, where its tag stands for the name.
        assertTrue("$texts", Lang.format("Continue in {}", "de") in texts)
    }

    /** With "Remove animations" the parts of a step do not arrive one after another. */
    @Test
    fun withoutAnimationsEveryPartIsThereAtOnce() {
        val color = PhoneWindow(320, 568).open({ Box(Modifier.riseIn(60_000).size(40.dp).background(Color.Red)) }) { picture().getPixel(20, 20) }
        assertEquals(Color.Red.toArgb(), color)
    }

    @Test
    fun signIn() = fits { SpotifySignInFlow(onSession = { _, _, _ -> }) }

    @Test
    fun drive() = fits { DrivePage({}, {}) }

    @Test
    fun bedtime() = fits(besides = listOf("Bedtime", "Wake up")) { BedtimeSetup {} }

    @Test
    fun permissions() {
        AppModes.setModes(app, spotify = false, local = true, chosen = true)
        fits { PermissionsScreen(rememberNavController()) }
    }

    @Test
    fun whatIsNew() {
        fits { ReleaseNotesPage("2.3.0") {} }
        PagePictures.take(app, "whats-new") { PhoneWindow(411, 890, fine = true).open({ ReleaseNotesPage("2.3.0") {} }) { picture() } }
    }

    /** [besides] are controls for screen readers alone; a finger turns the dial they stand in. */
    private fun fits(open: ShownPage.() -> Unit = {}, besides: List<String> = emptyList(), page: @Composable (ComponentActivity) -> Unit) {
        val wrong = mutableListOf<String>()
        for (language in listOf("en", "de", "ar")) inLanguage(language) {
            val wanted = PhoneWindow(411, 2000).open(page) { ready(open); controls().map { it.name } } - besides.map(Lang::t).toSet()
            for (window in windows.map { it.copy(rightToLeft = language == "ar") }) {
                wrong += window.open(page) { ready(open); unfit(window, wanted) }.map { "$language $window: $it" }
            }
        }
        assertEquals(wrong.joinToString("\n"), emptyList<String>(), wrong)
    }

    /** What Android sets in each app from the listener's choice. */
    private fun animatorScale(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    private fun inLanguage(language: String, check: () -> Unit) =
        if (language == "en") check() else SourceLanguageTables.inLanguage(app, language, check)

    /** Goes to the step with [open] and lets everything on it arrive. */
    private fun ShownPage.ready(open: ShownPage.() -> Unit) {
        repeat(10) { settle() }
        open()
        repeat(10) { settle() }
    }

    private fun ShownPage.unfit(window: PhoneWindow, wanted: List<String>): List<String> {
        val left = wanted.associateWith { "is not there" }.toMutableMap()
        val found = mutableSetOf<String>()
        var before: List<PageControl> = emptyList()
        var still = 0
        while (left.isNotEmpty() && still < 12) {
            val now = controls()
            still = if (now == before) still + 1 else 0
            before = now
            found += window.faults(now, emptyList()).filter { "lie over" in it }
            now.filter { it.name in left }.forEach { control ->
                // A row with large text may be higher than the part of the page that scrolls.
                val enough = control.seen.width >= control.whole.width - 0.5f && control.seen.height >= minOf(control.whole.height - 0.5f, 60f)
                if (enough) left -= control.name else left[control.name] = "${control.seen} of ${control.whole}"
            }
            found += shortened().map { "shortened: $it" }
            // At twice the text size long words need more than the width of such a phone.
            if (window.text < 2f) found += broken().map { "broken: $it" }
            scroll(24f)
        }
        return found.toList() + left.map { "${it.key} cannot be reached: ${it.value}" }
    }
}
