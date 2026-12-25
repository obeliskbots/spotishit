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

package com.music.spotui.di

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.MyApplication
import com.music.spotui.connect.RemoteFollow
import com.music.spotui.connect.RemotePlayback
import com.music.spotui.connect.core.ClusterPlayer
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.stream.DirectFailureCause
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import com.music.spotui.update.AppNotice
import com.music.spotui.update.ConnectivitySnapshot
import com.music.spotui.update.NetworkNotice
import java.lang.reflect.Proxy
import java.time.Duration
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * The queue while servers fail and the connection works. The song keeps its place and its position
 * and is asked for again after growing waits; only a song that no source has is passed over.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServerOutageTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val songs = (1..6).map(::song)
    private val waiting = ReflectionHelpers.getField<ArrayDeque<AppNotice.Item>>(AppNotice, "waiting")
    /** Whether servers were the reason, for each request that Direct failed (see [DirectFailureCause]). */
    private val directFailures = ReflectionHelpers.getField<MutableMap<String, Boolean>>(DirectFailureCause, "ofServers")
    private val state = CurrentSongState()
    private val query get() = SongPlayer.currentRequest
    private val token get() = field("currentRequestToken").getLong(null)

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        val process = ActivityManager.RunningAppProcessInfo("app", Process.myPid(), null)
        process.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
        connection(ConnectivitySnapshot(true, true, true, false, 50_000, false))
        waiting.clear()
        SongPlayer.appCtx = context
        SongPlayer.registerSongs(songs)
        state.replaceQueueByUser(songs)
        state.updateSongState("", songs[0].title, songs[0].singer, true, songs[0].id, 0, songs[0].album)
        SongPlayer.bindState(state)
        SongPlayer.currentRequest = songs[0].url
        field("currentRequestToken").setLong(null, 8_600_000_000L)
        field("userPausedRequestToken").setLong(null, -1L)
        field("consecutiveFailureSkips").setInt(null, 0)
        field("lastFailureWasNetwork").setBoolean(null, false)
        (field("failedQueueIds").get(null) as MutableCollection<*>).clear()
        field("networkRecoveryAttempt").setInt(null, 0)
        for (name in listOf("serverFailedFor", "spotifyFailedFor", "listenerChosenRequest")) field(name).set(null, null)
        (field("notices").get(SongPlayer) as FailureNotices).outageOver()
    }

    @After
    fun tearDown() {
        SongPlayer.stop()
        shadowOf(Looper.getMainLooper()).idle()
        for (name in listOf("holdingFailedTrack", "awaitingStart", "networkRecoveryActive", "lastFailureWasNetwork")) {
            field(name).setBoolean(null, false)
        }
        for (name in listOf("player", "boundState", "userStartedRequest", "pluginStreamQuery")) field(name).set(null, null)
        field("consecutiveFailureSkips").setInt(null, 0)
        songs.forEach {
            PlaybackTransitionGuard.clearFailed(it.id)
            PlaybackStart.resetBackoffOnSuccess(context, it.url)
        }
        directFailures.clear()
        waiting.clear()
        SongPlayer.currentRequest = ""
        SongPlayer.appCtx = null
        connection(null)
    }

    @Test
    fun aFailingServerHoldsTheSongWhateverTheSourceCallsIt() {
        field("listenerChosenRequest").set(null, query)
        val failures = mapOf(
            "no connection to the server" to reported(ErrorCode.ERROR_NETWORK, "failed"),
            "500 as an unknown error" to reported(ErrorCode.ERROR_UNKNOWN, "catalogue answered HTTP 500"),
            "503 as a missing song" to reported(ErrorCode.ERROR_NOT_FOUND, "search answered 503"),
            "504 as a sign-in" to reported(ErrorCode.ERROR_AUTH_REQUIRED, "token request: HTTP 504"),
            "too many requests" to reported(ErrorCode.ERROR_RATE_LIMITED, "slow down", retryAfterMs = 30_000L),
            "no answer" to PluginHostError.Timeout("slow", "resolveStream", 8_000L),
        )
        for ((name, failure) in failures) {
            // The other source answered: it does not have the song.
            fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("other", missing()), attempt("down", failure))))
            assertEquals("$name: the song stays", songs[0].url, query)
            assertTrue("$name: it is asked for again", recovering())
            assertFalse("$name: it is not marked", PlaybackTransitionGuard.unavailable(songs[0]))
            idle(300_000L)
            assertEquals("$name: still the same song", songs[0].id, state.songId.value)
        }
        assertEquals("one message for the whole outage", listOf("The server did not answer"), waiting.map { it.text })
    }

    @Test
    fun aSongNoSourceHasIsStillPassedOver() {
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()), attempt("b", missing()))))
        assertEquals(songs[1].url, query)
        assertFalse(recovering())
    }

    /** The preparation of the next song met a failing server, so Direct rests when the song begins. */
    @Test
    fun aSongDirectWasNotAskedForWaitsUntilItsRestEnds() {
        PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "Direct standby HTTP 503")
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("other", missing()), attempt("direct", missing()))))
        assertEquals(songs[0].url, query)
        assertTrue(recovering())
    }

    @Test
    fun aSongDirectRefusedIsNotAskedForAgainByItself() {
        directFailures[query] = false
        PlaybackStart.noteRateLimitOrLicenseFailure(null, query, "license rejected: HTTP 403")
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("other", missing()), attempt("direct", missing()))))
        assertEquals("it stays selected, as before", songs[0].url, query)
        assertFalse(recovering())
    }

    @Test
    fun aSourceThatRestsForADayDoesNotHoldTheQueueUp() {
        val limit = reported(ErrorCode.ERROR_RATE_LIMITED, "daily limit", retryAfterMs = 20 * 3_600_000L)
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()), attempt("b", limit))))
        assertEquals(songs[1].url, query)
    }

    /** Ten minutes of a failing server: the song is asked for a few times, and goes on being asked for. */
    @Test
    fun theWaitsGrowAndDoNotEnd() {
        field("listenerChosenRequest").set(null, query)
        fail(down())
        var asked = 0
        repeat(600) { asked += failsAgainAfter(1_000L) }
        println("requests for the song in 10 minutes of an outage: $asked")
        assertTrue("$asked requests", asked in 6..8)
        repeat(50) { asked += failsAgainAfter(60_000L) }
        assertTrue("$asked requests in an hour", asked in 14..18)
        assertEquals(songs[0].url, query)
        assertEquals("one message for the whole outage", listOf("The server did not answer"), waiting.map { it.text })

        // The servers work again, and fail anew after a song.
        waiting.clear()
        heard()
        idle(60_000L)
        fail(down())
        repeat(20) { failsAgainAfter(1_000L) }
        assertEquals("another outage", 1, waiting.size)
    }

    /** The server of an extension that fails for one song alone does not end the music. */
    @Test
    fun aSongOnlyAFailingExtensionHasIsLeftOnce() {
        fail(down())
        repeat(40) { failsAgainAfter(1_000L) }
        assertEquals("it waits at first", songs[0].url, query)
        repeat(20) { failsAgainAfter(1_000L) }
        assertEquals("the queue goes on", songs[1].url, query)
        assertFalse("the song is not marked", PlaybackTransitionGuard.unavailable(songs[0]))
        repeat(600) { failsAgainAfter(1_000L) }
        assertEquals("an outage moves the queue by one song only", songs[1].url, query)
        assertTrue(recovering())
    }

    @Test
    fun aSongSpotifysServersFailedForIsNotLeft() {
        fail(down())
        repeat(600) {
            field("spotifyFailedFor").set(null, query)
            failsAgainAfter(1_000L)
        }
        assertEquals(songs[0].url, query)
    }

    @Test
    fun playAsksAtOnceDuringALongWait() {
        fail(down())
        repeat(20) { failsAgainAfter(1_000L) }
        assertEquals("Play is offered", SongPlayer.ConnectionWait.RETRY_AVAILABLE, SongPlayer.connectionWait.value)
        val before = token
        SongPlayer.togglePlayback()
        assertNotEquals("the song is asked for", before, token)
        assertEquals(songs[0].url, query)
        fail(down())
        idle(100L)
        assertEquals("the waits begin anew", SongPlayer.ConnectionWait.RETRYING, SongPlayer.connectionWait.value)
    }

    @Test
    fun aSongCutByAFailingMediaServerGoesOnFromThere() {
        for (code in listOf(408, 429, 500, 502, 503, 504)) {
            playing(positionMs = 95_000L)
            listener().onPlayerError(answered(code))
            assertEquals("$code", songs[0].url, query)
            assertTrue("$code", recovering())
            assertEquals("$code", 95_000L, SongPlayer.retryPositionFor(songs[0].url))
        }
    }

    @Test
    fun aSongWhoseAddressIsGoneIsPassedOver() {
        playing(positionMs = 95_000L)
        listener().onPlayerError(answered(416))
        assertEquals(songs[1].url, query)
    }

    /** The stream of an extension is cut by its server, and no other source has the song. */
    @Test
    fun aCutStreamOfASourceHoldsTheSongWhenNoOtherHasIt() {
        playing(positionMs = 95_000L)
        field("pluginStreamQuery").set(null, songs[0].url)
        field("pluginStreamToken").setLong(null, token)
        @Suppress("UNCHECKED_CAST")
        (field("pluginServingProvider").get(null) as MutableMap<String, String>)[songs[0].url] = "source"
        field("pluginStreamReopened").set(null, songs[0].url to "source")
        listener().onPlayerError(answered(502))
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("other", missing()))))
        assertEquals(songs[0].url, query)
        assertTrue(recovering())
        assertEquals(95_000L, SongPlayer.retryPositionFor(songs[0].url))
    }

    /** Songs that start and break off a moment later do not run through the queue. */
    @Test
    fun songsThatBreakOffCountForTheLimitOfTheQueue() {
        repeat(3) {
            heard()
            idle(5_000L)
            fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()))))
        }
        assertEquals("the third song in a row stays", songs[2].url, query)
    }

    @Test
    fun aSongThatPlayedOnEndsTheRunOfFailures() {
        for (index in 1..4) {
            heard()
            idle(40_000L)
            fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()))))
            assertEquals(songs[index].url, query)
        }
    }

    /** The stream breaks off while the song is paused; the player loads nothing more by itself. */
    @Test
    fun aSongWhoseStreamFailsDuringAPauseGoesOnWithPlay() {
        playing(positionMs = 95_000L)
        SongPlayer.pause()
        val before = token
        listener().onPlayerError(answered(503))
        idle(60_000L)
        assertEquals("it stays paused", before, token)
        SongPlayer.play()
        assertNotEquals("the song is asked for", before, token)
        assertEquals(songs[0].url, query)
        assertEquals(95_000L, SongPlayer.retryPositionFor(songs[0].url))
    }

    /** The queue is at its last row, reached by itself. */
    private fun atTheLastSong() {
        val last = songs.last()
        state.updateSongState("", last.title, last.singer, true, last.id, songs.lastIndex, last.album)
        SongPlayer.currentRequest = last.url
    }

    @Test
    fun aLastSongNoSourceHasEndsTheList() {
        atTheLastSong()
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()))))
        assertEquals("the first song is selected, as after a list that played to its end", songs[0].id, state.songId.value)
        assertFalse("nothing starts by itself", state.playingState.value)
        assertEquals("no stream is asked for", songs.last().url, query)
        SongPlayer.play()
        assertEquals("Play starts the list", songs[0].url, query)
    }

    @Test
    fun aLastSongNoSourceHasStartsTheListAgainWithRepeat() {
        atTheLastSong()
        state.setTrackRepeat(TrackRepeat.LIST)
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()))))
        assertEquals(songs[0].url, query)
    }

    @Test
    fun aChosenLastSongNoSourceHasStaysSelected() {
        atTheLastSong()
        field("listenerChosenRequest").set(null, query)
        fail(PluginHostError.AllProvidersFailed("stream", listOf(attempt("a", missing()))))
        assertEquals(songs.last().url, query)
        assertEquals(songs.last().id, state.songId.value)
        assertFalse(state.playingState.value)
    }

    @Test
    fun aLastSongOnlyAFailingExtensionHasGoesOnWaiting() {
        atTheLastSong()
        fail(down())
        repeat(600) { failsAgainAfter(1_000L) }
        assertEquals(songs.last().url, query)
        assertTrue(recovering())
    }

    /** The song waits for its server while the listener goes on with another output. */
    @Test
    fun aTvThatStartsToPlayEndsTheWait() {
        fail(down())
        assertTrue("a wait goes on by itself", SongPlayer.playsOrWaits())
        val before = token
        try {
            val tv = PairedTv("pair", "tv", "TV", "127.0.0.1", 9, "", 0L)
            TvCast.onTvEvent(context, tv, "state", JSONObject().put("playing", true))
            idle(100L)
            assertTrue("the TV is the output", TvCast.active)
            assertFalse(recovering())
            idle(600_000L)
            assertEquals("the phone asks for nothing", before, token)
        } finally {
            TvCast.returnToPhone(resumeHere = false)
        }
        assertFalse(SongPlayer.playsOrWaits())
    }

    /** Another device of the account plays: the wait ends when it began after it, and only then. */
    @Test
    fun anotherDeviceThatBeginsToPlayEndsTheWait() {
        val lists = RemoteFollow.lists
        RemoteFollow.lists = { null }
        try {
            fail(down())
            RemoteFollow.onRemotePlayback(elsewhere(begins = false))
            idle(100L)
            assertTrue("it already played as the song was asked for here", recovering())
            assertFalse("the waiting song stays on the screen", RemoteFollow.live)

            RemoteFollow.onRemotePlayback(elsewhere(begins = true))
            idle(100L)
            assertFalse("the listener went on there", recovering())
            val before = token
            idle(600_000L)
            assertEquals("the phone asks for nothing", before, token)
        } finally {
            RemoteFollow.resetForTest()
            RemoteFollow.lists = lists
        }
    }

    private fun elsewhere(begins: Boolean) = RemotePlayback(
        "desk", "Desk", "Computer",
        ClusterPlayer("spotify:track:0bbbbbbbbbbbbbbbbbbbbb", null, true, 10_000L, System.currentTimeMillis(), 200_000L),
        begins,
    )

    /** The current request fails for [error] in every source, as the plugin chain reports it. */
    private fun fail(error: PluginHostError) {
        SongPlayer::class.java.getDeclaredMethod(
            "failPluginPlayback", Context::class.java, String::class.java, Long::class.java, PluginHostError::class.java,
        ).apply { isAccessible = true }.invoke(SongPlayer, context, query, token, error)
    }

    /** Lets [ms] pass and fails the request the player made in it, if any. Returns how many it made. */
    private fun failsAgainAfter(ms: Long): Int {
        val before = token
        idle(ms)
        if (token == before) return 0
        fail(down())
        return 1
    }

    private fun heard() {
        SongPlayer::class.java.getDeclaredMethod(
            "noteStartHeard", Context::class.java, String::class.java, Long::class.java, SongsModel::class.java,
            Boolean::class.java, Long::class.java,
        ).apply { isAccessible = true }.invoke(SongPlayer, context, query, token, songs.first { it.url == query }, false, 400L)
    }

    /** The first song plays at [positionMs] from an address on the web. */
    private fun playing(positionMs: Long) {
        val item = MediaItem.Builder().setUri(Uri.parse(songs[0].url)).setMediaId("7").build()
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { proxy, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> item
                "getCurrentPosition" -> positionMs
                "getPlayWhenReady" -> true
                "getApplicationLooper" -> Looper.getMainLooper()
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args[0]
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 1f
                    else -> null
                }
            }
        } as ExoPlayer
        field("player").set(null, player)
        field("resolvedNativeRequest").set(null, token to item.mediaId)
        field("pluginStreamQuery").set(null, null)
        field("refreshedStreamToken").setLong(null, -1L)
    }

    private fun answered(code: Int) = PlaybackException(
        "answered $code",
        InvalidResponseCodeException(code, null, null, emptyMap(), DataSpec(Uri.parse(songs[0].url)), ByteArray(0)),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )

    private fun listener(): Player.Listener = Class.forName("com.music.spotui.di.SongPlayer\$NativeEndListener")
        .getDeclaredConstructor(ExoPlayer::class.java).apply { isAccessible = true }
        .newInstance(field("player").get(null)) as Player.Listener

    private fun down() = PluginHostError.AllProvidersFailed("stream", listOf(attempt("down", reported(ErrorCode.ERROR_NETWORK, "HTTP 503"))))

    private fun missing() = reported(ErrorCode.ERROR_NOT_FOUND, "no such song")

    private fun attempt(id: String, error: PluginHostError) = ProviderAttemptError(id, error)

    private fun reported(code: Int, text: String, retryAfterMs: Long = 0L) =
        PluginHostError.PluginReported("source", PluginError(code, text, retryAfterMs = retryAfterMs))

    private fun recovering() = (field("networkRecoveryJob").get(null) as kotlinx.coroutines.Job?)?.isActive == true

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun song(number: Int) = SongsModel(
        id = 700 + number,
        title = "Song $number",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "https://example.test/$number",
        spotifyTrackId = "",
        durationMs = 200_000,
    )

    private fun connection(now: ConnectivitySnapshot?) =
        NetworkNotice::class.java.getDeclaredField("lastSnapshot").apply { isAccessible = true }.set(null, now)

    private fun field(name: String) = SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }
}
