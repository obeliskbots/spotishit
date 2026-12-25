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

package com.music.spotui.cast

import android.app.Application
import android.content.ContextWrapper
import android.os.Looper
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.Podcasts
import com.music.spotui.tvsync.TvLanDiscovery
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Which speaker plays when the listener chooses another output while the first one still connects. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeakerChoiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audioBefore = Podcasts.audioSource
    private val connectorBefore = SpeakerCast.connector
    private val answers = Collections.synchronizedMap(HashMap<String, Pair<Boolean, String>>())
    private val state = CurrentSongState()
    private val kitchen = Speaker("kitchen")
    private val office = Speaker("office")

    @Before
    fun aSongIsChosen() {
        assumeNotNull(TvLanDiscovery.advertisedHost())
        Podcasts.audioSource = { Result.success(SpotifyEpisodeAudio(url = "https://podcast.example/$it.mp3", format = "MP3_128")) }
        SpeakerCast.connector = ::Socket
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        val song = SongsModel(1, "Title", "Album", "Someone", "", "episode:choice")
        SongPlayer.bindState(state)
        state.updateQueue(listOf(song))
        state.updateSongState("", song.title, song.singer, false, song.id, 0, song.album)
    }

    @After
    fun restore() {
        SpeakerCast.returnToPhone(resumeHere = false)
        SongPlayer.unbindState(state)
        kitchen.close()
        office.close()
        Podcasts.audioSource = audioBefore
        SpeakerCast.connector = connectorBefore
    }

    @Test
    fun aChosenSpeakerBecomesTheOutput() {
        choose(kitchen)
        waitFor { "kitchen" in answers }
        assertEquals(true, answers["kitchen"]?.first)
        assertEquals("kitchen", SpeakerCast.activeName.value)
        assertEquals(listOf("LAUNCH", "LOAD"), kitchen.commands())
    }

    @Test
    fun theSpeakerChosenLastPlaysAndTheFirstIsStopped() {
        kitchen.holdLoad = CountDownLatch(1)
        choose(kitchen)
        waitFor { "LOAD" in kitchen.commands() }
        choose(office)
        kitchen.holdLoad?.countDown()
        waitFor { "office" in answers && "kitchen" in answers && "STOP" in kitchen.commands() }
        assertEquals("office", SpeakerCast.activeName.value)
        assertEquals(false to "", answers["kitchen"])
        assertEquals(listOf("LAUNCH", "LOAD", "STOP"), kitchen.commands())
        assertEquals(listOf("LAUNCH", "LOAD"), office.commands())
    }

    @Test
    fun aSpeakerThatIsNoLongerWantedIsNotAskedToPlay() {
        kitchen.holdStatus = CountDownLatch(1)
        choose(kitchen)
        waitFor { "GET_STATUS" in kitchen.received }
        SpeakerCast.forgetStart()
        kitchen.holdStatus?.countDown()
        waitFor { "kitchen" in answers && kitchen.left }
        assertEquals(false to "", answers["kitchen"])
        assertEquals(emptyList<String>(), kitchen.commands())
        assertEquals(null, SpeakerCast.activeName.value)
    }

    private fun choose(speaker: Speaker) {
        val name = speaker.name
        val device = CastDevice(name, name, "Test", "127.0.0.1", speaker.port, video = false)
        SpeakerCast.start(context, device) { ok, message -> answers[name] = ok to message }
    }

    private fun waitFor(reached: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (!reached() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("answers $answers, kitchen ${kitchen.received}, office ${office.received}", reached())
    }

    /** A speaker on this computer that answers the messages of the Cast protocol. */
    private class Speaker(val name: String) {
        private val server = ServerSocket(0)
        val port: Int = server.localPort
        val received: MutableList<String> = Collections.synchronizedList(ArrayList())

        /** Keep the answer to a LOAD or to the first status question back until they are counted down. */
        @Volatile var holdLoad: CountDownLatch? = null
        @Volatile var holdStatus: CountDownLatch? = null

        /** True once the phone closed its connection. */
        @Volatile var left = false

        init {
            thread(isDaemon = true, name = "speaker-$name") {
                runCatching { while (true) server.accept().use(::answer) }
            }
        }

        fun commands(): List<String> = synchronized(received) { received.filter { it == "LAUNCH" || it == "LOAD" || it == "STOP" } }

        fun close() {
            holdLoad?.countDown()
            holdStatus?.countDown()
            server.close()
        }

        private fun answer(socket: Socket) {
            val input = DataInputStream(socket.getInputStream())
            var running = false
            runCatching {
                while (true) {
                    val frame = CastWire.read(input)
                    val message = JSONObject(frame.payload)
                    received += message.getString("type")
                    val reply = when (message.getString("type")) {
                        "GET_STATUS" -> {
                            if (frame.namespace == CastMessages.NS_RECEIVER) holdStatus?.await(10, TimeUnit.SECONDS)
                            receiverStatus(running)
                        }
                        "LAUNCH" -> receiverStatus(true).also { running = true }
                        "STOP" -> receiverStatus(false).also { running = false }
                        "LOAD" -> {
                            holdLoad?.await(10, TimeUnit.SECONDS)
                            JSONObject("""{"type":"MEDIA_STATUS","status":[{"mediaSessionId":1,"playerState":"PLAYING"}]}""")
                        }
                        else -> continue
                    }
                    reply.put("requestId", message.getInt("requestId"))
                    CastWire.write(socket.getOutputStream(), CastFrame(frame.destination, frame.source, frame.namespace, reply.toString()))
                }
            }
            left = true
        }

        private fun receiverStatus(running: Boolean): JSONObject {
            val status = JSONObject().put("volume", JSONObject().put("level", 0.5).put("muted", false))
            if (running) {
                val app = JSONObject().put("appId", CastMessages.DEFAULT_MEDIA_RECEIVER).put("sessionId", "s-1").put("transportId", "t-1")
                status.put("applications", JSONArray().put(app))
            }
            return JSONObject().put("type", "RECEIVER_STATUS").put("status", status)
        }
    }
}
