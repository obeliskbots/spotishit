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

package com.music.spotui.play

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ListView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.music.spotui.MyApplication
import com.music.spotui.PagePictures
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.drive.online
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.components.CoveredBySheets
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.components.SheetsAboveSearch
import com.music.spotui.ui.components.SongMenuHost
import com.music.spotui.ui.open
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The menu of a song or episode in the opened search, which is the menu that songs have on every page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class SearchSongMenuTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private lateinit var activity: ComponentActivity
    private lateinit var pages: NavController
    private var bars = Insets.NONE

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        // The menu asks Google Play services for Drive, which want their version in the manifest.
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!.metaData =
            Bundle().apply { putInt("com.google.android.gms.version", 12_451_000) }
        online(context)
        catalog()[QUERY] = SearchApi.Page().apply {
            query = QUERY
            at = SystemClock.elapsedRealtime()
            top = listOf(song(), episode())
            tracks = listOf(song())
        }
    }

    @After
    fun end() {
        catalog().clear()
        SearchOverlay::class.java.getDeclaredField("closedAt").apply { isAccessible = true }.setLong(null, 0L)
        liked().edit().clear().commit()
    }

    @Test
    fun aSongOffersWhatItOffersOnEveryPage() = search {
        openMenu("Midnight Train")
        val rows = texts()
        for (wanted in SONG_ROWS) assertTrue("$wanted in $rows", wanted in rows)
        assertTrue("the search stays open below", SearchOverlay.isOpen())
    }

    @Test
    fun anEpisodeOffersItsOwnRows() = search {
        openMenu("Night Talk")
        val rows = texts()
        for (wanted in EPISODE_ROWS) assertTrue("$wanted in $rows", wanted in rows)
        for (songOnly in listOf("Add to Liked Songs", "Add to playlist", "Sources and quality")) assertFalse(songOnly, songOnly in rows)
    }

    @Test
    fun theMenuShowsAtOnceThatASongIsLiked() {
        liked().edit().putString(SearchSongs.idOf(song()).toString(), "{}").commit()
        search {
            openMenu("Midnight Train")
            assertTrue(texts().toString(), "Remove from Liked Songs" in texts())
        }
    }

    @Test
    fun theLastRowCanBeReachedOnAPhoneOnItsSide() = search(PhoneWindow(800, 360, buttons = 48)) {
        openMenu("Midnight Train")
        repeat(8) { scroll(200f) }
        val last = controls().single { it.name == "Share" }
        assertFalse("cut off: $last", last.cut)
        assertTrue("clear of the navigation buttons: $last", last.seen.bottom <= 360 - 48)
    }

    @Test
    fun backClosesTheMenuBeforeTheSearch() = search {
        openMenu("Midnight Train")
        back()
        assertFalse(texts().toString(), "Play next" in texts())
        assertTrue(SearchOverlay.isOpen())
        back()
        assertFalse(SearchOverlay.isOpen())
    }

    @Test
    fun theArtistOpensWithTheIdOfTheResult() = search {
        openMenu("Midnight Train")
        press("Go to artist")
        assertEquals("First Artist", shown("name"))
        assertEquals(ARTIST_ID, shown("id"))
        assertFalse("the search makes room for the page", SearchOverlay.isOpen())
        assertFalse("Play next" in texts())
    }

    @Test
    fun anAlbumOpensByItsName() = search {
        openMenu("Midnight Train")
        press("Go to album")
        assertEquals("Late Trains", shown("name"))
        assertFalse(SearchOverlay.isOpen())
    }

    @Test
    fun aSongIsQueuedWithoutLeavingTheSearch() = search {
        openMenu("Midnight Train")
        press("Play next")
        assertEquals(listOf("Midnight Train"), state.queue.value.map(SongsModel::title))
        assertTrue(SearchOverlay.isOpen())
        assertFalse("Play next" in texts())
    }

    @Test
    fun pictures() {
        for ((name, title, window) in listOf(
            Triple("search-menu-song", "Midnight Train", PhoneWindow(400, 860, fine = true)),
            Triple("search-menu-episode", "Night Talk", PhoneWindow(400, 860, fine = true)),
            Triple("search-menu-side", "Midnight Train", PhoneWindow(800, 360, buttons = 48, fine = true)),
        )) PagePictures.take(context, name) { search(window) { openMenu(title); windowPicture() } }
    }

    /** Opens the results of a search and hands its window to [use]. */
    private fun <T> search(window: PhoneWindow = PhoneWindow(400, 800), use: ShownPage.() -> T): T = window.open(shell()) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        SearchOverlay.capture(SearchViewModel(AppRepository(Api(context)), state), activity, pages, mutableStateOf(""))
        SearchOverlay.openResults(pages, QUERY)
        SearchOverlay.capture(SearchViewModel(AppRepository(Api(context)), state), activity, pages, mutableStateOf(""))
        val page = ShownPage(content)
        page.settle()
        bars = Insets.of(0, 0, 0, window.buttons * if (window.fine) 2 else 1)
        try {
            page.use()
        } finally {
            SearchOverlay.close(false)
            page.settle()
        }
    }

    /** What the App shell places around the pages for its sheets. */
    private fun shell(): @Composable (ComponentActivity) -> Unit = { shown ->
        activity = shown
        val nav = remember {
            NavController(shown).apply {
                navigatorProvider.addNavigator(ComposeNavigator())
                graph = createGraph("search") {
                    composable("search") {}
                    composable("artist/{name}?id={id}", listOf(navArgument("id") { defaultValue = "" })) {}
                    composable("album/{name}?artist={artist}&id={id}") {}
                }
            }.also { pages = it }
        }
        val models = remember {
            object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }.also {
                ViewModelProvider(it, viewModelFactory { initializer { PlayerViewModel(state, AppRepository(Api(shown))) } })[PlayerViewModel::class.java]
            }
        }
        val cover = remember { SheetCover() }
        cover.hostView = LocalView.current
        CompositionLocalProvider(LocalViewModelStoreOwner provides models, LocalSheetCover provides cover) {
            Box(Modifier.fillMaxSize()) {
                CoveredBySheets(cover, Modifier.fillMaxSize()) {}
                InWindowSheetHost(cover)
                SheetsAboveSearch(cover)
                SongMenuHost(nav, "search")
            }
        }
    }

    /** Taps the three dots of the row called [title], as in the results. */
    private fun ShownPage.openMenu(title: String) {
        val list = checkNotNull(views(activity.findViewById(android.R.id.content)).filterIsInstance<ListView>().firstOrNull()) { "no results" }
        val adapter = list.adapter
        val at = (0 until adapter.count).first { (adapter.getItem(it) as? SearchRow)?.title == title }
        val row = adapter.getView(at, null, list)
        val dots = views(row).filterIsInstance<ImageView>().first { it.contentDescription == "More options" }
        assertEquals(View.VISIBLE, dots.visibility)
        dots.performClick()
        settle()
        // The menu is drawn in a view of its own, which came after the window had its insets.
        val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), bars).build()
        ViewCompat.dispatchApplyWindowInsets(activity.findViewById(android.R.id.content), insets)
        settle()
        settle()
    }

    private fun ShownPage.back() {
        activity.onBackPressedDispatcher.onBackPressed()
        repeat(4) { settle() }
    }

    /** The argument [name] of the page that is open. */
    private fun ShownPage.shown(name: String): String? {
        settle()
        return pages.currentBackStackEntry?.arguments?.getString(name)
    }

    private fun windowPicture(): Bitmap {
        val content = activity.findViewById<View>(android.R.id.content)
        return Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also { content.draw(Canvas(it)) }
    }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun liked() = context.getSharedPreferences("LikedSongs", Context.MODE_PRIVATE)

    @Suppress("UNCHECKED_CAST")
    private fun catalog(): MutableMap<String, SearchApi.Page> =
        SearchApi::class.java.getDeclaredField("FULL").apply { isAccessible = true }.get(null) as MutableMap<String, SearchApi.Page>

    private fun song() = SearchApi.Hit().apply {
        type = SearchApi.TRACK
        id = "3n3Ppam7vgaVa1iaRUc9Lp"
        uri = "spotify:track:$id"
        title = "Midnight Train"
        artists = "First Artist, Second Artist"
        artistId = ARTIST_ID
        album = "Late Trains"
    }

    private fun episode() = SearchApi.Hit().apply {
        type = SearchApi.EPISODE
        id = "512ojhOuo1ktJprKbVcKyQ"
        uri = "spotify:episode:$id"
        title = "Night Talk"
        album = "The Talk"
    }

    private companion object {
        const val QUERY = "night"
        const val ARTIST_ID = "0OdUWJ0sBjDrqHygGUXeCF"
        val SONG_ROWS = listOf(
            "Play next", "Add to queue", "Add to playlist", "Add to Liked Songs", "More like this", "Download",
            "Sources and quality", "Go to artist", "Go to album", "Show Spotify Code", "Share",
        )
        val EPISODE_ROWS = listOf("Play next", "Add to queue", "Add to Your Episodes", "Download", "Go to episode", "Go to podcast", "Share")
    }
}
