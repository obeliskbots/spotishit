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

package com.music.spotui.data.api

import android.app.Application
import android.content.Context
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyInternalToken
import com.metrolist.spotify.models.SpotifyShowDetails
import com.metrolist.spotify.models.SpotifyUser
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.Podcasts
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.ui.screens.FacetSection
import com.music.spotui.ui.screens.HomeFacet
import com.music.spotui.ui.screens.HomeFacets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Release checks for account changes (H3, H4, H6, H10 and the browser token of H7): every
 * account-scoped cache is retired in the one step that stores the new cookies, answers that were
 * requested for the previous account (the profile, the Podcasts chip, the followed shows, a
 * library edit) are dropped when they arrive later, and the offline catalog of each account is
 * kept in its own folder across switches. The checks run the production entry points; only the
 * network requests are replaced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AccountRetireTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultProfile = ProfileCache.profileSource
    private val defaultSections = HomeFacets.sectionSource
    private val defaultFollowed = Podcasts.followedSource
    private val defaultFollowSender = Podcasts.followSender
    private val defaultAudio = Podcasts.audioSource

    @Before
    fun setUp() {
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        // Each test has its own files folder, so the catalog is opened in this one.
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
    }

    @After
    fun tearDown() {
        SpotifyTokenProvider.tokenSource = defaultToken
        ProfileCache.profileSource = defaultProfile
        HomeFacets.sectionSource = defaultSections
        Podcasts.followedSource = defaultFollowed
        Podcasts.followSender = defaultFollowSender
        Podcasts.audioSource = defaultAudio
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
    }

    @Test
    fun sessionTokenComesOnlyFromTheSessionCookie() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "key-a")
        SpotifySession.changeSession(context, "cookie-b", "key-b")
        assertEquals("both cookies change in one step", "key-b", SpotifySession.spKey(context))
        assertTrue(SpotifyTokenProvider.ensureToken(context))
        assertEquals("token-for-cookie-b", Spotify.accessToken)
        // The playback browser has no entry point that installs a token it obtained as the
        // session token (H7), so a token it was given for an earlier account cannot replace
        // this one whenever it arrives.
        val names = (PlaybackAccounts::class.java.declaredMethods + SpotifyTokenProvider::class.java.declaredMethods)
            .map { it.name }
        assertFalse(names.toString(), names.any {
            it.startsWith("mintedFromBrowser") || it.startsWith("acceptBrowserToken") || it.startsWith("setMintedToken")
        })
        assertTrue(SpotifyTokenProvider.isTokenValid())
    }

    @Test
    fun podcastsChipAndFollowedShowsOfThePreviousAccountAreDropped() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        HomeFacets.sectionSource = { _, _ -> listOf(FacetSection("Shows of A", emptyList())) }
        assertEquals("Shows of A", HomeFacets.load(context, HomeFacet.PODCASTS)?.single()?.title)
        assertNotNull(HomeFacets.cached(HomeFacet.PODCASTS))
        Podcasts.followedSource = { Result.success(listOf(SpotifyShowDetails(id = "show-a", name = "Show A"))) }
        Podcasts.refreshFollowed(context, force = true)
        assertEquals(listOf("show-a"), Podcasts.followed.value?.map { it.id })
        assertNotNull(followedStored())

        // Account B signs in: nothing of account A is shown, and B has no stored copy.
        SpotifySession.changeSession(context, "cookie-b", "")
        assertNull(HomeFacets.cached(HomeFacet.PODCASTS))
        assertNull(Podcasts.followed.value)
        assertNull(followedStored())
        Podcasts.loadStored(context)
        assertEquals("account A's stored shows are not shown for B", emptyList<String>(), Podcasts.followed.value?.map { it.id })

        // Requests that started for account A end after the next switch: nothing is kept.
        SpotifySession.changeSession(context, "cookie-a", "")
        val release = CompletableDeferred<Unit>()
        val asked = CompletableDeferred<Unit>()
        HomeFacets.sectionSource = { _, _ ->
            asked.complete(Unit)
            release.await()
            listOf(FacetSection("Late shows of A", emptyList()))
        }
        val followedAsked = CompletableDeferred<Unit>()
        Podcasts.followedSource = {
            followedAsked.complete(Unit)
            release.await()
            Result.success(listOf(SpotifyShowDetails(id = "late-show-a", name = "Late show A")))
        }
        val chip = async(Dispatchers.Default) { HomeFacets.load(context, HomeFacet.PODCASTS) }
        val followed = async(Dispatchers.Default) { Podcasts.refreshFollowed(context, force = true) }
        withTimeout(5_000L) {
            asked.await()
            followedAsked.await()
        }
        SpotifySession.changeSession(context, "cookie-b", "")
        release.complete(Unit)
        assertEquals(emptyList<FacetSection>(), chip.await())
        followed.await()
        assertNull(HomeFacets.cached(HomeFacet.PODCASTS))
        assertTrue(Podcasts.followed.value.isNullOrEmpty())
        assertNull(followedStored())

        // Account A signs in again: its own stored copy is shown, without the late answer.
        SpotifySession.changeSession(context, "cookie-a", "")
        Podcasts.loadStored(context)
        assertEquals(listOf("show-a"), Podcasts.followed.value?.map { it.id })
    }

    @Test
    fun scopeReadDuringTheSessionChangeIsAlreadyOutOfDate() {
        SpotifySession.changeSession(context, "cookie-a", "")
        var seen: HomeCache.Scope? = null
        // The reader runs while the session change stores its cookies, after the first raise of
        // the generation; it still sees the previous session's key.
        HomeCache.retireAccount(context) { seen = HomeCache.scope(context) }
        val scope = seen!!
        assertFalse(HomeCache.isCurrent(context, scope.key, scope.generation))
        assertFalse(HomeCache.isUnchanged(context, scope.key, scope.generation))
        assertTrue(HomeCache.scope(context).let { HomeCache.isCurrent(context, it.key, it.generation) })
    }

    @Test
    fun storingFollowedShowsKeepsTheCopiesOfOtherAccounts() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        val ownerA = HomeCache.accountOwner(context)
        Podcasts.followedSource = { Result.success(listOf(SpotifyShowDetails(id = "show-a", name = "Show A"))) }
        Podcasts.refreshFollowed(context, force = true)

        SpotifySession.changeSession(context, "cookie-b", "")
        Podcasts.followedSource = { Result.success(listOf(SpotifyShowDetails(id = "show-b", name = "Show B"))) }
        Podcasts.refreshFollowed(context, force = true)
        assertNotNull(followedStored())
        val prefs = context.getSharedPreferences("spotishit_podcasts", Context.MODE_PRIVATE)
        assertNotNull("account A's copy is kept", prefs.getString("followed_shows:$ownerA", null))

        SpotifySession.changeSession(context, "cookie-a", "")
        Podcasts.loadStored(context)
        assertEquals(listOf("show-a"), Podcasts.followed.value?.map { it.id })
    }

    @Test
    fun followedShowsAreKeptForTheThreeAccountsStoredMostRecently() = runBlocking {
        val prefs = context.getSharedPreferences("spotishit_podcasts", Context.MODE_PRIVATE)
        // A copy of an account that a previous build stored, with no record of when.
        prefs.edit().putString("followed_shows:stale-owner", "[]").commit()
        val owners = (1..5).map { n ->
            SpotifySession.changeSession(context, "cookie-$n", "")
            Podcasts.followedSource = { Result.success(listOf(SpotifyShowDetails(id = "show-$n", name = "Show $n"))) }
            Podcasts.refreshFollowed(context, force = true)
            HomeCache.accountOwner(context)
        }
        val stored = prefs.all.keys.filter { it.startsWith("followed_shows:") }.toSet()
        assertEquals(owners.takeLast(Podcasts.MAX_FOLLOWED_OWNERS).map { "followed_shows:$it" }.toSet(), stored)

        // Account 3 refreshes again, so account 4's copy is now the oldest after a new account.
        SpotifySession.changeSession(context, "cookie-3", "")
        Podcasts.refreshFollowed(context, force = true)
        SpotifySession.changeSession(context, "cookie-6", "")
        Podcasts.refreshFollowed(context, force = true)
        val after = prefs.all.keys.filter { it.startsWith("followed_shows:") }.toSet()
        assertEquals(setOf(owners[4], owners[2], HomeCache.accountOwner(context)).map { "followed_shows:$it" }.toSet(), after)
    }

    @Test
    fun episodeAddressAnsweredAfterASwitchIsNotKeptForTheNextAccount() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        Podcasts.audioSource = { id ->
            requests.incrementAndGet()
            if (requests.get() == 1) {
                asked.complete(Unit)
                release.await()
            }
            Result.success(com.metrolist.spotify.models.SpotifyEpisodeAudio(url = "https://audio.example/$id-${requests.get()}.mp3", passthrough = "ALLOWED", format = "MP3_128"))
        }
        // The lookup starts for account A and is answered after account B signed in and looked
        // the same episode up itself.
        val lookup = async(Dispatchers.Default) { Podcasts.audioUrl(context, "ep1") }
        withTimeout(5_000L) { asked.await() }
        SpotifySession.changeSession(context, "cookie-b", "")
        assertEquals("https://audio.example/ep1-2.mp3", Podcasts.audioUrl(context, "ep1")?.first)
        release.complete(Unit)
        assertNull("account A's late answer is not returned (M46)", lookup.await())

        // B's own entry survived A's late answer and is used without another request.
        assertEquals("https://audio.example/ep1-2.mp3", Podcasts.audioUrl(context, "ep1")?.first)
        assertEquals(2, requests.get())
    }

    @Test
    fun heartsOfThePreviousAccountAreNotShownToTheNextOne() {
        SpotifySession.changeSession(context, "cookie-a", "")
        com.music.spotui.data.preferences.addLikedSongId(context, "101")
        assertTrue(com.music.spotui.data.preferences.isSongLiked(context, "101"))

        SpotifySession.changeSession(context, "cookie-b", "")
        assertFalse("account B does not see account A's heart", com.music.spotui.data.preferences.isSongLiked(context, "101"))
        com.music.spotui.data.preferences.addLikedSongId(context, "202")
        assertTrue(com.music.spotui.data.preferences.isSongLiked(context, "202"))
    }

    @Test
    fun likeConfirmedForThePreviousAccountIsReportedAsNotMade() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val reported = mutableListOf<Boolean>()
        val forA = SpotifySync.reportFor(context, HomeCache.scope(context)) { reported += it }
        forA(true)
        assertEquals("a success for the signed-in account is reported", listOf(true), reported)

        SpotifySession.changeSession(context, "cookie-b", "")
        // Account A's confirmation arrives after account B signed in: B's screens do not show it.
        forA(true)
        assertEquals(listOf(true, false), reported)
        val forB = SpotifySync.reportFor(context, HomeCache.scope(context)) { reported += it }
        forB(true)
        forB(false)
        assertEquals(listOf(true, false, true, false), reported)
    }

    @Test
    fun playlistRolesOfThePreviousAccountAreReadAgain() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val generationA = HomeCache.generation()
        com.music.spotui.playlistedit.PlaylistEdit.rememberRole("pl1", com.music.spotui.playlistedit.PlaylistRole.OWNER, generationA)
        assertEquals(com.music.spotui.playlistedit.PlaylistRole.OWNER, com.music.spotui.playlistedit.PlaylistEdit.knownRole("pl1"))

        SpotifySession.changeSession(context, "cookie-b", "")
        assertNull("account B does not inherit account A's rights", com.music.spotui.playlistedit.PlaylistEdit.knownRole("pl1"))
        // A role lookup that started for account A and answers after the switch is not kept.
        com.music.spotui.playlistedit.PlaylistEdit.rememberRole("pl1", com.music.spotui.playlistedit.PlaylistRole.OWNER, generationA)
        assertNull(com.music.spotui.playlistedit.PlaylistEdit.knownRole("pl1"))
        com.music.spotui.playlistedit.PlaylistEdit.rememberRole("pl1", com.music.spotui.playlistedit.PlaylistRole.CONTRIBUTOR, HomeCache.generation())
        assertEquals(com.music.spotui.playlistedit.PlaylistRole.CONTRIBUTOR, com.music.spotui.playlistedit.PlaylistEdit.knownRole("pl1"))
    }

    /** The request ended with the page, and the show left the listener's podcasts again. */
    @Test
    fun aShowFollowedJustBeforeItsPageClosesIsFollowed() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        Podcasts.followedSource = { Result.success(emptyList()) }
        Podcasts.refreshFollowed(context, force = true)
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        Podcasts.followSender = { _, _ ->
            asked.complete(Unit)
            runCatching { answer.await() }.isSuccess
        }
        val show = com.music.spotui.podcast.ShowInfo("show-new", "New", "", "", "", false)
        val page = async(Dispatchers.Default) { Podcasts.setFollowed(context, show, true) }
        withTimeout(5_000L) { asked.await() }
        page.cancel()
        answer.complete(Unit)
        page.join()
        assertEquals(listOf("show-new"), Podcasts.followed.value?.map { it.id })
        assertNotNull(followedStored())
    }

    @Test
    fun followChangeAskedBeforeASwitchIsNeitherSentNorStored() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        Podcasts.followedSource = { Result.success(listOf(SpotifyShowDetails(id = "show-a", name = "Show A"))) }
        Podcasts.refreshFollowed(context, force = true)
        val sent = java.util.concurrent.atomic.AtomicInteger()
        Podcasts.followSender = { _, _ -> sent.incrementAndGet(); true }

        // The change is asked for while A is signed in; the token request is answered only after
        // account B signed in.
        // A token placed on the client by other code is not trusted, so the next request mints one.
        Spotify.accessToken = null
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            asked.complete(Unit)
            release.await()
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        val show = com.music.spotui.podcast.ShowInfo("show-new", "New", "", "", "", false)
        val change = async(Dispatchers.Default) { Podcasts.setFollowed(context, show, true) }
        withTimeout(5_000L) { asked.await() }
        assertEquals("the change is shown at once", listOf("show-new", "show-a"), Podcasts.followed.value?.map { it.id })
        SpotifySession.changeSession(context, "cookie-b", "")
        release.complete(Unit)
        assertFalse(change.await())
        assertEquals("nothing is sent for account A after the switch", 0, sent.get())
        assertNull("account B's list is not changed", Podcasts.followed.value)
        assertNull(followedStored())

        // A's stored copy is the one it had before the change.
        SpotifySession.changeSession(context, "cookie-a", "")
        Podcasts.loadStored(context)
        assertEquals(listOf("show-a"), Podcasts.followed.value?.map { it.id })

        // With no switch, the change is sent and stored for the signed-in account.
        assertTrue(Podcasts.setFollowed(context, show, true))
        assertEquals(1, sent.get())
        assertTrue(followedStored().orEmpty().contains("show-new"))
    }

    @Test
    fun profileOfThePreviousAccountIsNeitherShownNorSaved() = runBlocking {
        SpotifySession.changeSession(context, "cookie-a", "")
        ProfileCache.profileSource = { Result.success(SpotifyUser(id = "a", displayName = "Listener A")) }
        ProfileCache.ensure(context).join()
        assertEquals("Listener A", ProfileCache.name)
        assertEquals("Listener A", HomeCache.account?.name)

        SpotifySession.changeSession(context, "cookie-b", "")
        assertNull(ProfileCache.name)
        assertNull(HomeCache.account)

        // A profile request of account A that ends after the next switch changes nothing.
        SpotifySession.changeSession(context, "cookie-a", "")
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        ProfileCache.profileSource = {
            asked.complete(Unit)
            release.await()
            Result.success(SpotifyUser(id = "a", displayName = "Late listener A"))
        }
        val request = ProfileCache.ensure(context)
        withTimeout(5_000L) { asked.await() }
        SpotifySession.changeSession(context, "cookie-b", "")
        release.complete(Unit)
        request.join()
        assertNull(ProfileCache.name)
        assertNull(HomeCache.account)
        val keyB = HomeCache.accountCacheKey(context)
        assertNull(HomeCache.persistent(context).account(keyB))
    }

    @Test
    fun libraryEditsReadForThePreviousAccountAreRefused() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val keyA = HomeCache.accountCacheKey(context)
        val scopeA = HomeCache.scope(context)
        assertTrue(HomeCache.publish(context, keyA, scopeA.generation) {
            HomeCache.playlistSongs["pl1"] = songs(0, 3)
        })

        SpotifySession.changeSession(context, "cookie-b", "")
        val scopeB = HomeCache.scope(context)
        // B sees the same shared playlist, including the track A is about to remove.
        assertTrue(HomeCache.publish(context, scopeB.key, scopeB.generation) {
            HomeCache.library = emptyList()
            HomeCache.playlistSongs["pl1"] = songs(0, 2)
        })
        // A rename or a removal that account A confirmed arrives after the switch.
        assertFalse(SnapshotEdits.editLibrary(context, scopeA) { error("account A's edit must not run") })
        SnapshotEdits.editPlaylist(context, "pl1", scopeA, without(songs(0, 1).single()))
        assertEquals("account A's removal does not change B's list", 2, HomeCache.playlistSongs["pl1"]?.size)
        SnapshotEdits.editPlaylist(context, "pl1", scopeB, without(songs(1, 1).single()))
        assertEquals("an edit for the signed-in account still applies", 1, HomeCache.playlistSongs["pl1"]?.size)
        assertTrue(SnapshotEdits.editLibrary(context, scopeB) { it })
    }

    /** A visit to the library in the moment before a change was saved showed and saved the list without it. */
    @Test
    fun aChangeOfTheLibraryIsKeptWhileItIsNotSavedYet() {
        val before = listOf("one", "two").map { LibraryEntry(it, it, "Playlist", "", isPlaylist = true) }
        for (inMemory in listOf(true, false)) {
            SpotifySession.changeSession(context, "cookie-edit-$inMemory", "")
            val scope = HomeCache.scope(context)
            HomeCache.persistent(context).saveLibrary(scope.key, before)
            assertTrue(HomeCache.publish(context, scope.key, scope.generation) { HomeCache.library = before.takeIf { inMemory } })
            // The change is saved only after the lock is released.
            val shown = HomeCache.underListLock {
                assertTrue(SnapshotEdits.editLibrary(context, scope) { list -> list.filterNot { it.spotifyId == "two" } })
                runBlocking { LibraryPages(context).entries(false).first() }
            }
            if (inMemory) assertFalse("two" in (shown as Response.Success).data.map { it.spotifyId })
            val until = System.currentTimeMillis() + 5_000L
            fun saved() = HomeCache.persistent(context).library(scope.key).orEmpty().map { it.spotifyId }
            while ("two" in saved() && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue("one" in saved())
            assertFalse("saved, in memory before: $inMemory", "two" in saved())
            assertFalse("in memory", "two" in HomeCache.library.orEmpty().map { it.spotifyId })
        }
    }

    @Test
    fun eachAccountKeepsItsCatalogAcrossSwitchesAndABareSessionClear() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val keyA = HomeCache.accountCacheKey(context)
        val catalog = HomeCache.persistent(context)
        val saved = catalog.saveLikedSongs(keyA, songs(0, 3))
        assertTrue("saved: ${catalog.lastSaveError}", saved)

        SpotifySession.changeSession(context, "cookie-b", "")
        val keyB = HomeCache.accountCacheKey(context)
        assertTrue(catalog.saveLikedSongs(keyB, songs(10, 2)))
        assertFalse("a late save for account A is refused", catalog.saveLikedSongs(keyA, songs(20, 1)))
        assertEquals(songs(10, 2), catalog.likedSongs(keyB))
        assertEquals("account A's folder is kept as it was", songs(0, 3), catalog.likedSongs(keyA))

        // Switching back finds account A's lists without any merge, and B's stay.
        SpotifySession.changeSession(context, "cookie-a", "")
        assertEquals(songs(0, 3), HomeCache.persistent(context).likedSongs(keyA))
        assertEquals(songs(10, 2), catalog.likedSongs(keyB))

        // Clearing the session alone removes nothing (the Log out actions also ask for the
        // removal, see logOutRemovalRemovesOnlyTheSignedOutCatalog); nothing is saved while
        // nobody is signed in.
        SpotifySession.changeSession(context, "", "")
        assertFalse(catalog.saveLikedSongs(keyA, songs(30, 1)))
        assertEquals(songs(0, 3), catalog.likedSongs(keyA))
        assertEquals(songs(10, 2), catalog.likedSongs(keyB))
    }

    @Test
    fun logOutRemovalRemovesOnlyTheSignedOutCatalog() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val keyA = HomeCache.accountCacheKey(context)
        val ownerA = HomeCache.accountOwner(context)
        val catalog = HomeCache.persistent(context)
        assertTrue(catalog.saveLikedSongs(keyA, songs(0, 3)))
        SpotifySession.changeSession(context, "cookie-b", "")
        val keyB = HomeCache.accountCacheKey(context)
        assertTrue(catalog.saveLikedSongs(keyB, songs(10, 2)))

        // Account B logs out: the session is cleared, then its catalog removal is asked for.
        val ownerB = HomeCache.accountOwner(context)
        SpotifySession.changeSession(context, "", "")
        SignedOutCatalogs.mark(context, ownerB)
        SignedOutCatalogs.remove(context, ownerB)
        val removals = java.io.File(context.filesDir, "feed_snapshot/removals")
        val until = System.currentTimeMillis() + 5_000L
        while (catalog.likedSongs(keyB) != null || (removals.list()?.isNotEmpty() == true)) {
            assertTrue("the removal finished", System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
        assertEquals("the other login's catalog is kept", songs(0, 3), catalog.likedSongs(keyA))
        assertTrue(ownerA != ownerB)
    }

    @Test
    fun delayedCatalogRemovalLeavesALoginThatSignedInAgain() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val keyA = HomeCache.accountCacheKey(context)
        val ownerA = HomeCache.accountOwner(context)
        val catalog = HomeCache.persistent(context)
        assertTrue(catalog.saveLikedSongs(keyA, songs(0, 3)))

        // A logs out as SpotifySession.logOut does it: the removal is recorded, then the session
        // is cleared. The removal thread is held back.
        SignedOutCatalogs.mark(context, ownerA)
        SpotifySession.changeSession(context, "", "")

        // The same login signs in again; its list is read and updated through the same catalog
        // instance, whose selection of A's folder is kept (no new selection, no use recorded).
        SpotifySession.changeSession(context, "cookie-a", "")
        assertEquals(songs(0, 3), catalog.likedSongs(keyA))
        assertTrue(catalog.saveLikedSongs(keyA, songs(0, 5)))

        // Another account signs in, then the held removal runs: it was cancelled at the sign-in.
        SpotifySession.changeSession(context, "cookie-b", "")
        assertTrue(catalog.removeLogin(ownerA))

        // Reopened, A's updated list is there.
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-a", "")
        assertEquals("H38: the updated list of the returning login is kept", songs(0, 5), HomeCache.persistent(context).likedSongs(keyA))
    }

    @Test
    fun firstPageOfALaterFetchNeverReplacesACompleteListOfTheSameLength() {
        val liked = HomeCache.LIKED_LIST
        val complete = songs(0, 3)
        // The record follows the list memory holds (M40), so the list is placed in memory first.
        HomeCache.likedSongs = complete
        HomeCache.markComplete(liked, complete)
        // A cold fetch's first page has the same length as the complete list in memory.
        assertFalse(HomeCache.pageMayReplace(liked, complete, songs(0, 3)))
        assertFalse(HomeCache.pageMayReplace(liked, complete, songs(0, 5)))
        // A partial list, or one read from disk, is still filled or extended by the rows loaded so far.
        assertTrue(HomeCache.pageMayReplace(liked, null, songs(0, 3)))
        assertTrue(HomeCache.pageMayReplace(liked, songs(0, 2), songs(0, 3)))
        assertFalse(HomeCache.pageMayReplace(liked, songs(0, 4), songs(0, 3)))

        // A removal from a complete list in memory leaves a complete list.
        SpotifySession.changeSession(context, "cookie-a", "")
        val scope = HomeCache.scope(context)
        val playlist = songs(0, 3)
        assertTrue(HomeCache.publish(context, scope.key, scope.generation) {
            HomeCache.playlistSongs["pl1"] = playlist
            HomeCache.markComplete("playlist:pl1", playlist)
        })
        SnapshotEdits.editPlaylist(context, "pl1", scope, without(playlist.first()))
        val remaining = HomeCache.playlistSongs["pl1"]
        assertEquals(2, remaining?.size)
        assertTrue(HomeCache.isComplete("playlist:pl1", remaining))
        assertFalse(HomeCache.pageMayReplace("playlist:pl1", remaining, songs(0, 2)))
        // After an account change nothing is known to be complete.
        SpotifySession.changeSession(context, "cookie-b", "")
        assertFalse(HomeCache.isComplete("playlist:pl1", remaining))
    }

    @Test
    fun listSavedWhileANewerFetchStartsIsAlsoShown() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val key = HomeCache.accountCacheKey(context)
        val generation = HomeCache.generation()
        val list = "playlist:pl3"
        val older = HomeCache.startListFetch(list)
        var newer = 0L
        var shown = false
        // A newer fetch starts while the older one writes its list to disk.
        assertTrue(
            HomeCache.completeList(
                context, key, generation, list, older,
                save = { newer = HomeCache.startListFetch(list) },
                publishMemory = { shown = true },
            ),
        )
        assertTrue("memory follows the list on disk", shown)
        HomeCache.finishListFetch(list, older)
        HomeCache.finishListFetch(list, newer)
    }

    // ------------------------------------------------------------------------------------
    // Round 8: removals keep completeness (H33), the record of complete lists (M40), hearts on
    // return (M43), widget downloads across a cleanup (M47), stale playlist roles (M44)
    // ------------------------------------------------------------------------------------

    @Test
    fun likedRemovalKeepsAPartialListPartialAndACompleteListComplete() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val scope = HomeCache.scope(context)
        val catalog = HomeCache.persistent(context)
        val partial = songs(0, 4)
        assertTrue(catalog.savePartialLikedSongs(scope.key, partial))
        assertTrue(HomeCache.publish(context, scope.key, scope.generation) { HomeCache.likedSongs = partial })

        SnapshotEdits.removeLiked(context, scope, setOf("1", "2"))
        assertEquals(listOf(0, 3), HomeCache.likedSongs?.map { it.id })
        assertFalse(HomeCache.isComplete(HomeCache.LIKED_LIST, HomeCache.likedSongs))
        assertEquals(listOf(0, 3), catalog.likedSongs(scope.key)?.map { it.id })
        assertTrue("the stored list is still partial", catalog.savePartialLikedSongs(scope.key, songs(0, 2)))

        // A complete list stays complete in memory and on disk.
        val full = songs(10, 3)
        assertTrue(catalog.saveLikedSongs(scope.key, full))
        assertTrue(HomeCache.publish(context, scope.key, scope.generation) {
            HomeCache.likedSongs = full
            HomeCache.markComplete(HomeCache.LIKED_LIST, full)
        })
        SnapshotEdits.removeLiked(context, scope, setOf("11"))
        assertEquals(listOf(10, 12), HomeCache.likedSongs?.map { it.id })
        assertTrue(HomeCache.isComplete(HomeCache.LIKED_LIST, HomeCache.likedSongs))
        assertFalse("a first page never replaces it", catalog.savePartialLikedSongs(scope.key, songs(10, 1)))
    }

    @Test
    fun completeListRecordsFollowThePlaylistsMemoryHolds() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val scope = HomeCache.scope(context)
        for (index in 0 until 10) {
            val rows = songs(index * 10, 2)
            HomeCache.publish(context, scope.key, scope.generation) {
                HomeCache.playlistSongs["pl$index"] = rows
                HomeCache.markComplete("playlist:pl$index", rows)
            }
        }
        assertTrue(
            "no record outlives its playlist in memory: ${HomeCache.completeListCountForTest()}",
            HomeCache.completeListCountForTest() <= 6,
        )
        assertTrue(HomeCache.isComplete("playlist:pl9", HomeCache.playlistSongs["pl9"]))
    }

    @Test
    fun returningAccountGetsItsHeartsBackFromItsOwnData() {
        LikeQueue.workerEnabled = false
        try { returningAccountGetsItsHeartsBack() } finally { LikeQueue.workerEnabled = true }
    }

    private fun returningAccountGetsItsHeartsBack() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val keyA = HomeCache.accountCacheKey(context)
        val ownerA = HomeCache.accountOwner(context)
        assertTrue(HomeCache.persistent(context).saveLikedSongs(keyA, songs(0, 3)))
        // A waiting unlike of song 1 and a waiting like of song 50, made while A was signed in.
        LikeQueue.admit(context, ownerA, "1", "t1", false)
        LikeQueue.admit(context, ownerA, "50", "t50", true)

        SpotifySession.changeSession(context, "cookie-b", "")
        assertFalse(com.music.spotui.data.preferences.isSongLiked(context, "0"))

        // A signs in again, offline and without fetching anything.
        SpotifySession.changeSession(context, "cookie-a", "")
        SpotifySync.restoreHearts(context)
        val until = System.currentTimeMillis() + 5_000L
        while (!com.music.spotui.data.preferences.isSongLiked(context, "0")) {
            assertTrue("hearts were restored", System.currentTimeMillis() < until)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val liked = listOf("0", "1", "2", "50").filter { com.music.spotui.data.preferences.isSongLiked(context, it) }
        assertEquals("the stored list plus the waiting choices", listOf("0", "2", "50"), liked)
        context.getSharedPreferences("spotishit_like_queue", Context.MODE_PRIVATE).edit().clear().commit()
        LikeQueue.forgetForTest()
    }

    @Test
    fun widgetCoverDownloadedAcrossACleanupIsNotStored() {
        val loader = com.music.spotui.ui.widget.WidgetArt.loader
        val asked = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        com.music.spotui.ui.widget.WidgetArt.loader = { _, _, px ->
            asked.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
        }
        try {
            val url = "https://img.example/cover-a.jpg"
            var result: java.io.File? = java.io.File("unset")
            val fetch = Thread { result = com.music.spotui.ui.widget.WidgetArt.fetch(context, url, 64) }
            fetch.start()
            assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            com.music.spotui.ui.widget.WidgetArt.forgetCovers(context)
            release.countDown()
            fetch.join(5_000L)
            assertNull("the download is discarded", result)
            assertFalse(com.music.spotui.ui.widget.WidgetArt.file(context, url, 64).exists())
            // A download that starts after the cleanup is stored as before.
            assertNotNull(com.music.spotui.ui.widget.WidgetArt.fetch(context, url, 64))
        } finally {
            com.music.spotui.ui.widget.WidgetArt.loader = loader
        }
    }

    @Test
    fun playlistRoleReadForTheReplacedAccountIsNotReturned() {
        SpotifySession.changeSession(context, "cookie-a", "")
        val generationA = HomeCache.generation()
        SpotifySession.changeSession(context, "cookie-b", "")
        assertFalse(com.music.spotui.playlistedit.PlaylistEdit.rememberRole("pl2", com.music.spotui.playlistedit.PlaylistRole.OWNER, generationA))
        assertTrue(com.music.spotui.playlistedit.PlaylistEdit.rememberRole("pl2", com.music.spotui.playlistedit.PlaylistRole.OWNER, HomeCache.generation()))
    }

    /** The stored followed shows of the signed-in account, kept under its own id. */
    private fun followedStored(): String? =
        context.getSharedPreferences("spotishit_podcasts", Context.MODE_PRIVATE)
            .getString("followed_shows:" + HomeCache.accountOwner(context), null)

    private fun without(song: SongsModel): (List<SongsModel>) -> List<SongsModel> =
        { songs -> songs.filterNot { it.spotifyTrackId == song.spotifyTrackId } }

    private fun songs(first: Int, count: Int) = (first until first + count).map { i ->
        SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:$i", "t$i")
    }
}
