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

package com.music.spotui.ui.notification

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.session.legacy.MediaDescriptionCompat
import androidx.media3.session.legacy.MediaSessionCompat
import androidx.media3.session.legacy.PlaybackStateCompat
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Tells Android the state and the queue of the media session once per change.
 *
 * The media library passes both on with every event of the player, and the state also every three
 * seconds while music plays. A change of song has about ten such events within a fraction of a
 * second, most of them without anything new, and each one wakes the system, its media controls and
 * the Bluetooth service. The build has the library call [state] and [queue] instead of the session
 * (`LibraryHooksClassVisitor` in `build-logic`).
 *
 * A position that only moved with the time is no news: a state carries the time it was taken at and
 * the speed, from which its readers work out the position, as Android asks them to. Android's own
 * Bluetooth service does not. It gives a car or a headset the position as it was announced, so while
 * [positionsAreReadOut] the state goes out as often as the library sends it, and once more when
 * such a device is connected.
 *
 * Called on the main thread only.
 */
@SuppressLint("RestrictedApi")
object SessionAnnouncements {
    /** The largest difference in ms between the announced position, counted on, and the real one. */
    internal const val TOLERANCE_MS = 50L

    /** States with nothing new this shortly after the last one belong to the same change. */
    internal const val SAME_CHANGE_MS = 500L

    /**
     * Outputs of the phone that show nothing. Any other, among them all Bluetooth devices and kinds
     * that a later Android adds, may show the position it is told.
     */
    private val MUTE_OUTPUTS = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_TELEPHONY,
    )

    /** Whether a connected device may show the position exactly as it was announced. */
    internal var positionsAreReadOut = true
        set(value) {
            val came = value && !field
            field = value
            if (came) announceAgain()
        }

    private var app: Context? = null

    /** Whether a car shows the app over Android Auto. */
    private var inCar = false

    /** Android calls it with the outputs of the phone at once, and with every change after that. */
    private val outputs = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = lookAtOutputs()

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = lookAtOutputs()
    }

    private var session = WeakReference<MediaSessionCompat>(null)
    private var lastState: PlaybackStateCompat? = null
    private var lastQueue: List<MediaSessionCompat.QueueItem>? = null
    private var queueKnown = false

    /** Follows what is connected to the phone until [unwatch]. */
    fun watch(context: Context) {
        val app = context.applicationContext
        this.app = app
        app.getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(outputs, Handler(Looper.getMainLooper()))
    }

    fun unwatch() {
        app?.getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(outputs)
        app = null
        inCar = false
        lastState = null
        positionsAreReadOut = true
    }

    /** Called when a car was connected or disconnected. */
    fun carChanged(connected: Boolean) {
        inCar = connected
        lookAtOutputs()
    }

    private fun lookAtOutputs() {
        val app = app ?: return
        positionsAreReadOut = inCar || !onlyMuteOutputs(app)
    }

    /** Announces the last state with the position as it is now. */
    private fun announceAgain() {
        val session = session.get() ?: return
        val last = lastState?.takeIf { it.playbackSpeed != 0f } ?: return
        val now = SystemClock.elapsedRealtime()
        val state = PlaybackStateCompat.Builder(last).setState(last.state, positionAt(last, now), last.playbackSpeed, now).build()
        lastState = state
        session.setPlaybackState(state)
    }

    /** The position that [state] gives for the time [at]. */
    private fun positionAt(state: PlaybackStateCompat, at: Long): Long =
        state.position + ((at - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()

    /** Announces [state] of [session] when it says something that the last one did not. */
    @JvmStatic
    fun state(session: MediaSessionCompat, state: PlaybackStateCompat) {
        follow(session)
        val last = lastState
        if (last != null && isOldNews(last, state)) return
        lastState = state
        session.setPlaybackState(state)
    }

    /** Announces [queue] as the queue of [session] unless it is the one that was announced last. */
    @JvmStatic
    fun queue(session: MediaSessionCompat, queue: List<MediaSessionCompat.QueueItem>?) {
        if (isNewQueue(session, queue)) session.setQueue(queue)
    }

    /** Whether [queue] is not the one announced last for [session]; it counts as announced from now on. */
    internal fun isNewQueue(session: MediaSessionCompat, queue: List<MediaSessionCompat.QueueItem>?): Boolean {
        follow(session)
        if (queueKnown && sameQueue(lastQueue, queue)) return false
        queueKnown = true
        lastQueue = queue
        return true
    }

    /** Whether nothing that shows the position without counting on is connected to the phone. */
    internal fun onlyMuteOutputs(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).all { it.type in MUTE_OUTPUTS } }
            .getOrDefault(false)
    }

    private fun follow(session: MediaSessionCompat) {
        if (this.session.get() === session) return
        this.session = WeakReference(session)
        lastState = null
        lastQueue = null
        queueKnown = false
    }

    private fun isOldNews(last: PlaybackStateCompat, next: PlaybackStateCompat): Boolean {
        val elapsed = next.lastPositionUpdateTime - last.lastPositionUpdateTime
        return abs(next.position - positionAt(last, next.lastPositionUpdateTime)) <= TOLERANCE_MS &&
            sameApartFromPosition(last, next) &&
            (last.playbackSpeed == 0f || elapsed < SAME_CHANGE_MS || !positionsAreReadOut)
    }

    /** The end of the loaded part is left out: it grows by itself, and Android shows it nowhere. */
    private fun sameApartFromPosition(a: PlaybackStateCompat, b: PlaybackStateCompat): Boolean =
        a.state == b.state &&
            a.playbackSpeed == b.playbackSpeed &&
            a.actions == b.actions &&
            a.errorCode == b.errorCode &&
            sameText(a.errorMessage, b.errorMessage) &&
            a.activeQueueItemId == b.activeQueueItemId &&
            same(a.extras, b.extras) &&
            sameActions(a.customActions.orEmpty(), b.customActions.orEmpty())

    private fun sameActions(a: List<PlaybackStateCompat.CustomAction>, b: List<PlaybackStateCompat.CustomAction>): Boolean =
        a.size == b.size && a.indices.all {
            a[it].action == b[it].action && a[it].icon == b[it].icon && sameText(a[it].name, b[it].name) && same(a[it].extras, b[it].extras)
        }

    private fun sameQueue(a: List<MediaSessionCompat.QueueItem>?, b: List<MediaSessionCompat.QueueItem>?): Boolean {
        if (a == null || b == null) return a == null && b == null
        return a.size == b.size && a.indices.all { a[it].queueId == b[it].queueId && sameSong(a[it].description, b[it].description) }
    }

    private fun sameSong(a: MediaDescriptionCompat, b: MediaDescriptionCompat): Boolean =
        a.mediaId == b.mediaId &&
            sameText(a.title, b.title) &&
            sameText(a.subtitle, b.subtitle) &&
            sameText(a.description, b.description) &&
            a.iconBitmap === b.iconBitmap &&
            a.iconUri == b.iconUri &&
            a.mediaUri == b.mediaUri &&
            same(a.extras, b.extras)

    private fun sameText(a: CharSequence?, b: CharSequence?): Boolean = a?.toString() == b?.toString()

    /** Whether both hold equal values. A value that cannot be compared counts as changed. */
    @Suppress("DEPRECATION")
    private fun same(a: Bundle?, b: Bundle?): Boolean {
        val keys = a?.keySet().orEmpty()
        if (keys != b?.keySet().orEmpty()) return false
        return keys.all { key ->
            val one = a?.get(key)
            val other = b?.get(key)
            if (one is Bundle && other is Bundle) same(one, other) else one == other
        }
    }
}
