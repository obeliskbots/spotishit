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

package com.music.spotui.wear

import android.app.Application
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.PutDataMapRequest
import com.music.spotui.MyApplication
import com.music.spotui.data.api.LikeQueue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.wear.shared.WearProtocol
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import org.robolectric.util.ReflectionHelpers

/** When the phone writes to a watch: each message wakes the watch, also while its app is closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WearMessagesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val messages = ArrayList<DataMap>()

    /** A player whose position moves with the clock of the test. */
    private var speed = 1f
    private var startedAt = 0L
    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, _ ->
        when (method.name) {
            "getCurrentPosition" -> ((SystemClock.elapsedRealtime() - startedAt) * speed).toLong()
            "getDuration" -> 3_600_000L
            "getPlaybackParameters" -> PlaybackParameters(speed)
            "getMediaItemCount", "hashCode" -> 1
            else -> when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                else -> null
            }
        }
    } as ExoPlayer

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.appCtx = context
        // A song asked for by an earlier test would be waited for, and the position stay at its start.
        SongPlayer.currentRequest = ""
        LikeQueue.workerEnabled = false
        WearBridge.nowItem = object : NowItem {
            override suspend fun last(): PutDataMapRequest? = null
            override fun publish(item: PutDataMapRequest) {
                messages += item.dataMap
            }
        }
        state.replaceQueueByUser(listOf(song(1), song(2), song(3)))
        state.updateSongState("", song(1).title, song(1).singer, true, 1, 0, "Album")
        setPlaying(true)
        setPlayer(player)
        startedAt = SystemClock.elapsedRealtime()
        SongPlayer.bindState(state)
        forgetEarlierTests()
        WearBridge.ensure(context)
        // The phone is the speaker, whatever the test before this one left behind.
        WearBridge.takeUp(PutDataMapRequest.create(WearProtocol.NOW_PATH))
        send(WearProtocol.Command.HELLO)
        pass(5)
        messages.clear()
    }

    @After
    fun stop() {
        WearBridge.setWatch(false)
        setPlayer(null)
        SongPlayer.unbindState(state)
        LikeQueue.workerEnabled = true
    }

    @Test
    fun aSongThatPlaysOnNeedsNoMessage() {
        pass(600)
        assertEquals(emptyList<DataMap>(), messages)
    }

    @Test
    fun aShortStallIsCorrectedOnceWithinHalfAMinute() {
        startedAt += 1_000L
        pass(60)
        assertEquals(1, messages.size)
        pass(300)
        assertEquals(1, messages.size)
    }

    @Test
    fun anEpisodeAtAnotherSpeedNeedsNoMessageWhenTheWatchCountsWithIt() {
        send(WearProtocol.Command.HELLO_HOLDING + 0)
        changeSpeed(1.5f)
        pass(5)
        assertEquals(1.5f, messages.last().getFloat(WearProtocol.Now.SPEED))
        messages.clear()
        pass(300)
        assertEquals(emptyList<DataMap>(), messages)

        send(WearProtocol.Command.HELLO)
        messages.clear()
        pass(60)
        assertTrue("a watch app that does not know the speed is corrected", messages.size in 8..15)
    }

    @Test
    fun aWatchThatHoldsTheStateGetsNoCopyOfIt() {
        send(WearProtocol.Command.HELLO_HOLDING + 1)
        assertEquals("it holds another one", 1, messages.size)
        send(WearProtocol.Command.HELLO_HOLDING + messages.last().getLong(WearProtocol.Now.STAMP))
        assertEquals(1, messages.size)
        send(WearProtocol.Command.HELLO)
        assertEquals("an earlier watch app does not say what it holds", 2, messages.size)
    }

    @Test
    fun anotherOrderOfTheQueueIsPublished() {
        state.replaceQueueByUser(listOf(song(1), song(3), song(2)))
        pass(2)
        assertEquals(1, messages.size)
        val queue = messages.last().getString(WearProtocol.Now.QUEUE).orEmpty()
        assertTrue(queue, queue.indexOf("Track 3") < queue.indexOf("Track 2"))
    }

    @Test
    fun theWatchSeesThatTheAppHasEnded() {
        SongPlayer.unbindState(state)
        pass(3)
        assertEquals(1, messages.size)
        assertFalse(messages.last().getBoolean(WearProtocol.Now.PLAYING))
        assertEquals("Track 1", messages.last().getString(WearProtocol.Now.TITLE))
    }

    @Test
    fun aSongThatStillLoadedWhenTheAppEndedDoesNotLoadForEver() {
        setPlaying(false)
        shown("_preparingState").value = true
        pass(3)
        assertTrue(messages.last().getBoolean(WearProtocol.Now.LOADING))
        SongPlayer.unbindState(state)
        pass(3)
        assertFalse(messages.last().getBoolean(WearProtocol.Now.LOADING))
    }

    @Test
    fun theWatchHearsThatThePhoneHasTheSoundAlsoWhenItsSessionDoesNotStart() {
        SongPlayer.unbindState(state)
        WearBridge.takeUp(lastOfTheWatch())
        withSession({}) { send(WearProtocol.Command.SPEAKER_PHONE + "1:5000") }
        assertEquals("phone", messages.last().getString(WearProtocol.Now.SPEAKER))
        assertFalse(messages.last().getBoolean(WearProtocol.Now.PLAYING))
    }

    /** The first word of a watch can be a pick, which arrives before the phone has read what it published last. */
    @Test
    fun aPickThatStartsThePhoneAppPlaysOnTheWatch() {
        val read = CompletableDeferred<PutDataMapRequest>()
        val usual = WearBridge.nowItem
        WearBridge.nowItem = object : NowItem by usual {
            override suspend fun last(): PutDataMapRequest = read.await()
        }
        startAnew()
        WearBridge.onRequest("watch", """{"id":"1","kind":"${WearProtocol.Request.PLAY}","item":"song"}""")
        shadowOf(Looper.getMainLooper()).idle()
        read.complete(lastOfTheWatch())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the pick is waited for", ReflectionHelpers.getField<Long>(WearBridge, "pickRedirectUntil") > 0L)
    }

    /** Their sound is found through the queue, which a new process does not have yet. */
    @Test
    fun ownFilesReachTheWatchAfterThePhoneAppStartedAgain() {
        SongPlayer.unbindState(state)
        val channel = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ChannelClient.Channel::class.java)) { _, method, _ ->
            if (method.name == "getPath") WearProtocol.STREAM_PATH else null
        } as ChannelClient.Channel
        var starts = 0
        withSession({ starts++; SongPlayer.bindState(state) }) {
            WearBridge.onChannel(channel)
            shadowOf(Looper.getMainLooper()).idle()
            WearBridge.onChannel(channel)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals("the queue is restored once", 1, starts)
    }

    @Test
    fun aWatchPlaysOnWhenThePhoneAppStartsAgain() {
        // The process of the paused phone app ended while the watch played the second song.
        setPlaying(false)
        SongPlayer.unbindState(state)
        WearBridge.takeUp(lastOfTheWatch())
        assertTrue(WearHook.watchPlays())
        withSession({ SongPlayer.bindState(state) }) { send(WearProtocol.Command.WATCH_ENDED + 1) }
        assertEquals("watch", messages.last().getString(WearProtocol.Now.SPEAKER))
        assertEquals(2, messages.last().getInt(WearProtocol.Now.ROW))
        assertTrue(messages.last().getBoolean(WearProtocol.Now.PLAYING))
    }

    @Test
    fun aWatchThatTakesTheSoundAgainGoesOnWhereItWas() {
        send(WearProtocol.Command.SPEAKER_WATCH)
        send(WearProtocol.Command.WATCH_ENDED + 0)
        send(WearProtocol.Command.WATCH_STATE + "0:60000")
        send(WearProtocol.Command.SPEAKER_WATCH)
        assertEquals("the phone itself stopped at the first song", 1, messages.last().getInt(WearProtocol.Now.ROW))
        assertEquals(60_000L, messages.last().getLong(WearProtocol.Now.POSITION_MS))
    }

    @Test
    fun theNextSongArrivesWithItsCover() {
        val covers = (1..3).map { cover(it) }
        state.replaceQueueByUser((1..3).map { song(it).copy(coverUri = covers[it - 1]) })
        setPlaying(true)
        waitForMessage { it.getString(WearProtocol.Now.COVER_KEY) == covers[0] }
        // The second cover is made while the first song plays.
        Thread.sleep(500)
        pass(2)
        messages.clear()
        state.updateSongState(covers[1], song(2).title, song(2).singer, true, 2, 1, "Album")
        setPlaying(true)
        startedAt = SystemClock.elapsedRealtime()
        pass(5)
        assertEquals(1, messages.size)
        assertEquals(covers[1], messages.last().getString(WearProtocol.Now.COVER_KEY))
    }

    /** What the phone published while the watch played the second song. */
    private fun lastOfTheWatch() = PutDataMapRequest.create(WearProtocol.NOW_PATH).apply {
        dataMap.putString(WearProtocol.Now.SPEAKER, "watch")
        dataMap.putInt(WearProtocol.Now.ROW, 1)
        dataMap.putBoolean(WearProtocol.Now.PLAYING, true)
        dataMap.putLong(WearProtocol.Now.POSITION_AT, System.currentTimeMillis())
    }

    private fun withSession(start: () -> Unit, action: () -> Unit) {
        val before = WearBridge.startSession
        WearBridge.startSession = { start() }
        try {
            action()
        } finally {
            WearBridge.startSession = before
        }
    }

    /** Lets the bridge read what was published last once more, as a new process does. */
    private fun startAnew() {
        val bridge = CoroutineScope(Dispatchers.Main.immediate)
        val takenUp = ReflectionHelpers.getField<Any>(WearBridge, "takenUp\$delegate")
        ReflectionHelpers.setField(takenUp, "_value", bridge.launch { WearBridge.nowItem.last()?.let(WearBridge::takeUp) })
    }

    private fun cover(number: Int): String {
        val file = File(context.cacheDir, "cover$number.png")
        file.outputStream().use { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file.toURI().toString()
    }

    private fun waitForMessage(wanted: (DataMap) -> Boolean) {
        repeat(100) {
            pass(1)
            if (messages.any(wanted)) return
            Thread.sleep(50)
        }
        throw AssertionError("No such message in ${messages.size}")
    }

    private fun changeSpeed(to: Float) {
        val position = (SystemClock.elapsedRealtime() - startedAt) * speed
        speed = to
        startedAt = SystemClock.elapsedRealtime() - (position / to).toLong()
    }

    /** The state accepts "playing" only from a player that holds the requested song. */
    private fun setPlaying(playing: Boolean) {
        shown("_playingState").value = playing
    }

    @Suppress("UNCHECKED_CAST")
    private fun shown(name: String) =
        CurrentSongState::class.java.getDeclaredField(name).apply { isAccessible = true }.get(state) as MutableState<Boolean>

    private fun setPlayer(to: ExoPlayer?) {
        SongPlayer::class.java.getDeclaredField("player").apply { isAccessible = true }.set(SongPlayer, to)
    }

    private fun song(id: Int) =
        SongsModel(id, "Track $id", "Album", "Someone", "", "https://open.spotify.com/track/111111111111111111111$id", "111111111111111111111$id")

    private fun send(command: String) {
        WearBridge.onCommand(command)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
}
