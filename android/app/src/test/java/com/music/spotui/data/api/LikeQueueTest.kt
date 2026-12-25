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
import android.content.SharedPreferences
import android.os.Looper
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.ConfirmedLikeRules
import com.music.spotui.data.preferences.ConfirmedLikeStore
import com.music.spotui.data.preferences.addLikedSongId
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.update.NetworkBannerState
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.tv.tvIsLiked
import com.music.spotui.update.NetworkNoticeStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The like queue of rounds 8 and 9 as the app uses it: taps go through [SpotifySync.setLiked] and the
 * worker pass through [LikeQueue.pass] with its real sender; only the library request, the token
 * request, the profile request and the clock are replaced.
 *
 * The rules under test: the store holds one entry per account and track with the latest wanted
 * state; every tap is written there first; one worker sends the signed-in account's entries,
 * reads each entry again after its send and sends a changed state next; a try that cannot reach
 * the library waits without being given up; a refusal removes the entry and puts the heart back;
 * entries of another account wait for it; a Log out removes that account's entries only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LikeQueueTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private val defaultProfile = ProfileCache.profileSource
    private val defaultSender = SpotifySync.librarySender
    private val defaultClock = LikeQueue.clock
    private val defaultPreferences = LikeQueue.preferences
    private val defaultOldPreferences = LikeQueue.oldPreferences
    private val defaultTimeout = SpotifySync.likeTimeoutMs

    /** The library state the fake request left, by track id. */
    private val library = ConcurrentHashMap<String, Boolean>()

    /** Every library request, as `track=liked`, in the order they were made. */
    private val requests: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val profileRequests = AtomicInteger()

    @Before
    fun setUp() {
        context.getSharedPreferences("spotishit_like_queue", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("spotishit_offline_likes", Context.MODE_PRIVATE).edit().clear().commit()
        LikeQueue.workerEnabled = false
        LikeQueue.forgetForTest()
        SpotifySync.forgetPendingForTest()
        SpotifyTokenProvider.tokenSource = { spDc, _ ->
            Result.success(SpotifyInternalToken("token-for-$spDc", System.currentTimeMillis() + 3_600_000L))
        }
        SpotifySync.librarySender = { uri, liked -> record(uri, liked) }
        ProfileCache.profileSource = { profileRequests.incrementAndGet(); Result.failure(IOException("no profile in this test")) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        NetworkNoticeStore.publish(NetworkBannerState())
    }

    @After
    fun tearDown() {
        SpotifyTokenProvider.tokenSource = defaultToken
        ProfileCache.profileSource = defaultProfile
        SpotifySync.librarySender = defaultSender
        SpotifySync.likeTimeoutMs = defaultTimeout
        LikeQueue.clock = defaultClock
        LikeQueue.preferences = defaultPreferences
        LikeQueue.oldPreferences = defaultOldPreferences
        LikeQueue.startOwner = ""
        NetworkNoticeStore.publish(NetworkBannerState())
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
        Spotify.accessToken = null
        LikeQueue.forgetForTest()
        LikeQueue.workerEnabled = true
    }

    private fun record(uri: String, liked: Boolean): Result<Unit> {
        val track = uri.removePrefix("spotify:track:")
        requests += "$track=$liked"
        library[track] = liked
        return Result.success(Unit)
    }

    /** Signs in with [cookie] and returns the session's stable key, the account of its taps. */
    private fun signIn(cookie: String): String {
        SpotifySession.changeSession(context, cookie, "")
        return HomeCache.accountOwner(context)
    }

    /** Waits until every write submitted so far ran, then runs what they posted to the main thread. */
    private fun settleWriter() {
        val done = CountDownLatch(1)
        LikeQueue.writer.execute { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun stored(): List<LikeEntry> = LikeQueue.entries(context)

    private fun goOffline() = NetworkNoticeStore.publish(NetworkBannerState(offline = true))

    private fun goOnline() = NetworkNoticeStore.publish(NetworkBannerState())

    // ------------------------------------------------------------------------------------
    // One store of the latest decision, one way in
    // ------------------------------------------------------------------------------------

    @Test
    fun everyTapIsStoredFirstAndOnlyTheLatestChoiceIsSent() = runBlocking {
        val owner = signIn("cookie-a")
        goOffline()
        assertTrue(SpotifySync.setLiked(context, 7, "t1", true))
        assertTrue("the heart shows the tap at once", isSongLiked(context, "7"))
        assertTrue(SpotifySync.setLiked(context, 7, "t1", false))
        assertTrue(SpotifySync.setLiked(context, 7, "t1", true))
        settleWriter()
        assertEquals(
            "one entry per account and track, with the state from before the taps",
            listOf(LikeEntry(owner, "t1", "7", true, before = false)),
            stored().map { it.copy(madeAt = 0L) },
        )
        assertTrue(isSongLiked(context, "7"))

        // Online taps take the same way: they are stored, then the worker sends them.
        goOnline()
        assertTrue(SpotifySync.setLiked(context, 8, "t2", true))
        settleWriter()
        assertTrue("nothing is sent outside the worker", requests.isEmpty())
        val result = LikeQueue.pass(context)!!
        assertEquals(listOf("t1=true", "t2=true"), requests)
        assertEquals(2, result.sent.size)
        assertEquals(0, LikeQueue.count(context))
    }

    @Test
    fun aLikeMadeOfflineIsListedAtOnceAndAfterItWasSent() = runBlocking {
        fun song(n: Int) = SongsModel(n, "Song $n", "Album", "Artist", "", "spotify:track:t$n", "t$n")
        signIn("cookie-a")
        val key = HomeCache.accountCacheKey(context)
        val api = Api(context)
        val catalog = HomeCache.persistent(context)
        assertTrue(catalog.saveLikedSongs(key, listOf(song(1), song(2))))
        suspend fun listed() = (api.getLikedSongs().first() as Response.Success).data.map { it.id }

        goOffline()
        assertTrue(SpotifySync.setLiked(context, 3, "t3", true, song(3)))
        assertTrue(SpotifySync.setLiked(context, 2, "t2", false, song(2)))
        settleWriter()
        assertEquals(listOf(3, 1), listed())
        LikeQueue.forgetForTest()
        assertEquals("a restart keeps the row of a waiting like", listOf(3, 1), listed())

        goOnline()
        LikeQueue.pass(context)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(3, 1), catalog.likedSongs(key).map { it.id })
    }

    @Test
    fun oppositeTapWhileTheSendRunsIsSentNext() = runBlocking {
        signIn("cookie-a")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        SpotifySync.librarySender = { uri, liked ->
            if (requests.isEmpty()) {
                started.complete(Unit)
                release.await()
            }
            record(uri, liked)
        }
        SpotifySync.setLiked(context, 7, "t1", true)
        settleWriter()
        val pass = async(Dispatchers.Default) { LikeQueue.pass(context) }
        val result = try {
            // The send has started before the opposite tap is made (L9: wait for the signal).
            withTimeout(5_000L) { started.await() }
            // The listener changes their mind while the first request runs.
            SpotifySync.setLiked(context, 7, "t1", false)
            settleWriter()
            release.complete(Unit)
            withTimeout(5_000L) { pass.await() }!!
        } finally {
            // The sender is released whatever happened, so a failed check never leaves it waiting.
            release.complete(Unit)
            pass.cancel()
        }
        assertEquals("the newer choice is sent after the first one", listOf("t1=true", "t1=false"), requests)
        assertEquals(false, library["t1"])
        assertEquals(0, LikeQueue.count(context))
        assertEquals(listOf(false), result.sent.map { it.liked })
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(isSongLiked(context, "7"))
    }

    @Test
    fun aTapAfterARestartReplacesTheEntryEvenWhenTheClockWentBack() = runBlocking {
        val owner = signIn("cookie-a")
        var now = 5_000_000_000L
        LikeQueue.clock = { now }
        SpotifySync.librarySender = { _, _ -> Result.failure(IOException("no connection")) }
        LikeQueue.admit(context, owner, "7", "t1", true)
        LikeQueue.pass(context)
        val waiting = stored().single()
        assertEquals("the failed try waits", 1, waiting.waits)
        assertEquals(now + LikeQueue.FIRST_WAIT_MS, waiting.nextAt)

        // The process restarts with the clock a day behind; two taps of another song follow.
        LikeQueue.forgetForTest()
        now -= 24L * 60L * 60L * 1000L
        LikeQueue.admit(context, owner, "8", "t2", true)
        LikeQueue.admit(context, owner, "8", "t2", false)
        assertEquals("the newer tap wins whatever the clock says", false, stored().single { it.trackId == "t2" }.liked)

        SpotifySync.librarySender = { uri, liked -> record(uri, liked) }
        LikeQueue.pass(context)
        assertEquals("an entry whose wait lies far ahead is tried at once", listOf("t1=true", "t2=false"), requests)
        assertEquals(0, LikeQueue.count(context))
    }

    // ------------------------------------------------------------------------------------
    // Accounts
    // ------------------------------------------------------------------------------------

    @Test
    fun entriesOfAnAccountWaitForItWithoutAnyProfileLookup() = runBlocking {
        val ownerA = signIn("cookie-a")
        goOffline()
        SpotifySync.setLiked(context, 7, "t1", true)
        settleWriter()
        goOnline()

        // Another account signs in before the profile of A was ever read.
        val ownerB = signIn("cookie-b")
        LikeQueue.admit(context, ownerB, "9", "t9", true)
        LikeQueue.pass(context)
        assertEquals("only B's own entry is sent", listOf("t9=true"), requests)
        assertEquals(listOf(ownerA), stored().map { it.account })

        // A signs in again; its entry is sent then.
        signIn("cookie-a")
        LikeQueue.pass(context)
        assertEquals(listOf("t9=true", "t1=true"), requests)
        assertEquals(0, LikeQueue.count(context))
        assertEquals("no profile was needed", 0, profileRequests.get())
    }

    @Test
    fun answerAfterAnotherAccountSignedInIsNotAttributedAndTheEntryStays() = runBlocking {
        val ownerA = signIn("cookie-a")
        LikeQueue.admit(context, ownerA, "7", "t1", true)
        SpotifySync.librarySender = { uri, liked ->
            SpotifySession.changeSession(context, "cookie-b", "")
            record(uri, liked)
        }
        val result = LikeQueue.pass(context)!!
        assertTrue(result.sent.isEmpty())
        val entry = stored().single()
        assertEquals(ownerA, entry.account)
        assertEquals("no wait is added for an answer that was not attributed", 0, entry.waits)
    }

    @Test
    fun logOutRemovesOnlyThatAccountsEntries() {
        val ownerA = signIn("cookie-a")
        LikeQueue.admit(context, ownerA, "7", "t1", true)
        LikeQueue.admit(context, "another-login", "8", "t2", false)
        val connect = SpotifySession.authChanged
        SpotifySession.authChanged = {}
        val retired = try { SpotifySession.logOut(context) } finally { SpotifySession.authChanged = connect }
        settleWriter()
        assertEquals("the login retired is the one signed in at the Log out", ownerA, retired)
        assertEquals(listOf("another-login"), stored().map { it.account })
        assertEquals("", SpotifySession.spDc(context))
    }

    @Test
    fun entriesOfASessionNotSeenForThirtyDaysAreDropped() {
        val owner = signIn("cookie-a")
        var now = 10_000_000_000L
        LikeQueue.clock = { now }
        LikeQueue.admit(context, "old-login", "8", "t2", true)
        LikeQueue.admit(context, owner, "7", "t1", true)
        now += LikeQueue.KEEP_OTHER_MS + 1
        LikeQueue.dropOld(context, owner)
        assertEquals(listOf(owner), stored().map { it.account })
    }

    // ------------------------------------------------------------------------------------
    // Outcomes
    // ------------------------------------------------------------------------------------

    @Test
    fun refusalRemovesTheEntryAndPutsTheHeartBack() = runBlocking {
        signIn("cookie-a")
        SpotifySync.librarySender = { _, _ -> Result.failure(Spotify.SpotifyException(400, "not accepted")) }
        SpotifySync.setLiked(context, 7, "t1", true)
        settleWriter()
        assertTrue(isSongLiked(context, "7"))
        val result = LikeQueue.pass(context)!!
        assertEquals(1, result.refused.size)
        assertEquals(0, LikeQueue.count(context))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("the heart shows the library's state again", isSongLiked(context, "7"))
    }

    @Test
    fun temporaryFailuresWaitWithoutGivingTheChangeUp() = runBlocking {
        val owner = signIn("cookie-a")
        var now = 1_000_000L
        LikeQueue.clock = { now }
        // A GraphQL error inside a successful answer (M37), a request limit and a server error.
        val failures = ArrayDeque(listOf<Throwable>(
            Spotify.SpotifyException(200, "temporary", graphQlError = true),
            Spotify.SpotifyException(429, "slow down"),
            Spotify.SpotifyException(503, "unavailable"),
            IOException("no connection"),
        ))
        SpotifySync.librarySender = { uri, liked ->
            failures.removeFirstOrNull()?.let { Result.failure(it) } ?: record(uri, liked)
        }
        LikeQueue.admit(context, owner, "7", "t1", true)
        repeat(4) { round ->
            LikeQueue.pass(context)
            val entry = stored().single()
            assertEquals(round + 1, entry.waits)
            assertTrue("no try before the wait ends", LikeQueue.pass(context)!!.sent.isEmpty())
            now = entry.nextAt
        }
        LikeQueue.pass(context)
        assertEquals(listOf("t1=true"), requests)
        assertEquals(0, LikeQueue.count(context))
    }

    @Test
    fun failureClassification() {
        assertEquals(LikeQueue.Outcome.RETRY, SpotifySync.failureOutcome(Spotify.SpotifyException(200, "x", graphQlError = true)))
        assertEquals(LikeQueue.Outcome.RETRY, SpotifySync.failureOutcome(Spotify.SpotifyException(401, "x")))
        assertEquals(LikeQueue.Outcome.RETRY, SpotifySync.failureOutcome(Spotify.SpotifyException(429, "x")))
        assertEquals(LikeQueue.Outcome.RETRY, SpotifySync.failureOutcome(Spotify.SpotifyException(500, "x")))
        assertEquals(LikeQueue.Outcome.RETRY, SpotifySync.failureOutcome(IOException("x")))
        assertEquals(LikeQueue.Outcome.REFUSED, SpotifySync.failureOutcome(Spotify.SpotifyException(400, "x")))
        assertEquals(LikeQueue.Outcome.REFUSED, SpotifySync.failureOutcome(Spotify.SpotifyException(403, "x")))
    }

    @Test
    fun requestWithoutAnAnswerInTimeIsKeptAndSentLater() = runBlocking {
        signIn("cookie-a")
        SpotifySync.likeTimeoutMs = 200L
        SpotifySync.librarySender = { _, _ -> awaitCancellation() }
        SpotifySync.setLiked(context, 7, "t1", true)
        settleWriter()
        val first = LikeQueue.pass(context)!!
        assertTrue(first.sent.isEmpty())
        assertEquals("the change waits for the next try (G17)", 1, stored().single().waits)
        assertTrue("the heart keeps the choice", isSongLiked(context, "7"))

        val due = stored().single().nextAt
        LikeQueue.clock = { due }
        SpotifySync.librarySender = { uri, liked -> record(uri, liked) }
        LikeQueue.pass(context)
        assertEquals(listOf("t1=true"), requests)
    }

    // ------------------------------------------------------------------------------------
    // Failed writes
    // ------------------------------------------------------------------------------------

    @Test
    fun tapsThatCannotBeStoredShowTheStoredChoiceAgain() = runBlocking {
        val owner = signIn("cookie-a")
        // A choice is stored, then the store stops accepting writes.
        LikeQueue.admit(context, owner, "7", "t1", true)
        addLikedSongId(context, "7")
        LikeQueue.preferences = { FailingPreferences(defaultPreferences(it)) }

        SpotifySync.setLiked(context, 7, "t1", false)
        SpotifySync.setLiked(context, 7, "t1", false)
        settleWriter()
        assertTrue("the heart shows the stored choice", isSongLiked(context, "7"))
        assertEquals(listOf(true), stored().map { it.liked })
        assertFalse(SpotifySync.isLikePending("7"))

        // A song without a stored choice goes back to how it looked before the taps.
        SpotifySync.setLiked(context, 8, "t2", true)
        settleWriter()
        assertFalse(isSongLiked(context, "8"))

        // After a restart only the stored choice is there and it is sent.
        LikeQueue.preferences = defaultPreferences
        LikeQueue.forgetForTest()
        LikeQueue.pass(context)
        assertEquals(listOf("t1=true"), requests)
    }

    // ------------------------------------------------------------------------------------
    // Migration of the queue of earlier test builds
    // ------------------------------------------------------------------------------------

    @Test
    fun earlierQueueIsMovedOnceUnderTheSessionKeys() {
        val hash = "a".repeat(64)
        val other = "b".repeat(64)
        val old = context.getSharedPreferences("spotishit_offline_likes", Context.MODE_PRIVATE)
        val rows = JSONArray()
            .put(JSONObject().put("song", "1").put("track", "t1").put("liked", true).put("owner", hash))
            .put(JSONObject().put("song", "2").put("track", "t2").put("liked", false).put("owner", "u:listener"))
            .put(JSONObject().put("song", "3").put("track", "t3").put("liked", true).put("owner", ""))
            .put(JSONObject().put("song", "4").put("track", "t4").put("liked", true).put("owner", "u:unknown"))
            .put(JSONObject().put("song", "1").put("track", "t1").put("liked", false).put("owner", hash))
        old.edit().putString("queue", rows.toString())
            .putString("identities", JSONObject().put(other, "listener").toString()).commit()

        LikeQueue.migrate(context, hash)
        val moved = stored().map { Triple(it.account, it.trackId, it.liked) }
        assertEquals(
            listOf(Triple(other, "t2", false), Triple(hash, "t3", true), Triple(hash, "t1", false)),
            moved,
        )
        assertFalse(old.contains("queue"))
        LikeQueue.migrate(context, hash)
        assertEquals("a second start moves nothing", 3, LikeQueue.count(context))
        assertNotNull(LikeQueue.decode(LikeQueue.encode(stored())))
    }

    // ------------------------------------------------------------------------------------
    // Round 9: migration (H36)
    // ------------------------------------------------------------------------------------

    @Test
    fun movedChangeNeverComesBackWhenTheOldFileCannotBeCleared() = runBlocking {
        val ownerA = signIn("cookie-a")
        val old = context.getSharedPreferences("spotishit_offline_likes", Context.MODE_PRIVATE)
        old.edit().putString(
            "queue",
            JSONArray().put(JSONObject().put("song", "7").put("track", "t1").put("liked", true).put("owner", ownerA)).toString(),
        ).commit()
        // The old file cannot be cleared; every other write works.
        LikeQueue.oldPreferences = { SelectiveFailingPreferences(defaultOldPreferences(it)) { removed, _ -> removed.isNotEmpty() } }
        LikeQueue.migrate(context, ownerA)
        assertTrue("the old file is still there", old.contains("queue"))

        // The moved like is sent, then a newer unlike.
        LikeQueue.pass(context)
        SpotifySync.setLiked(context, 7, "t1", false)
        settleWriter()
        LikeQueue.pass(context)
        assertEquals(listOf("t1=true", "t1=false"), requests)
        assertEquals(0, LikeQueue.count(context))

        // Restart with the old file still on disk, under another account: nothing is moved again,
        // although the queue is empty now.
        LikeQueue.forgetForTest()
        signIn("cookie-b")
        LikeQueue.migrate(context, HomeCache.accountOwner(context))
        assertEquals(0, LikeQueue.count(context))
        assertTrue(old.contains("queue"))

        // The cleanup is tried again on its own at the next start.
        LikeQueue.oldPreferences = defaultOldPreferences
        LikeQueue.forgetForTest()
        LikeQueue.migrate(context, "")
        assertFalse(old.contains("queue"))
        signIn("cookie-a")
        LikeQueue.pass(context)
        assertEquals("the newer unlike stands", listOf("t1=true", "t1=false"), requests)
        assertEquals(false, library["t1"])
    }

    @Test
    fun failedImportSendsNothingAndKeepsTheFirstOwnerAndNewerTaps() = runBlocking {
        val ownerA = signIn("cookie-a")
        val old = context.getSharedPreferences("spotishit_offline_likes", Context.MODE_PRIVATE)
        old.edit().putString(
            "queue",
            JSONArray()
                .put(JSONObject().put("song", "7").put("track", "t1").put("liked", true).put("owner", ownerA))
                .put(JSONObject().put("song", "9").put("track", "t3").put("liked", true).put("owner", ""))
                .toString(),
        ).commit()
        // The commit that would move the earlier queue fails; taps are still stored.
        LikeQueue.preferences = { SelectiveFailingPreferences(defaultPreferences(it)) { _, put -> "imported" in put } }
        LikeQueue.startOwner = ownerA
        LikeQueue.migrate(context, ownerA)
        assertEquals(0, LikeQueue.count(context))
        SpotifySync.setLiked(context, 7, "t1", false)
        settleWriter()
        assertEquals("the newer tap is stored", listOf(false), stored().map { it.liked })
        assertTrue(LikeQueue.pass(context)!!.sent.isEmpty())
        assertTrue("nothing is sent before the earlier queue was moved", requests.isEmpty())

        // Restart under B with working storage.
        LikeQueue.preferences = defaultPreferences
        LikeQueue.forgetForTest()
        val ownerB = signIn("cookie-b")
        LikeQueue.startOwner = ownerB
        LikeQueue.pass(context)
        assertTrue("B has nothing to send", requests.isEmpty())
        assertEquals("the change without an owner keeps its first session", setOf(ownerA), stored().map { it.account }.toSet())
        assertEquals("the newer tap is not overwritten by the earlier queue", false, stored().single { it.trackId == "t1" }.liked)

        signIn("cookie-a")
        LikeQueue.pass(context)
        assertEquals(listOf("t1=false", "t3=true"), requests)
        assertEquals(0, LikeQueue.count(context))
    }

    // ------------------------------------------------------------------------------------
    // Round 9: a destructive action carries its session (H37, M48, M49)
    // ------------------------------------------------------------------------------------

    @Test
    fun logOutChosenForASessionThatWasReplacedOrEnteredAgainChangesNothing() {
        signIn("cookie-a")
        val shownA = HomeCache.scope(context)
        // A paired phone installs B before the click is handled; B has a waiting change.
        val ownerB = signIn("cookie-b")
        LikeQueue.admit(context, ownerB, "9", "t9", true)
        val removals = File(context.filesDir, "feed_snapshot/removals")
        val connect = SpotifySession.authChanged
        SpotifySession.authChanged = {}
        try {
            assertNull("the Log out chosen on A's card is not made", SpotifySession.logOut(context, "", shownA))
            assertEquals("cookie-b", SpotifySession.spDc(context))
            assertEquals(listOf(ownerB), stored().map { it.account })
            assertFalse(removals.list()?.isNotEmpty() == true)

            // B is shown, then signs out and in again before the click is handled.
            val shownB = HomeCache.scope(context)
            SpotifySession.changeSession(context, "", "")
            signIn("cookie-b")
            assertNull(SpotifySession.logOut(context, "", shownB))
            assertEquals("cookie-b", SpotifySession.spDc(context))
            assertEquals(1, LikeQueue.count(context))

            // The card of the session signed in now logs it out.
            assertEquals(ownerB, SpotifySession.logOut(context, "", HomeCache.scope(context)))
        } finally {
            SpotifySession.authChanged = connect
        }
        assertEquals("", SpotifySession.spDc(context))
        assertEquals(0, LikeQueue.count(context))
    }

    @Test
    fun logOutWhoseQueueCannotBeRemovedIsNotMadeAndTheChangeIsNeverReplayed() = runBlocking {
        val ownerA = signIn("cookie-a")
        LikeQueue.admit(context, ownerA, "7", "t1", true)
        LikeQueue.preferences = { FailingPreferences(defaultPreferences(it)) }
        val removals = File(context.filesDir, "feed_snapshot/removals")
        val connect = SpotifySession.authChanged
        SpotifySession.authChanged = {}
        try {
            assertNull("the Log out is not made", SpotifySession.logOut(context))
            assertEquals("the session is kept", "cookie-a", SpotifySession.spDc(context))
            assertEquals(listOf(ownerA), stored().map { it.account })
            assertFalse("no catalog removal was recorded", removals.list()?.isNotEmpty() == true)

            // After a restart with working storage the Log out is made; the queue goes first.
            LikeQueue.preferences = defaultPreferences
            LikeQueue.forgetForTest()
            assertEquals(ownerA, SpotifySession.logOut(context))
        } finally {
            SpotifySession.authChanged = connect
        }
        assertEquals(0, LikeQueue.count(context))

        // The same session signs in again after a restart: the discarded change is not sent.
        LikeQueue.forgetForTest()
        signIn("cookie-a")
        LikeQueue.pass(context)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun tapThatReachesTheWriterAfterTheLogOutRemovalIsNotStored() {
        val ownerA = signIn("cookie-a")
        val atTap = HomeCache.scope(context)
        val connect = SpotifySession.authChanged
        SpotifySession.authChanged = {}
        try { SpotifySession.logOut(context) } finally { SpotifySession.authChanged = connect }
        // A tap made before the Log out reaches the writer only now.
        assertFalse(LikeQueue.admit(context, ownerA, "7", "t1", true, false, atTap.generation).first)
        assertEquals(0, LikeQueue.count(context))

        // Taps after the same login signed in again are stored.
        signIn("cookie-a")
        val again = HomeCache.scope(context)
        assertTrue(LikeQueue.admit(context, ownerA, "7", "t1", true, false, again.generation).first)
        assertEquals(1, LikeQueue.count(context))
    }

    @Test
    fun changesOfASessionActiveMomentsAgoAreKeptAfterASwitch() = runBlocking {
        val ownerA = signIn("cookie-a")
        var now = 10_000_000_000L
        LikeQueue.clock = { now }
        SpotifySync.librarySender = { _, _ -> Result.failure(IOException("no connection")) }
        LikeQueue.admit(context, ownerA, "7", "t1", true)

        // A long outage: a day after the 30 days, A is still signed in and the try fails again.
        now += LikeQueue.KEEP_OTHER_MS + 24L * 60L * 60L * 1000L
        LikeQueue.pass(context)
        assertEquals(1, stored().single().waits)

        // B signs in and its pass runs at once: A was active moments ago, so its change is kept.
        signIn("cookie-b")
        LikeQueue.pass(context)
        assertEquals(listOf(ownerA), stored().map { it.account })

        // A returns at once and the change is sent.
        SpotifySync.librarySender = { uri, liked -> record(uri, liked) }
        signIn("cookie-a")
        now = stored().single().nextAt
        LikeQueue.pass(context)
        assertEquals(listOf("t1=true"), requests)

        // A session that is not active for 30 days still loses its changes.
        LikeQueue.admit(context, ownerA, "8", "t2", true)
        signIn("cookie-b")
        now += LikeQueue.KEEP_OTHER_MS + 1
        LikeQueue.dropOld(context, HomeCache.accountOwner(context))
        assertEquals(0, LikeQueue.count(context))
    }

    // ------------------------------------------------------------------------------------
    // Round 9: after a final answer the heart shows the library's state (M50-M53)
    // ------------------------------------------------------------------------------------

    @Test
    fun refusalAfterTwoTapsShowsTheStateBeforeThemFromEitherStart() = runBlocking {
        signIn("cookie-a")
        SpotifySync.librarySender = { uri, liked ->
            requests += "${uri.removePrefix("spotify:track:")}=$liked"
            Result.failure(Spotify.SpotifyException(400, "not accepted"))
        }
        // Song 7 starts unliked and song 8 liked; each is toggled twice while offline. No Liked
        // Songs screen is open.
        addLikedSongId(context, "8")
        goOffline()
        SpotifySync.setLiked(context, 7, "t7", true)
        SpotifySync.setLiked(context, 7, "t7", false)
        SpotifySync.setLiked(context, 8, "t8", false)
        SpotifySync.setLiked(context, 8, "t8", true)
        settleWriter()
        assertEquals(listOf(false to false, true to true), stored().map { it.liked to it.before })

        goOnline()
        val result = LikeQueue.pass(context)!!
        assertEquals(listOf("t7=false", "t8=true"), requests)
        assertEquals(2, result.refused.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("song 7 shows the library's state, not the opposite of the last request", isSongLiked(context, "7"))
        assertTrue("song 8 shows the library's state, not the opposite of the last request", isSongLiked(context, "8"))
    }

    @Test
    fun olderRefusalNeverReplacesANewerConfirmation() = runBlocking {
        signIn("cookie-a")
        val yStarted = CompletableDeferred<Unit>()
        val releaseY = CompletableDeferred<Unit>()
        val xTries = AtomicInteger()
        SpotifySync.librarySender = { uri, liked ->
            when (uri.removePrefix("spotify:track:")) {
                "tx" -> if (xTries.getAndIncrement() == 0) Result.failure(Spotify.SpotifyException(400, "not accepted")) else record(uri, liked)
                "ty" -> {
                    yStarted.complete(Unit)
                    releaseY.await()
                    record(uri, liked)
                }
                else -> record(uri, liked)
            }
        }
        SpotifySync.setLiked(context, 1, "tx", true)
        SpotifySync.setLiked(context, 2, "ty", true)
        settleWriter()
        val pass = async(Dispatchers.Default) { LikeQueue.pass(context) }
        try {
            withTimeout(5_000L) { yStarted.await() }
            // X was refused; while Y waits, the listener toggles X off and on again.
            SpotifySync.setLiked(context, 1, "tx", false)
            SpotifySync.setLiked(context, 1, "tx", true)
            settleWriter()
            assertEquals("the new run starts from the library's answer", false, stored().single { it.trackId == "tx" }.before)
            releaseY.complete(Unit)
            withTimeout(5_000L) { pass.await() }
        } finally {
            releaseY.complete(Unit)
            pass.cancel()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Y, then the new like of X, in the same pass", listOf("ty=true", "tx=true"), requests)
        assertTrue("the newer confirmation stands", isSongLiked(context, "1"))
        assertEquals(true, library["tx"])
        assertEquals(0, LikeQueue.count(context))
    }

    @Test
    fun refusalSettledBeforeASwitchStillClearsTheAccountsRecord() = runBlocking {
        signIn("cookie-a")
        val keyA = HomeCache.accountCacheKey(context)
        val yStarted = CompletableDeferred<Unit>()
        val releaseY = CompletableDeferred<Unit>()
        SpotifySync.librarySender = { uri, liked ->
            when (uri.removePrefix("spotify:track:")) {
                "tx" -> Result.failure(Spotify.SpotifyException(400, "not accepted"))
                else -> {
                    yStarted.complete(Unit)
                    releaseY.await()
                    record(uri, liked)
                }
            }
        }
        SpotifySync.setLiked(context, 1, "tx", true)
        SpotifySync.setLiked(context, 2, "ty", true)
        settleWriter()
        val pass = async(Dispatchers.Default) { LikeQueue.pass(context) }
        try {
            withTimeout(5_000L) { yStarted.await() }
            // Another account signs in while Y is being sent.
            SpotifySession.changeSession(context, "cookie-b", "")
            releaseY.complete(Unit)
            withTimeout(5_000L) { pass.await() }
        } finally {
            releaseY.complete(Unit)
            pass.cancel()
        }
        val recent = ConfirmedLikeStore.load(context, keyA, System.currentTimeMillis())
        assertFalse("the record kept while X waited was dropped at its refusal", recent["1"]?.saved == true)
        assertEquals("Y waits for A", listOf("ty"), stored().map { it.trackId })
    }

    @Test
    fun confirmedUnlikeIsShownAfterAListReadDuringALongWait() = runBlocking {
        signIn("cookie-a")
        val key = HomeCache.accountCacheKey(context)
        addLikedSongId(context, "7")
        var reachable = false
        SpotifySync.librarySender = { uri, liked -> if (reachable) record(uri, liked) else Result.failure(IOException("no connection")) }
        SpotifySync.setLiked(context, 7, "t7", false)
        settleWriter()
        LikeQueue.pass(context)
        assertEquals(1, stored().single().waits)

        // The five-minute record runs out during the wait; a full list read still keeps the
        // waiting unlike, so the read does not bring the song back.
        ConfirmedLikeStore.forget(context, key, setOf("7"))
        val changes = SpotifySync.likeChanges(context, key)
        assertEquals(false, changes["7"]?.saved)
        val fresh = listOf(SongsModel(7, "Song 7", "Album", "Artist", "", "spotify:track:t7", "t7"))
        assertTrue(ConfirmedLikeRules.applyFresh(fresh, null, changes) { it.id.toString() }.isEmpty())

        // Something showed the song as liked meanwhile; the next retry succeeds.
        addLikedSongId(context, "7")
        val revision = LikeBus.REVISION.value
        reachable = true
        val due = stored().single().nextAt
        LikeQueue.clock = { due }
        LikeQueue.pass(context)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("t7=false"), requests)
        assertFalse("the confirmed unlike is shown", isSongLiked(context, "7"))
        assertTrue("bound controls were told", LikeBus.REVISION.value > revision)
    }

    @Test
    fun tvReadsTheSameLikedValueAsTheOtherControls() = runBlocking {
        signIn("cookie-a")
        val key = HomeCache.accountCacheKey(context)
        // The loaded Liked Songs list does not hold the song yet.
        HomeCache.likedSongs = emptyList()
        val song = SongsModel(7, "Song 7", "Album", "Artist", "", "spotify:track:t7", "t7")
        SpotifySync.librarySender = { _, _ -> Result.failure(Spotify.SpotifyException(400, "not accepted")) }
        goOffline()
        SpotifySync.setLiked(context, 7, "t7", true)
        settleWriter()
        ConfirmedLikeStore.forget(context, key, setOf("7"))
        assertTrue("the TV shows the waiting like however long it waits", tvIsLiked(context, song))

        val revision = LikeBus.REVISION.value
        goOnline()
        LikeQueue.pass(context)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the TV screens are told about the change", LikeBus.REVISION.value > revision)
        assertFalse("the TV shows the library's state after the refusal", tvIsLiked(context, song))
    }

    /** Preferences whose writes are refused, as when the disk is full. */
    private class FailingPreferences(private val base: SharedPreferences) : SharedPreferences by base {
        override fun edit(): SharedPreferences.Editor = FailingEditor(base.edit())
    }

    private class FailingEditor(base: SharedPreferences.Editor) : SharedPreferences.Editor by base {
        override fun commit(): Boolean = false
    }

    /**
     * Preferences whose commits fail when [refuses] says so for the keys the edit removes and the
     * keys it puts, as when one write of several cannot be made.
     */
    private class SelectiveFailingPreferences(
        private val base: SharedPreferences,
        private val refuses: (removed: Set<String>, put: Set<String>) -> Boolean,
    ) : SharedPreferences by base {
        override fun edit(): SharedPreferences.Editor = Editor(base.edit(), refuses)

        private class Editor(
            private val inner: SharedPreferences.Editor,
            private val refuses: (Set<String>, Set<String>) -> Boolean,
        ) : SharedPreferences.Editor by inner {
            private val removed = HashSet<String>()
            private val put = HashSet<String>()
            override fun remove(key: String): SharedPreferences.Editor { removed += key; inner.remove(key); return this }
            override fun putString(key: String, value: String?): SharedPreferences.Editor { put += key; inner.putString(key, value); return this }
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { put += key; inner.putBoolean(key, value); return this }
            override fun commit(): Boolean = if (refuses(removed, put)) false else inner.commit()
        }
    }
}
