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

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.icu.text.Bidi
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import androidx.navigation.compose.rememberNavController
import com.music.spotui.MyApplication
import com.music.spotui.audiobook.BookRef
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.data.preferences.clearListeningHistory
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.local.LocalGroupSectionHeader
import com.music.spotui.playcount.CatchupStore
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.components.SpotuiProfileHub
import com.music.spotui.ui.extensions.StoreBottomBar
import com.music.spotui.ui.extensions.StoreTab
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.onboarding.OnboardingScreen
import com.music.spotui.ui.onboarding.OnboardingState
import com.music.spotui.ui.onboarding.welcomeBall
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.CanvasPreload
import com.music.spotui.ui.screens.HistoryScreen
import com.music.spotui.ui.screens.PlayerScreen
import com.music.spotui.ui.screens.PlayerTopBar
import com.music.spotui.ui.screens.QueueHeader
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.vibes.ChoiceTile
import com.music.spotui.vibes.Design
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Real pages in the windows of small phones, with large text, long names and navigation buttons: every
 * control is there, whole and large enough to touch.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class PagesFitTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val song = SongsModel(
        id = 7, title = "A title that is much longer than the row of this page has room for", album = "Album",
        singer = "An artist with a long name, Another artist", coverUri = "", url = "spotify:track:1", durationMs = 200_000,
    )
    private val nowPlaying = app.getSharedPreferences("spotishit_now", 0)
    private val bottomBar = app.getSharedPreferences("spotishit_controls", 0)
    private val output = flow<String?>(TvCast, "_activeName")
    private val issues = flow<List<ExtensionIssues.Issue>>(ExtensionIssues, "dots")
    private val catchup = flow<SpotifyCatchup.Snapshot>(SpotifyCatchup, "_state")

    @Before
    fun prepare() {
        val shell = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(shell, app as Context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, shell)
        SoundFx::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        state.updateQueue(listOf(song, song.copy(id = 8)), null)
        state.updateSongState("", song.title, song.singer, false, song.id, 0, "A playlist with a long name of its own")
    }

    @After
    fun reset() {
        nowPlaying.edit().clear().commit()
        bottomBar.edit().clear().commit()
        Looks.prefs(app).edit().clear().commit()
        LookUi.init(app)
        output.value = null
        issues.value = emptyList()
        catchup.value = SpotifyCatchup.Snapshot()
        SongPlayer.currentSource = ""
        SongPlayer.currentQuality = ""
        clearListeningHistory(app)
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun nowPlayingReachesEveryControl() {
        SongPlayer.currentSource = "JioSaavn"
        SongPlayer.currentQuality = "Hi-Res Lossless"
        output.value = "Television in the living room of my house"
        nowPlaying.edit().putString("shown", """["lyricline"]""").commit()
        val all = listOf("Add", "Previous", "Play", "Next", "Device", "Song meaning", "Share", "Queue")
        // The last three are parts of a split screen.
        val windows = listOf(
            PhoneWindow(300, 520, 2f, buttons = 48), PhoneWindow(320, 568, buttons = 48), PhoneWindow(360, 640, 1.3f, buttons = 48),
            PhoneWindow(640, 360, buttons = 48), PhoneWindow(360, 400), PhoneWindow(360, 400, 2f), PhoneWindow(411, 330, 1.3f),
        )
        assertEquals(emptyList<String>(), windows.flatMap { window -> notReached(window, all).map { "$window: $it" } })
        // Customize can leave out the row with the devices; the queue keeps its button.
        nowPlaying.edit().putString("hidden", """["share"]""").commit()
        assertEquals(emptyList<String>(), notReached(PhoneWindow(300, 520, buttons = 48), all - "Device" - "Share"))
    }

    @Test
    fun nowPlayingReachesEveryControlInOtherLanguages() {
        output.value = "Television in the living room of my house"
        for (language in listOf("de", "ar")) SourceLanguageTables.inLanguage(app, language) {
            val window = PhoneWindow(300, 520, 2f, buttons = 48, rightToLeft = language == "ar")
            val names = listOf("Play", "Next", "Queue").map { name -> name.takeIf { shown(window).contains(it) } ?: Lang.t(name) }
            assertEquals(language, emptyList<String>(), notReached(window, names))
        }
    }

    @Test
    fun aLongLabelLeavesTheTopBarItsButtons() {
        val bar: @Composable (ComponentActivity) -> Unit = {
            Box(Modifier.statusBarsPadding()) { PlayerTopBar(rememberNavController(), {}, {}, audiobook = BookRef("1", "A book with a long name of its own, unabridged", "Author", "")) }
        }
        val usual = PhoneWindow(411, 690).open(bar) { controls().size }
        SourceLanguageTables.inLanguage(app, "it") {
            val window = PhoneWindow(300, 520, 2f)
            val found = window.open(bar) { controls() }
            assertEquals(usual, found.size)
            assertEquals(emptyList<String>(), window.faults(found.filter { it.name.isEmpty() }, emptyList()))
        }
    }

    @Test
    fun theTopBarSaysWhatItsButtonsDo() {
        val bar: @Composable (ComponentActivity) -> Unit = { PlayerTopBar(rememberNavController(), {}, {}, contextName = "A list") }
        assertEquals(listOf("Close", "A list", "More options"), PhoneWindow(411, 690).open(bar) { controls().map { it.name } })
    }

    /** The welcome page has one button, which lay below the edge of a small phone. */
    @Test
    fun theFirstPageShowsItsButton() {
        for (window in listOf(PhoneWindow(360, 640), PhoneWindow(360, 640, buttons = 48), PhoneWindow(320, 568), PhoneWindow(411, 890))) {
            val found = window.open({ OnboardingScreen(rememberNavController()) }) { controls() }
            assertEquals("$window", emptyList<String>(), window.faults(found, listOf("Get started")))
        }
        // Phones on which the page fits are drawn as before.
        assertEquals(72.dp to 150.dp, welcomeBall(700.dp))
    }

    /** On its side, on a small phone and with large text each step of the welcome can be finished. */
    @Test
    fun theWelcomeFitsEveryWindow() {
        val windows = listOf(
            PhoneWindow(640, 360, buttons = 48), PhoneWindow(830, 411), PhoneWindow(830, 411, 1.3f), PhoneWindow(568, 320, 1.3f),
            PhoneWindow(360, 640, 2f, buttons = 48), PhoneWindow(320, 568, 2f, buttons = 48), PhoneWindow(300, 520, 1.5f),
        )
        val faults = windows.flatMap { window ->
            OnboardingState.saveStep(app, "WELCOME")
            val first = window.open({ OnboardingScreen(rememberNavController()) }) {
                window.faults(controls(), listOf("Get started")) + broken().map { "$it is broken" }
            }
            OnboardingState.saveStep(app, "MODES")
            val modes = window.open({ OnboardingScreen(rememberNavController()) }) {
                val button = controls().filter { it.name == "Continue" }
                window.faults(button, listOf("Continue")) + broken().map { "$it is broken" }
            }
            first.map { "$window, welcome: $it" } + modes.map { "$window, modes: $it" }
        }
        assertEquals("", faults.joinToString("\n"))
    }

    @Test
    fun theListeningModesSayWhetherTheyAreChosen() {
        OnboardingState.saveStep(app, "MODES")
        val states = PhoneWindow(411, 890).open({ OnboardingScreen(rememberNavController()) }) { controls().map { it.on to it.name } }
        assertEquals("$states", listOf("Spotify", "Count plays", "Local"), listOf("Spotify", "Count plays", "Local").filter { name -> states.any { it.first != null && it.second.startsWith(name) } })
        assertEquals("$states", emptyList<String>(), states.filter { it.second.isEmpty() }.map { "a control without a name" })
    }

    @Test
    fun theAccountPanelShowsWholeTitles() {
        issues.value = listOf("YouTube Music", "SoundCloud").map { ExtensionIssues.Issue(it, it, "Sign in", ExtensionIssues.Fix.OPEN) }
        catchup.value = SpotifyCatchup.Snapshot(pending = List(3) { CatchupStore.Entry("$it", "k", "o", "t", "a", "b", "", 0, 1000, emptyList(), "") })
        output.value = "Kitchen"
        val panel: @Composable (ComponentActivity) -> Unit = {
            SpotuiProfileHub(AccountModel(name = "A listener", plan = "Premium"), {}, {}, {}, {}, {}, {}, {}, Modifier.fillMaxWidth(0.92f))
        }
        val titles = listOf("Spotishit TV", "Extensions", "Spotify Catchup", "Listening history")
        for (language in listOf("en", "de")) SourceLanguageTables.inLanguage(app, language) {
            for ((width, text) in listOf(300 to 1f, 360 to 1f, 360 to 1.3f, 411 to 2f)) {
                val cut = PhoneWindow(width, 800, text).open(panel) { shortened() }
                assertEquals("$language $width $text", emptyList<String>(), titles.map(Lang::t).filter { it in cut })
            }
        }
    }

    @Test
    fun headsWithAnActionKeepTheirWords() {
        addListeningHistory(app, HistoryEntry(1_700_000_000_000, 1, "Song", "Artist"))
        SourceLanguageTables.inLanguage(app, "de") {
            val window = PhoneWindow(320, 568, 2f)
            val library = window.open({ LocalGroupSectionHeader(Lang.t("Recently added"), actionLabel = Lang.t("Show all"), onActionClick = {}) }) { broken() }
            val history = window.open(content { HistoryScreen(NavController(it)) }) { broken() }
            assertEquals(emptyList<String>(), library + history)
        }
    }

    /** Large text on small phones, in the language with the longest words, and the usual sizes. */
    private fun eachWindow(check: (PhoneWindow) -> List<String>) = SourceLanguageTables.inLanguage(app, "de") {
        val windows = listOf(300 to 2f, 320 to 2f, 320 to 1.3f, 360 to 1.3f, 411 to 2f, 360 to 1f, 411 to 1f)
        assertEquals(emptyList<String>(), windows.map { (width, text) -> PhoneWindow(width, 700, text) }.flatMap { window -> check(window).map { "$window: $it" } })
    }

    @Test
    fun theQueueKeepsItsTitleAndButtons() {
        for (editing in listOf(false, true)) eachWindow { window ->
            window.open({ Box(Modifier.statusBarsPadding()) { QueueHeader("Mix", editing, {}, {}) } }) {
                shortened().filter { it == Lang.t("Queue") } + broken() + window.faults(controls(), listOf(Lang.t(if (editing) "Done" else "Edit")), least = 30f)
            }
        }
    }

    @Test
    fun theTabsOfExtensionsKeepTheirNames() {
        for (tab in StoreTab.entries) eachWindow { window -> window.open({ StoreBottomBar(tab, badge = false) {} }) { shortened() + broken() } }
    }

    @Test
    fun theNamesOfDesignsAreNotBroken() = eachWindow { window ->
        window.open({
            Column { for (design in Design.ALL) ChoiceTile(Lang.t(design.name), selected = true, onClick = {}, width = 78.dp, height = 20.dp) {} }
        }) { broken() }
    }

    /** "1. name — 1 play" was drawn as "1. 1 — name play" when the name is Arabic. */
    @Test
    fun aNameInArabicLeavesTheNumbersOfTheHistoryInTheirPlace() {
        val name = "\u0645\u063a\u0646\u064a"
        addListeningHistory(app, HistoryEntry(1_700_000_000_000, 1, name, name))
        val lines = PhoneWindow(411, 890).open(content { HistoryScreen(NavController(it)) }) { texts() }.filter { name in it && it.last().code < 128 }
        // Top artists, top tracks and the row with the date.
        assertEquals("$lines", 3, lines.size)
        lines.forEach { line ->
            // What stands after the name runs from left to right, like the line itself.
            val behind = line.lastIndexOf(name) + name.length
            val turned = Bidi().apply { setPara(line, Bidi.LTR, null) }.run { (behind + 1 until line.length).filter { getLevelAt(it).toInt() != 0 } }
            assertEquals(line, emptyList<Int>(), turned)
        }
    }

    @Test
    fun theHistoryIsClearedByTheSecondTap() {
        addListeningHistory(app, HistoryEntry(1_700_000_000_000, 1, "Song", "Artist"))
        PhoneWindow(411, 890).open(content { HistoryScreen(NavController(it)) }) {
            press("Clear all")
            settle()
            assertEquals(1, getListeningHistory(app).size)
            press("Tap again to remove")
            settle()
            assertEquals(0, getListeningHistory(app).size)
        }
    }

    @Test
    fun theBottomBarHoldsFiveTabsInEveryLook() {
        bottomBar.edit().putString("tabs", JSONArray(listOf("home", "search", "library", "liked", "downloads")).toString()).commit()
        for (look in 0..4) {
            Looks.save(app, Looks.preset(look))
            LookUi.init(app)
            val bar: @Composable (ComponentActivity) -> Unit = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    MainBottomNavigation(rememberNavController(), remember { mutableStateOf(true) }, remember { mutableStateOf(true) })
                }
            }
            val window = PhoneWindow(300, 520, 2f, buttons = 48)
            val usual = PhoneWindow(411, 690).open(content(bar)) { controls().map { it.name } }
            assertEquals("look $look", emptyList<String>(), window.open(content(bar)) { window.faults(controls(), usual) })
        }
    }

    /** [page] with the view model of the player and the song of this test. */
    private fun content(page: @Composable (ComponentActivity) -> Unit): @Composable (ComponentActivity) -> Unit = { activity ->
        val owner = remember {
            object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }.also {
                ViewModelProvider(it, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(activity))) } })[PlayerViewModel::class.java]
            }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { page(activity) }
    }

    private fun <T> show(window: PhoneWindow, use: ShownPage.() -> T): T =
        window.open(content { PlayerScreen(NavController(it), CanvasPreload()) }, use)

    private fun shown(window: PhoneWindow): List<String> = show(window) { controls().map { it.name } }

    /** The controls of Now Playing out of [names] that are nowhere whole while the page scrolls, and those that lie over each other. */
    private fun notReached(window: PhoneWindow, names: List<String>): List<String> = show(window) {
        val over = window.faults(controls(), emptyList()).filter { "lie over" in it }
        val left = names.toMutableSet()
        for (step in 0..12) {
            val now = controls()
            left.removeAll { name -> now.any { it.name == name && window.faults(listOf(it), emptyList()).isEmpty() } }
            if (left.isEmpty()) break
            scroll(40f)
        }
        left.map { "$it cannot be reached" } + over
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(owner: Any, name: String): MutableStateFlow<T> =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner) as MutableStateFlow<T>
}
