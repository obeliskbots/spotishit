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
package com.music.spotui.plugin.host.callback

import android.os.Bundle
import android.os.Parcel

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.IPlaybackObserver
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.RemoteCommand
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.api.v1.ServiceAccessToken
import com.music.spotui.plugin.host.TestPluginFixtures
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostCallbackAndFanOutTest {

    @Test
    fun v1RemoteCommandReadsWithDefaultsAndV11PreservesTheLegacyParcelBoundary() {
        val parcel = Parcel.obtain()
        try {
            fun writeV1Fields(extras: Bundle) {
                parcel.writeInt(PluginContract.CommandType.PLAY)
                parcel.writeString(null)
                parcel.writeString(null)
                parcel.writeStringList(emptyList())
                parcel.writeInt(0)
                parcel.writeLong(0)
                parcel.writeString(null)
                parcel.writeInt(0)
                parcel.writeInt(0)
                parcel.writeBundle(extras)
            }

            writeV1Fields(Bundle())
            val v1End = parcel.dataPosition()
            parcel.writeInt(1234)
            parcel.setDataPosition(0)
            assertNull(RemoteCommand.CREATOR.createFromParcel(parcel).contextUri)
            assertEquals(v1End, parcel.dataPosition())
            assertEquals(1234, parcel.readInt())

            parcel.setDataPosition(0)
            RemoteCommand(contextUri = "context").writeToParcel(parcel, 0)
            val v11End = parcel.dataPosition()
            parcel.setDataPosition(0)
            assertEquals("context", RemoteCommand.CREATOR.createFromParcel(parcel).contextUri)
            assertEquals(v11End, parcel.dataPosition())

            parcel.setDataPosition(0)
            parcel.readInt()
            parcel.readString()
            parcel.readString()
            parcel.createStringArrayList()
            parcel.readInt()
            parcel.readLong()
            parcel.readString()
            parcel.readInt()
            parcel.readInt()
            assertEquals("context", parcel.readBundle()?.getString(PluginContract.ExtraKeys.CONTEXT_URI))
            assertEquals(v11End, parcel.dataPosition())
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun enforcesCapabilityBoundariesOnObserverAndRemoteControl() {
        val fanOut = PlaybackObserverFanOut()
        val executedCommands = mutableListOf<RemoteCommand>()
        val delegate = object : PlaybackControlDelegate {
            override fun executeRemoteCommand(pluginId: String, command: RemoteCommand): PluginError {
                executedCommands += command
                return PluginError.ok()
            }

            override fun getCurrentSnapshot(): PlaybackSnapshot = PlaybackSnapshot()
        }

        val unprivileged = HostCallbackImpl(
            pluginId = "org.example.unprivileged",
            approvedCapabilities = PluginContract.Capability.CAP_MEDIA_STREAM,
            observerFanOut = fanOut,
            playbackControlDelegate = delegate,
        )
        val dummyObserver = object : IPlaybackObserver.Stub() {
            override fun onPlaybackStateChanged(snapshot: PlaybackSnapshot?) {}
            override fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {}
            override fun onQueueChanged(queueUris: MutableList<String>?, currentIndex: Int) {}
            override fun onAudioRenderingChanged(isRenderingLocally: Boolean, providerId: String?) {}
        }

        unprivileged.registerPlaybackObserver(dummyObserver)
        assertFalse(fanOut.isSubscribed("org.example.unprivileged"))
        assertNull(unprivileged.playbackControl)

        val privileged = HostCallbackImpl(
            pluginId = "org.example.connect",
            approvedCapabilities = PluginContract.Capability.CAP_PLAYBACK_OBSERVER or
                PluginContract.Capability.CAP_REMOTE_CONTROL,
            observerFanOut = fanOut,
            playbackControlDelegate = delegate,
        )
        privileged.registerPlaybackObserver(dummyObserver)
        assertTrue(fanOut.isSubscribed("org.example.connect"))
        val control = privileged.playbackControl
        assertNotNull(control)
        control!!.executeRemoteCommand(RemoteCommand(commandType = PluginContract.CommandType.PAUSE))
        control.playWithContext("context", "track", 2, 123, true)
        control.transferPlayback("device", "track", 345, false)
        control.setShuffle(true)
        control.setRepeatMode(PluginContract.RepeatMode.TRACK)
        control.alignQueue(listOf("track", "next"), 1)
        assertEquals(listOf(2, 1, 7, 8, 9, 11), executedCommands.map { it.commandType })
        assertEquals("context", executedCommands[1].contextUri)
        assertEquals(2, executedCommands[1].queueIndex)
        assertEquals(123L, executedCommands[1].positionMs)
        assertEquals("device", executedCommands[2].targetDeviceId)
        assertEquals(listOf("track", "next"), executedCommands.last().queueTrackUris)
        fanOut.close()
    }

    @Test
    fun brokerCacheAndPickerCallbacksRequireCurrentAuthorization() {
        val fanOut = PlaybackObserverFanOut()
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val changes = mutableListOf<String>()
        var active = true
        val callback = HostCallbackImpl(
            pluginId = plugin.pluginId,
            approvedCapabilities = PluginContract.Capability.CAP_CONNECT_DEVICES or
                PluginContract.Capability.CAP_PREFETCH or PluginContract.Capability.CAP_PICKER_ACTIVITY,
            observerFanOut = fanOut,
            listener = object : PluginCallbackListener {
                override fun onTrackOverrideChanged(pluginId: String, track: TrackDescriptor) {
                    changes += track.spotishitTrackId
                }
            },
            clockMs = { 100L },
            plugin = plugin,
            tokenBroker = ServiceAccessTokenBroker { caller, service, refresh ->
                assertEquals(plugin.signingCertSha256, caller.signingCertSha256)
                assertEquals("spotify", service)
                ServiceAccessToken("bearer", expiresAtEpochMs = if (refresh) 200L else 100L)
            },
            cacheWarmer = MediaCacheWarmer { caller, key, quality, bytes ->
                changes += "${caller.pluginId}/$key/$quality/$bytes"
                null
            },
            authorized = { active },
        )
        try {
            assertNull(callback.requestServiceAccessToken("spotify", false))
            assertEquals("bearer", callback.requestServiceAccessToken("spotify", true)?.accessToken)
            callback.openMediaCacheWriteFd("intro", "lossless", Long.MAX_VALUE)
            callback.openMediaCacheWriteFd("intro", "lossless", 512)
            callback.notifyTrackOverrideChanged(TrackDescriptor("song"))
            active = false
            assertNull(callback.requestServiceAccessToken("spotify", true))
            callback.notifyTrackOverrideChanged(TrackDescriptor("stale"))
            assertEquals(listOf("${plugin.pluginId}/intro/lossless/512", "song"), changes)
        } finally {
            fanOut.close()
        }
    }

    @Test
    fun rateLimitsProgressTicksWhileDeliveringTransitionsImmediately() = runBlocking {
        var now = 1_000L
        val fanOut = PlaybackObserverFanOut(
            minStateIntervalMs = 200L,
            clockMs = { now },
        )
        val received = CopyOnWriteArrayList<PlaybackSnapshot>()
        val observer = object : IPlaybackObserver.Stub() {
            override fun onPlaybackStateChanged(snapshot: PlaybackSnapshot?) {
                if (snapshot != null) received += snapshot
            }

            override fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {}
            override fun onQueueChanged(queueUris: MutableList<String>?, currentIndex: Int) {}
            override fun onAudioRenderingChanged(isRenderingLocally: Boolean, providerId: String?) {}
        }

        try {
            fanOut.register("org.example.connect", observer)

            // Initial PLAYING event -> delivered immediately.
            val t1 = TrackDescriptor("track-1")
            fanOut.notifyPlaybackStateChanged(
                PlaybackSnapshot(state = PluginContract.PlaybackState.PLAYING, track = t1, positionMs = 0L),
            )
            delay(60L)
            assertEquals(1, received.size)

            // Rapid progress updates within 200ms -> throttled until trailing flush or next interval.
            now = 1_050L
            fanOut.notifyPlaybackStateChanged(
                PlaybackSnapshot(state = PluginContract.PlaybackState.PLAYING, track = t1, positionMs = 500L),
            )
            now = 1_100L
            fanOut.notifyPlaybackStateChanged(
                PlaybackSnapshot(state = PluginContract.PlaybackState.PLAYING, track = t1, positionMs = 1_000L),
            )
            delay(40L)
            // Not yet delivered immediately.
            assertEquals(1, received.size)

            // State transition PLAYING -> PAUSED -> bypasses throttle immediately.
            now = 1_120L
            fanOut.notifyPlaybackStateChanged(
                PlaybackSnapshot(state = PluginContract.PlaybackState.PAUSED, track = t1, positionMs = 1_100L),
            )
            delay(60L)
            assertEquals(2, received.size)
            assertEquals(PluginContract.PlaybackState.PAUSED, received.last().state)
            now = 1_130L
            fanOut.notifyPlaybackStateChanged(received.last().copy(pauseReason = PluginContract.PauseReason.AUDIO_FOCUS_LOSS))
            delay(60L)
            assertEquals(3, received.size)
            assertEquals(PluginContract.PauseReason.AUDIO_FOCUS_LOSS, received.last().pauseReason)
        } finally {
            fanOut.close()
        }
    }
}
