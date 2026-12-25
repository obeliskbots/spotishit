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

package com.music.spotui.ui.tv

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.tvsync.PairedPhone
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.RemoteDownloadEntry
import com.music.spotui.tvsync.TvSyncProgress
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Uses pages of the TV app with the remote: where the focus goes and what a page offers. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvRemoteTest {
    private val context = RuntimeEnvironment.getApplication()
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val frames = BroadcastFrameClock()
    private val scope = CoroutineScope(Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val canvas = Canvas(Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888))
    private lateinit var view: ComposeView

    private val state = CurrentSongState()
    private val player = PlayerViewModel(state, AppRepository(Api(context)))
    private val lyrics by lazy { LyricsViewModel() }
    private val opened = ArrayList<String>()

    /** A window that is used with keys, where a button can have the focus. */
    private object Remote : InputModeManager {
        override val inputMode get() = InputMode.Keyboard
        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
    }

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    @After
    fun stop() {
        controller.pause().stop().destroy()
        recomposer.cancel()
        scope.cancel()
        TvSyncStore.savePairedPhone(context, null)
        TvSyncStore.setPhoneOnline(false)
    }

    @Test
    fun aClosedPanelGivesTheFocusBackToItsButton() {
        play(listOf(song(1), song(2)), 0)
        nowPlaying()
        for (panel in listOf("Queue", "Details")) {
            click(panel)
            assertFalse("the $panel panel has the focus: ${focused()}", panel in focused())
            back()
            assertEquals(listOf(panel), focused())
        }
    }

    @Test
    fun theQueueOpensAtTheCopyOfTheSongThatPlays() {
        play(listOf(song(1), song(2), song(1), song(3)), 2)
        nowPlaying()
        click("Queue")
        val rows = nodes().filter { node -> node.texts().any { it.startsWith("Track ") } && node.config.contains(SemanticsActions.OnClick) }
            .sortedBy { it.boundsInRoot.top }
        assertEquals(2, rows.indexOfFirst { it.config.getOrNull(SemanticsProperties.Focused) == true })
    }

    @Test
    fun anEpisodeOffersItsShow() {
        play(listOf(SongsModel(7, "Folge", "Die Sendung", "Die Sendung", "", "episode:2222222222222222222222")), 0)
        nowPlaying()
        click("Details")
        assertEquals(listOf("Go to podcast"), focused())
        assertFalse("Go to artist" in texts())
        assertFalse("Go to album" in texts())
    }

    @Test
    fun aSongOpensItsOwnRelease() {
        play(listOf(song(1)), 0)
        nowPlaying()
        click("Details")
        click("Go to album")
        assertEquals(listOf("album Same name by Someone, spotify:track:${song(1).spotifyTrackId}"), opened)
    }

    @Test
    fun aSearchThatOnlyFindsShowsLists() {
        search(SearchResults(shows = listOf(PodcastModel("s1", "Lage der Nation", "Philip", ""))))
        assertTrue(texts().toString(), "Lage der Nation" in texts())
        assertFalse(texts().any { it.startsWith("No results") })
        assertFalse("Top results" in texts())
        click("Lage der Nation")
        assertEquals(listOf("show s1"), opened)
    }

    @Test
    fun bothEditionsOfAnAlbumAreFoundAndOpen() {
        fun edition(id: String) = AlbumsModel(1, "Someone", "", "Same name", "2020", spotifyId = id)
        search(SearchResults(albums = listOf(edition("a1"), edition("a2"))))
        click("Albums")
        val cards = nodes().filter { "Same name" in it.texts() && it.config.contains(SemanticsActions.OnClick) }
        assertEquals(2, cards.size)
        press(cards[1])
        assertEquals(listOf("album Same name by Someone, a2"), opened)
    }

    @Test
    fun theButtonThatTakesThePlaceOfAnotherGetsItsFocus() {
        TvSyncStore.savePairedPhone(context, PairedPhone("pair", "device", "Pixel", "10.0.0.2", 47891, "", 0L))
        show { TvSettingsScreen(AccountModel(), onBack = {}, onOpenPairing = {}, onLoggedOut = {}) }
        focus("Retry connection")
        act { TvSyncStore.setPhoneOnline(true) }
        assertEquals(listOf("Sync now"), focused())
        click("Unpair")
        assertEquals(listOf("Show QR Code & Pair Phone"), focused())
    }

    /** "Retry connection" makes the row longer than the page is wide, also in English. */
    @Test
    fun everyButtonOfAPhoneOutOfReachIsSeen() {
        TvSyncStore.savePairedPhone(context, PairedPhone("pair", "device", "Pixel", "10.0.0.2", 47891, "", 0L))
        show { TvSettingsScreen(AccountModel(), onBack = {}, onOpenPairing = {}, onLoggedOut = {}) }
        val label = "Unpair"
        val width = control(label).size.width
        assertTrue("$label is $width px wide", width > 2 * 23 * 2 + 60)
    }

    @Test
    fun aTvWithoutAnAccountSaysSo() {
        TvSyncStore.savePairedPhone(context, PairedPhone("pair", "device", "Pixel", "10.0.0.2", 47891, "", 0L))
        show { TvSettingsScreen(AccountModel(), onBack = {}, onOpenPairing = {}, onLoggedOut = {}) }
        click("Account")
        assertTrue(texts().toString(), "Not signed in" in texts() && "Log out" !in texts())
    }

    @Test
    fun leavingASettingsPageReturnsToItsNameInTheList() = settingsPages(rightToLeft = false)

    /** In Arabic the list is on the right and its pages on the left. */
    @Test
    fun aMirroredSettingsPageIsReachedAndLeft() = settingsPages(rightToLeft = true)

    private fun settingsPages(rightToLeft: Boolean) {
        lateinit var remote: FocusManager
        show {
            remote = LocalFocusManager.current
            TvTheme(rightToLeft) { TvSettingsScreen(AccountModel(), onBack = {}, onOpenPairing = {}, onLoggedOut = {}) }
        }
        val (into, out) = if (rightToLeft) FocusDirection.Left to FocusDirection.Right else FocusDirection.Right to FocusDirection.Left
        listOf("Extensions & Order", "Playback & Quality", "Account").forEach { page ->
            focus(page)
            act { remote.moveFocus(into) }
            assertTrue(focused().toString(), page !in focused())
            act { remote.moveFocus(out) }
            assertEquals(listOf(page), focused())
            // The list is at the edge of the screen: the same key leads nowhere from here.
            act { remote.moveFocus(out) }
            assertEquals(listOf(page), focused())
        }
        val (list, content) = listOf("Account", "Re-pair with Phone").map { control(it).boundsInRoot.center.x }
        assertEquals(rightToLeft, list > content)
    }

    @Test
    fun thePairingButtonsAreSeenWithLargeText() = seenWithLargeText("New code") {
        TvPairingScreen(allowCancel = true, onPairedAndSynced = {}, onManualSignIn = {}, onCancel = {})
    }

    @Test
    fun theLastSettingsPageIsSeenWithLargeText() = seenWithLargeText("Account") {
        TvSettingsScreen(AccountModel(), onBack = {}, onOpenPairing = {}, onLoggedOut = {})
    }

    @Test
    fun theLastButtonOfThePlayerIsSeenWithLargeText() {
        play(listOf(song(1)), 0)
        seenWithLargeText("Dim") { NowPlaying() }
    }

    /** With large text, which stands for the longer names of other languages too, a focused control is not cut off. */
    private fun seenWithLargeText(label: String, page: @Composable () -> Unit) {
        show { CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 2.2f), content = page) }
        focus(label)
        val button = control(label)
        // A focused control is drawn a little larger than it is laid out.
        val seen = button.boundsInRoot
        assertTrue("$label: $seen of ${button.size}", seen.width + 1 >= button.size.width && seen.height + 1 >= button.size.height)
        // A page without room for a control lays it out smaller than its name.
        val name = ArrayList<TextLayoutResult>().also { button.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        val lines = name.multiParagraph
        assertTrue("$label: ${name.size}, ${lines.lineCount} lines", lines.lineCount == 1 && !lines.isLineEllipsized(0))
        assertTrue("$label: ${name.size} for ${lines.height}", name.size.height + 1 >= lines.height && name.size.width + 1 >= lines.getLineWidth(0))
    }

    /** A name that is too long for its place ends with "…", also where the page runs from right to left. */
    @Test
    fun aLongNameKeepsItsEndInArabic() {
        show {
            TvTheme(rightToLeft = true) {
                Column(Modifier.wrapContentSize(Alignment.TopStart).width(144.dp)) {
                    for (direction in LayoutDirection.entries) CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        Text("Midnight Rivers (feat. Velvet Horizons) - Extended", Modifier.height(40.dp), Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val picture = Bitmap.createBitmap(1920, 160, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val (mirrored, plain) = listOf(80, 0).map { top ->
            (0 until 1920).filter { x -> (top until top + 80).any { picture.getPixel(x, it) ushr 24 > 60 } }.let { it.last() - it.first() }
        }
        assertEquals(plain.toFloat(), mirrored.toFloat(), 1f)
    }

    /** The rows of a list grow with the text; the artist below the title was cut in half. */
    @Test
    fun theArtistOfASongIsSeenWithLargeText() {
        show { CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 1.3f)) { TvTheme(rightToLeft = false) { Songs(listOf(song(1), song(2))) } } }
        val texts = views(view).filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false) }
        for (text in control("Track 1").texts()) {
            val node = texts.first { text in it.texts() && it.config.contains(SemanticsActions.GetTextLayoutResult) }
            val lines = ArrayList<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single().multiParagraph
            assertTrue("$text: ${node.boundsInRoot} for ${lines.height}", node.boundsInRoot.height + 1 >= lines.height)
        }
    }

    /** The rows are counted, so a song that goes takes the control with the focus along. */
    @Test
    fun aSongTakenOutOfAListGivesTheFocusToTheNext() {
        val songs = mutableStateOf((1..5).map(::song))
        show { Songs(songs.value) }
        focus("Track 3")
        act { songs.value = songs.value.filter { it.id != 3 } }
        assertEquals("Track 4", focused().first())
        // The last song gives it to the one above it.
        focus("Track 5")
        act { songs.value = songs.value.filter { it.id != 5 } }
        assertEquals("Track 4", focused().first())
        act { songs.value = emptyList() }
        assertEquals(listOf("Play"), focused())
    }

    /** A list can lose its last songs while the remote is elsewhere, as after a change on the phone. */
    @Test
    fun aShorterListIsStillReachedFromPlay() {
        val songs = mutableStateOf((1..5).map(::song))
        lateinit var remote: FocusManager
        show {
            remote = LocalFocusManager.current
            Songs(songs.value)
        }
        focus("Track 5")
        focus("Play")
        act { songs.value = songs.value.take(2) }
        assertEquals(listOf("Play"), focused())
        act { view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)) }
        assertEquals("Track 2", focused().first())
    }

    /** Home shows the stored feed first and the new one when it arrives, while the remote is in use. */
    @Test
    fun aRefreshedHomeKeepsTheFocus() {
        fun shelf(title: String, vararg names: String) = HomeSection(title, names.map { HomeItem.Playlist(id = it, name = it, subtitle = "", imageUrl = "") })
        val tokens = SpotifyTokenProvider.tokenSource
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(IllegalStateException("offline")) }
        try {
            val repository = AppRepository(Api(context))
            val model = HomeViewModel(repository)
            fun field(name: String) = HomeViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(model)
            val load = field("homeRefresh") as Job
            repeat(400) { if (!load.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
            assertTrue(load.isCompleted)
            @Suppress("UNCHECKED_CAST")
            val feed = field("_home") as MutableStateFlow<Response<HomeFeedModel>>
            fun feed(vararg shelves: HomeSection) { feed.value = Response.Success(HomeFeedModel(sections = shelves.toList())) }
            val made = shelf("Made for you", "Mix 1", "Mix 2", "Mix 3")
            val recent = shelf("Recent", "Evening", "Morning")
            feed(made, recent)
            show {
                TvHomeScreen(
                    model, LibraryViewModel(repository), AccountModel(), "", "", "", isPlaying = false, phoneOnline = false,
                    onOpenNowPlaying = {}, onSelectSearch = {}, onSelectLibrary = {}, onOpenSettings = {}, onOpenLikedSongs = {},
                    onOpenPlaylist = { _, _ -> }, onOpenAlbum = { _, _, _ -> }, onOpenArtist = { _, _ -> },
                )
            }
            // The second shelf is built when the first one moves up.
            focusCard("Mix 1")
            focusCard("Morning")
            act { feed(shelf("New", "First"), made, recent) }
            assertEquals("another shelf above", listOf("Morning"), focused())
            act { feed(shelf("New", "First"), made, shelf("Recent", "Night", "Evening")) }
            assertTrue("the card has gone: ${focused()}", focused() == listOf("Night") || focused() == listOf("Evening"))
            act { feed(shelf("New", "First"), made) }
            assertTrue("the shelf has gone: ${focused()}", focused().singleOrNull() in listOf("Mix 1", "Mix 2", "Mix 3"))
        } finally {
            SpotifyTokenProvider.tokenSource = tokens
        }
    }

    @Test
    fun rowsOfALazyListHaveDifferentNamesThatStay() {
        val names = listOf("A", "A", "1:A", "B").rowKeys { it }
        assertEquals(4, names.toSet().size)
        assertEquals(names, listOf("New", "A", "A", "1:A", "B").rowKeys { it }.drop(1))
    }

    @Composable
    private fun Songs(songs: List<SongsModel>) = TvCollectionDetailScaffold(
        title = "List", ownerName = "", ownerAvatar = "", subtitle = "", coverUri = "", isLikedTile = false, isCircularArt = false,
        loading = false, songs = songs, onPlayAll = {}, onShuffleAll = null, onPlayIndex = {},
        chrome = TvDetailChrome(
            player, AccountModel(), "", "", "", isPlaying = false, phoneOnline = false, onOpenNowPlaying = {}, onSelectHome = {}, onSelectSearch = {},
            onSelectLibrary = {}, onOpenSettings = {}, onOpenArtist = { _, _ -> }, onOpenAlbum = { _, _, _ -> }, onOpenShow = { _, _ -> },
        ),
    )

    @Test
    fun theSongsOfThePhoneStayChosenWhenTheirNumberChanges() {
        @Suppress("UNCHECKED_CAST")
        val saved = PhoneDownloadCatalog::class.java.getDeclaredField("_entries").apply { isAccessible = true }
            .get(PhoneDownloadCatalog) as MutableStateFlow<List<RemoteDownloadEntry>>
        fun entries(count: Int) = (1..count).map { RemoteDownloadEntry(songId = it, title = "Saved $it") }
        val tokens = SpotifyTokenProvider.tokenSource
        // No token can be minted, so nothing is asked of the network.
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(IllegalStateException("offline")) }
        lateinit var remote: FocusManager
        val repository = AppRepository(Api(context))
        try {
            show {
                remote = LocalFocusManager.current
                TvLibraryScreen(
                    LibraryViewModel(repository), LikedSongsViewModel(repository, state, context), player, AccountModel(), "", "", "",
                    isPlaying = false, phoneOnline = false, onOpenNowPlaying = {}, onSelectHome = {}, onSelectSearch = {}, onOpenSettings = {},
                    onOpenLikedSongs = {}, onOpenPlaylist = { _, _ -> }, onOpenAlbum = { _, _, _ -> }, onOpenArtist = { _, _ -> },
                )
            }
            act { saved.value = entries(2) }
            click("On Phone (2)")
            act { saved.value = entries(3) }
            focus("Saved 1")
            act { saved.value = listOf(RemoteDownloadEntry(songId = 9, title = "New")) + entries(3) }
            assertTrue("a song came above it: ${focused()}", "Saved 1" in focused())
            act { saved.value = entries(3) }
            // The way up from the list leads to the chosen filter.
            act { remote.moveFocus(FocusDirection.Up) }
            assertEquals(listOf("On Phone (3)"), focused())
            act { saved.value = emptyList() }
            assertTrue("the page is empty: ${texts()}", "Liked Songs" in texts())
        } finally {
            saved.value = emptyList()
            SpotifyTokenProvider.tokenSource = tokens
        }
    }

    @Test
    fun aPairingThatFailedCanBeTriedAgainAtOnce() {
        show { TvPairingScreen(allowCancel = true, onPairedAndSynced = {}, onManualSignIn = {}, onCancel = {}) }
        assertEquals(listOf("New code"), focused())
        act { TvSyncStore.updateSyncProgress(TvSyncProgress(active = true, stage = "Syncing")) }
        act { TvSyncStore.updateSyncProgress(TvSyncProgress(error = "The phone did not answer")) }
        assertEquals(listOf("Try again"), focused())
        click("Try again")
        assertEquals(listOf("New code"), focused())
    }

    /** The length of a song that is still being opened, or of a live stream, is not known. */
    @Test
    fun fastForwardGoesOnWithoutAKnownLength() {
        assertEquals(70_000L, TvMediaKeys.target(60_000L, 0L, 10_000L))
        assertEquals(65_000L, TvMediaKeys.target(60_000L, 65_000L, 10_000L))
        assertEquals(0L, TvMediaKeys.target(4_000L, 65_000L, -10_000L))
    }

    /** The controls hide after two seconds without a key; pausing or seeking then showed nothing at all. */
    @Test
    fun aPlaybackKeyShowsTheControls() {
        play(listOf(song(1), song(2)), 0)
        nowPlaying()
        fun shown() = control("Lyrics").boundsInRoot.height > 0f
        assertTrue(shown())
        repeat(5) { settle() }
        assertFalse(shown())
        act { assertTrue(TvMediaKeys.press(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))) }
        assertTrue(shown())
        repeat(5) { settle() }
        assertFalse(shown())
    }

    /** Next, Previous, Stop and the volume keys act on no control, so the hidden controls do not hold them back. */
    @Test
    fun aKeyThatNeedsNoControlActsWhileTheyAreHidden() {
        play(listOf(song(1), song(2)), 0)
        nowPlaying()
        fun shown() = control("Lyrics").boundsInRoot.height > 0f
        fun taken(key: Int): Boolean {
            repeat(5) { settle() }
            assertFalse(shown())
            var taken = false
            act { taken = view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key)) }
            assertTrue("$key shows the controls", shown())
            act { view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key)) }
            return taken
        }
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_VOLUME_UP)) {
            assertFalse("$key", taken(key))
        }
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_A)) assertTrue("$key", taken(key))
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun aHeldPauseKeyPausesOnce() {
        val callback = SongPlayer.nativePlayingChanged
        val app = SongPlayer.appCtx
        var pauses = 0
        try {
            SongPlayer.appCtx = context
            SongPlayer.nativePlayingChanged = { if (!it) pauses++ }
            for (repeat in 0..5) assertTrue(TvMediaKeys.press(KeyEvent(0L, repeat * 50L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, repeat)))
        } finally {
            SongPlayer.nativePlayingChanged = callback
            SongPlayer.appCtx = app
        }
        assertEquals(1, pauses)
    }

    @Test
    fun theCodeForThePhoneReadsFromLeftToRight() {
        show { TvTheme(rightToLeft = true) { PairingCodeDigits("123456") } }
        val digits = nodes().filter { node -> node.texts().singleOrNull()?.toIntOrNull() != null }
        assertEquals("123456", digits.sortedBy { it.boundsInRoot.left }.joinToString("") { it.texts().single() })
    }

    @Test
    fun aSongThatCannotPlayIsNamed() {
        assertEquals("Couldn't play this track", tvNotice(ExtensionEvent.PlaybackUnavailable))
        assertEquals("Couldn't play this track", tvNotice(ExtensionEvent.NoSourceOnDevice))
        assertEquals("Qobuz needs you to sign in", tvNotice(ExtensionEvent.PlaybackSignInPrompt("q", "Qobuz")))
    }

    private fun song(id: Int) = SongsModel(id, "Track $id", "Same name", "Someone", "", "https://open.spotify.com/track/111111111111111111111$id", "111111111111111111111$id")

    private fun play(queue: List<SongsModel>, index: Int) {
        state.replaceQueueByUser(queue)
        val song = queue[index]
        state.updateSongState(song.coverUri, song.title, song.singer, false, song.id, index, song.album)
    }

    private fun nowPlaying() = show { NowPlaying() }

    @Composable
    private fun NowPlaying() {
        TvNowPlayingScreen(
            player, lyrics, AccountModel(), phoneOnline = false,
            onSelectHome = { opened += "home" }, onSelectSearch = {}, onSelectLibrary = {}, onOpenSettings = {},
            onOpenArtist = { name, id -> opened += "artist $name, $id" },
            onOpenAlbum = { name, artist, id -> opened += "album $name by $artist, $id" },
            onOpenShow = { id, _ -> opened += "show $id" },
            onBack = { opened += "back" },
        )
    }

    /** Shows Search with [found] as the answer to what is typed. */
    private fun search(found: SearchResults) {
        val model = SearchViewModel(AppRepository(Api(context)), state)
        fun field(name: String) = SearchViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field("_results").get(model) as MutableStateFlow<Response<SearchResults>>).value = Response.Success(found)
        @Suppress("UNCHECKED_CAST")
        (field("answered\$delegate").get(model) as MutableState<String?>).value = "x"
        show {
            TvSearchScreen(
                model, AccountModel(), "", "", "", isPlaying = false, phoneOnline = false,
                onOpenNowPlaying = {}, onSelectHome = {}, onSelectLibrary = {}, onOpenSettings = {},
                onOpenAlbum = { name, artist, id -> opened += "album $name by $artist, $id" },
                onOpenArtist = { name, id -> opened += "artist $name, $id" },
                onOpenShow = { id, _ -> opened += "show $id" },
                onOpenCategory = { _, _ -> },
            )
        }
        val typing = nodes().first { it.config.contains(SemanticsActions.SetText) }
        act { checkNotNull(typing.config[SemanticsActions.SetText].action).invoke(AnnotatedString("x")) }
    }

    private fun show(content: @Composable () -> Unit) {
        controller.setup()
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        view = ComposeView(Pictures(controller.get()))
        view.setParentCompositionContext(recomposer)
        view.setContent {
            CompositionLocalProvider(LocalInputModeManager provides Remote, LocalTvPageFocus provides TvPageFocus(), content = content)
        }
        controller.get().setContentView(view)
        settle()
    }

    /** Unit tests have no resources of the app: every picture of the app is an empty one here. */
    private class Pictures(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val pictures = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
            private fun ofApp(id: Int) = id ushr 24 == 0x7f

            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                if (ofApp(id)) outValue.string = "res/picture.png" else super.getValue(id, outValue, resolveRefs)
            }

            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                if (ofApp(id)) BitmapDrawable(this, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)) else super.getDrawable(id, theme)
        }

        override fun getResources(): Resources = pictures
    }

    private fun settle() = repeat(40) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        view.draw(canvas)
    }

    private fun act(change: () -> Unit) {
        change()
        settle()
    }

    private fun back() = act { controller.get().onBackPressedDispatcher.onBackPressed() }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun nodes(): List<SemanticsNode> = views(view).filterIsInstance<RootForTest>()
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }

    /** What a screen reader says for a control: its texts, and the name of its picture. */
    private fun SemanticsNode.texts() =
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun texts(): List<String> = nodes().flatMap { it.texts() }

    /** The texts of the control the remote is on. */
    private fun focused(): List<String> =
        nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.flatMap { it.texts() }

    private fun control(text: String) =
        nodes().first { it.config.contains(SemanticsActions.OnClick) && text in it.texts() }

    /** Gives the focus to the picture named [text], which is the control of a card on Home below the quick picks. */
    private fun focusCard(text: String) = act {
        val card = nodes().last { it.config.contains(SemanticsActions.OnClick) && text in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        checkNotNull(card.config[SemanticsActions.RequestFocus].action).invoke()
    }

    private fun focus(text: String) = act { checkNotNull(control(text).config[SemanticsActions.RequestFocus].action).invoke() }

    private fun press(node: SemanticsNode) {
        act { checkNotNull(node.config[SemanticsActions.RequestFocus].action).invoke() }
        act { checkNotNull(node.config[SemanticsActions.OnClick].action).invoke() }
    }

    private fun click(text: String) = press(control(text))
}
