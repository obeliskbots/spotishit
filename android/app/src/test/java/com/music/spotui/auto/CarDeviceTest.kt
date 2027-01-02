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

package com.music.spotui.auto

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import com.music.spotui.BuildConfig
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.modes.AppModes
import com.music.spotui.stream.Lang
import com.music.spotui.connect.SharedPreferencesConnectStorage
import com.music.spotui.connect.protocol.ConnectDeviceType
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.power.PowerMode
import com.music.spotui.releases.NewReleases
import com.music.spotui.stream.SettingsHome
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.firstStartPage
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.afterSignIn
import com.music.spotui.vibes.Appearance
import com.music.spotui.vibes.Decor
import com.music.spotui.vibes.Vibes
import java.io.IOException
import java.time.Duration
import java.util.Calendar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** What the app does differently in a car that runs Android itself, and only there. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h500dp-mdpi")
class CarDeviceTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun inCar() {
        CarDevice.carBuild = true
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
    }

    private val tokenSource = SpotifyTokenProvider.tokenSource

    /**
     * The Account page shows what belongs to Spotify to somebody who is signed in only. The login is
     * invented, so Spotify is not asked for a token: it would refuse, and the app would say so in later tests.
     */
    private fun signedIn() {
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(IOException("no connection in this test")) }
        context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE).edit().putString("sp_dc", "cookie").commit()
    }

    private val closeOpened = ArrayList<() -> Unit>()

    /** The modes, the login and the open pages stay in memory, so the next test would find them. */
    @After
    fun leaveNothingBehind() {
        closeOpened.asReversed().forEach { it() }
        SpotifySession.changeSession(context, "", "")
        SpotifyTokenProvider.tokenSource = tokenSource
        CarDevice.carBuild = BuildConfig.IS_CAR
        AppModes.setModes(context, spotify = true, local = false, chosen = false)
    }

    @Test
    fun pagesAreLargerInACarOnly() {
        val change = Configuration()
        assertFalse(CarDevice.enlarge(context, change))
        assertEquals(Configuration(), change)

        inCar()
        assertTrue(CarDevice.enlarge(context, change))
        assertEquals(224, change.densityDpi)
        assertEquals(714, change.screenWidthDp)
        assertEquals(357, change.screenHeightDp)
    }

    /** Somebody can install the phone build in such a car as well. */
    @Test
    fun thePhoneBuildStaysThePhoneAppInACar() {
        inCar()
        assertTrue(CarDevice.isCar(context))
        CarDevice.carBuild = false
        assertFalse(CarDevice.isCar(context))
        assertFalse(CarDevice.enlarge(context, Configuration()))
    }

    class Page : ComponentActivity() {
        override fun attachBaseContext(base: Context) {
            super.attachBaseContext(base)
            Lang.layOut(this, base)
        }
    }

    /** A page takes one change of its configuration, so the size and the direction come together. */
    @Test
    fun aPageTakesTheSizeTogetherWithTheDirectionOfTheLanguage() {
        inCar()
        Lang.choose(context, "ar", false)
        try {
            val now = Robolectric.buildActivity(Page::class.java).setup().get().resources.configuration
            assertEquals(224, now.densityDpi)
            assertEquals(View.LAYOUT_DIRECTION_RTL, now.layoutDirection)
        } finally {
            Lang.choose(context, "en-US", false)
        }
    }

    @Test
    fun theSignInIsAskedForUntilTheSetupIsDone() {
        assertTrue(CarSignIn.needed(context))
        val answer = CarSignIn.ask<Any>(context)
        assertEquals(LibraryResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED, answer.resultCode)
        val extras = answer.sessionError!!.extras
        assertEquals("Set up", extras.getString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT))
        @Suppress("DEPRECATION")
        assertNotNull(extras.getParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT))

        AppModes.setModes(context, spotify = false, local = true, chosen = true)
        OnboardingState.finish(context)
        assertNull(firstStartPage(context))
        assertFalse(CarSignIn.needed(context))
    }

    @Test
    fun theSetupFollowsTheSignInAtOnce() {
        inCar()
        assertEquals(Routes.Setup.route, afterSignIn(context))
    }

    @Test
    fun settingsInACarLeaveThePhoneOut() {
        inCar()
        val page = settings()
        for (row in listOf("Account", "Extensions", "Sound", "Playback", "Podcasts", "Data saver", "Data and storage", "Incognito", "Language", "About")) assertNotNull(row, find(page, row))
        for (row in listOf("Appearance", "Controls", "Computer", "Battery", "Library order")) assertNull(row, find(page, row))

        press(page, "Playback")
        press(page, "Library order")
        assertNull("an order of podcasts", find(page, "Recently updated"))
        assertNotNull(find(page, "Recently added"))
        press(page, "Alphabetical")
        assertEquals("ALPHABETICAL", getLibrarySortOrder(context))
        assertNull("an order that was not made", find(page, "Custom order"))
    }

    /** What a page leaves out keeps its default, so nobody has to look for it. */
    @Test
    fun thePagesOfTheSettingsInACarHoldWhatWorksThere() {
        fun rows(name: String, shown: List<String>, left: List<String>) {
            val page = settings()
            press(page, name)
            for (row in shown) assertNotNull("$name: $row", find(page, row))
            for (row in left) assertNull("$name: $row", find(page, row))
        }
        inCar()
        signedIn()
        rows("Account", listOf("Spotify", "Local", "Spotify Catchup", "Syncs missed plays with Spotify"), listOf("Scrobbling", "New releases", "Replay", "Google Drive"))
        rows("Sound", listOf("Equalizer", "Volume leveling", "Crossfade and transitions"), listOf("Balance and mono", "Bit-perfect"))
        rows(
            "Playback",
            listOf("Wi-Fi quality", "Mobile data quality", "Autoplay similar songs", "Skip unavailable tracks", "Library order"),
            listOf("Play when the app opens", "Play alongside other audio", "Ask when tapping a song", "Cool down when the phone is hot"),
        )
        rows("Podcasts", listOf("Headset and car buttons skip", "Skip inserted ads"), listOf("Show captions", "Mark new episodes", "Compare with a second copy"))
        rows("Data and storage", listOf("Smart caching", "Auto-download after play"), listOf("Keep favorites whole on Wi-Fi", "Downloaded playlists", "Storage location", "Backup and restore"))
        rows("About", listOf("What's new", "Debug log"), listOf("Website", "Discord"))
        assertEquals(PowerMode.STANDARD, PowerMode.defaultMode(context))
        assertFalse(NewReleases.enabled(context))
        assertTrue(SpotifyCatchup.mobileData(context))
    }

    @Test
    fun otherDevicesSeeACarInSpotifyConnect() {
        val prefs = context.getSharedPreferences("connect-test", Context.MODE_PRIVATE)
        fun type(inCar: Boolean) = ConnectDeviceType.fromPreference(SharedPreferencesConnectStorage(prefs, inCar).getDeviceTypePreference())
        assertEquals(if (BuildConfig.IS_TV) ConnectDeviceType.TV else ConnectDeviceType.SMARTPHONE, type(false))
        if (!BuildConfig.IS_TV) assertEquals(ConnectDeviceType.AUTOMOBILE, type(true))
    }

    @Test
    fun catchupIsASwitchInACar() {
        inCar()
        signedIn()
        try {
            val page = settings()
            press(page, "Account")
            assertTrue(SpotifyCatchup.enabled(context))
            press(page, "Spotify Catchup")
            assertFalse(SpotifyCatchup.enabled(context))
            press(page, "Spotify Catchup")
            assertTrue(SpotifyCatchup.enabled(context))
        } finally {
            SpotifyCatchup.setEnabled(context, true)
        }
        SpotifyCatchup.setMobileData(context, false)
        assertTrue("a choice that a car does not offer", SpotifyCatchup.mobileData(context))
    }

    @Test
    fun thePagesInACarWearOneLookWithoutHolidays() {
        try {
            CarLook.wear(context)
            assertEquals(ThemeStore.OG_SPOTIFY, ThemeStore.currentName(context))
            val newYear = Calendar.getInstance().apply { set(2027, Calendar.JANUARY, 1) }
            assertEquals(Decor.NONE, Vibes.effectiveFor(Vibes.saved, newYear).decor)
        } finally {
            Appearance.resetAll(context)
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "nl-rNL")
    fun aCarSpeaksItsOwnLanguageUntilAnotherIsChosen() = SourceLanguageTables.inLanguage(context, "nl") {
        Lang.init(context)
        assertEquals("en-US", Lang.tag())
        inCar()
        Lang.init(context)
        assertEquals("nl", Lang.tag())
    }

    @Test
    fun settingsOnAPhoneHaveNoLibraryOrder() {
        val page = settings()
        assertNotNull(find(page, "Appearance"))
        assertNull(find(page, "Library order"))
    }

    private fun settings(): View {
        val opened = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        closeOpened += { opened.destroy() }
        val activity = opened.get()
        activity.setContentView(SettingsHome.build(activity, {}, null, SavedStateHandle()))
        idle()
        val page = ShadowDialog.getLatestDialog()
        closeOpened += page::dismiss
        return page.window!!.decorView
    }

    private fun press(page: View, text: String) {
        var view: View? = find(page, text)
        while (view != null && !view.hasOnClickListeners()) view = view.parent as? View
        view!!.performClick()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun find(view: View, text: String): View? = when {
        view is TextView && view.text.toString() == text -> view
        view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it), text) }
        else -> null
    }
}
