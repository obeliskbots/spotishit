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

package com.music.spotui.auto

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.support.v4.media.session.MediaSessionCompat
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.media.MediaPlaybackManager
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.music.spotui.ui.notification.PlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The templated car screens' connection to the playback session: a media browser of
 * [PlaybackService] that marks itself with [HINT].
 *
 * Browsing, search and picks go through the same session calls Android Auto's media browser uses
 * (see PlaybackService.LibraryCallback), so the car screens show the same library tree and start
 * playback the same way. The link also asks the session for its platform token, which the car
 * host needs before it shows the player template. Every call runs on the main thread.
 */
@UnstableApi
class CarLink(context: Context) {

    private val app = context.applicationContext
    private var pending: ListenableFuture<MediaBrowser>? = null

    /**
     * Runs on the main thread for as long as the car session lasts. Work that must outlive the
     * screen that started it, such as starting playback from a list that is closed when the
     * player opens, runs here; [release] cancels it.
     */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var browser: MediaBrowser? = null

    /** Connects to the session, or returns the browser already connected; null when it fails. */
    suspend fun browser(): MediaBrowser? {
        browser?.takeIf { it.isConnected }?.let { return it }
        val future = pending ?: MediaBrowser.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .setConnectionHints(Bundle().apply { putBoolean(HINT, true) })
            .buildAsync()
            .also { pending = it }
        // Several screens can wait for the same connection, so one waiter that is cancelled (its
        // screen closed) leaves the connection running for the others.
        val connected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { future.await(cancelWithWaiter = false) }
        if (connected == null) {
            Log.w(TAG, "Car screens could not reach the playback session")
            if (pending === future) {
                pending = null
                // Releases the browser too if it connected just after the time limit.
                MediaController.releaseFuture(future)
            }
            return null
        }
        pending = null
        browser = connected
        return connected
    }

    /** The children of the library folder or track list [parentId], or an empty list. */
    suspend fun children(parentId: String): List<MediaItem> {
        val browser = browser() ?: return emptyList()
        val result = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            browser.getChildren(parentId, 0, PAGE_SIZE, null).await()
        } ?: return emptyList()
        return result.value.orEmpty()
    }

    /** Search results for [query], grouped the way the car search shows them. */
    suspend fun search(query: String): List<MediaItem> {
        val browser = browser() ?: return emptyList()
        val result = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            browser.getSearchResult(query, 0, PAGE_SIZE, null).await()
        } ?: return emptyList()
        return result.value.orEmpty()
    }

    /**
     * Starts [item] the way a car pick does: a song starts its list, a Shuffle row shuffles its
     * list and a radio row starts the station. The session starts playback itself.
     */
    suspend fun play(item: MediaItem) {
        val browser = browser() ?: return
        browser.setMediaItems(listOf(MediaItem.Builder().setMediaId(item.mediaId).build()))
    }

    /** Plays row [index] of the queue the session reports to the car (see CarQueue). */
    suspend fun playQueueRow(index: Int) {
        val browser = browser() ?: return
        if (index in 0 until browser.currentTimeline.windowCount) browser.seekToDefaultPosition(index)
    }

    /** The session's token for the car host, or null when the session does not answer. */
    suspend fun token(): MediaSessionCompat.Token? {
        val browser = browser() ?: return null
        val result = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            browser.sendCustomCommand(SessionCommand(ACTION_TOKEN, Bundle.EMPTY), Bundle.EMPTY).await()
        } ?: return null
        if (result.resultCode != SessionResult.RESULT_SUCCESS) return null
        @Suppress("DEPRECATION")
        val platform = result.extras.getParcelable<android.media.session.MediaSession.Token>(TOKEN_KEY)
            ?: return null
        return MediaSessionCompat.Token.fromToken(platform)
    }

    /** The session token, read once and kept for later registrations. */
    private var cachedToken: MediaSessionCompat.Token? = null

    /** What a controller built from [token] reads, so the log shows the car is given a live session. */
    private fun describe(context: Context, token: MediaSessionCompat.Token): String =
        runCatching {
            val controller = android.support.v4.media.session.MediaControllerCompat(context, token)
            val state = controller.playbackState?.state ?: -1
            val title = controller.metadata?.description?.title ?: ""
            "state=$state title=${if (title.isEmpty()) "none" else "present"}"
        }.getOrElse { "token check failed: ${it.javaClass.simpleName}" }

    /**
     * Gives the car the playback session's token, so its player page and mini player can show
     * and control the song. Android Auto keeps the token only while a player page is open,
     * so the player page calls this each time it is shown as well as at the start.
     *
     * Android Auto reads its list of template media apps once per process. If that list was read
     * before this app's car service was installed (for example while the app was being updated),
     * the player page shows "Could not load your selection" until Android Auto restarts; the
     * token itself is still accepted.
     */
    suspend fun registerWithCar(carContext: CarContext, reason: String): Boolean {
        // Asked fresh each time: a session that was rebuilt has a new token.
        val token = token()?.also { cachedToken = it } ?: cachedToken
        if (token == null) {
            Log.w(TAG, "Car player: the playback session gave no token ($reason)")
            return false
        }
        return runCatching {
            (carContext.getCarService(CarContext.MEDIA_PLAYBACK_SERVICE) as MediaPlaybackManager)
                .registerMediaPlaybackToken(token)
            Log.i(TAG, "Car player: session token given to the car ($reason); ${describe(carContext, token)}")
            true
        }.getOrElse {
            Log.w(TAG, "Car player: the car did not take the session token ($reason): ${it.javaClass.simpleName}")
            false
        }
    }

    /** The connected browser, without connecting; for reading the player state. */
    fun connected(): MediaBrowser? = browser?.takeIf { it.isConnected }

    /** Disconnects from the session. */
    fun release() {
        scope.cancel()
        // Cancels a connection still being made, or releases one that finished after its waiter left.
        pending?.let { MediaController.releaseFuture(it) }
        pending = null
        browser?.release()
        browser = null
    }

    private suspend fun <T> ListenableFuture<T>.await(cancelWithWaiter: Boolean = true): T? = suspendCancellableCoroutine { continuation ->
        addListener({
            val value = runCatching { get() }.getOrNull()
            if (continuation.isActive) continuation.resume(value)
        }, ContextCompat.getMainExecutor(app))
        if (cancelWithWaiter) continuation.invokeOnCancellation { cancel(false) }
    }

    companion object {
        /** Connection hint that marks the car screens' media browser. */
        const val HINT = "com.music.spotishit.CAR_APP"

        /**
         * Session command the car screens send to get the session's platform token, which the
         * session returns under [TOKEN_KEY]. Only the car screens' browser may send it.
         */
        const val ACTION_TOKEN = "com.music.spotishit.CAR_TOKEN"
        const val TOKEN_KEY = "token"

        private const val TAG = "SpotishitCar"
        private const val CONNECT_TIMEOUT_MS = 8_000L
        private const val LOAD_TIMEOUT_MS = 25_000L
        private const val PAGE_SIZE = 200
    }
}
