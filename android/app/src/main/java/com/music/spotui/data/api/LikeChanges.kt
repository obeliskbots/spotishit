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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Confirm-first flow for a like or unlike of one track. Spotify is the source of
 * truth: the local liked state changes only after the library has confirmed the
 * request.
 *
 * [start] marks the song as pending in [pending] and sends the request in [scope].
 * A pending song ignores further calls. The request is limited to [timeoutMs]. When
 * it is confirmed, [persist] records the change (on the calling dispatcher of
 * [scope]) and [apply] changes the local state through [onMain]. When it fails or
 * times out, nothing changes locally and [unavailable] is called.
 *
 * [pending] maps a song id to the state being sent. It is read by the like controls,
 * so it may be an observable map. [start] and the pending removal run on the caller's
 * thread and on [onMain], so the map must be used from one thread.
 */
class LikeChanges(
    private val scope: CoroutineScope,
    private val timeoutMs: Long,
    private val pending: MutableMap<String, Boolean>,
    private val remote: suspend (trackId: String, liked: Boolean) -> Boolean,
    private val persist: suspend (songId: String, trackId: String, liked: Boolean) -> Unit,
    private val onMain: (() -> Unit) -> Unit,
    private val apply: (songId: String, liked: Boolean) -> Unit,
    private val unavailable: () -> Unit,
) {

    /**
     * Starts a change for [songId]. Returns false, and sends nothing, when the song
     * already has a change in flight or when [trackId] is blank (nothing can be sent
     * to the library). [onDone] receives true when the change was confirmed and false
     * when it was not applied.
     */
    fun start(songId: String, trackId: String, liked: Boolean, onDone: (Boolean) -> Unit = {}): Boolean {
        if (pending.containsKey(songId)) return false
        if (trackId.isBlank()) {
            unavailable()
            onDone(false)
            return false
        }
        pending[songId] = liked
        scope.launch {
            val confirmed = try {
                withTimeoutOrNull(timeoutMs) { remote(trackId, liked) } ?: false
            } catch (error: Exception) {
                false
            }
            if (confirmed) {
                try {
                    persist(songId, trackId, liked)
                } catch (error: Exception) {
                    // The change is confirmed by the library; a failed local record is
                    // corrected by the next complete library fetch.
                }
            }
            onMain {
                pending.remove(songId)
                if (confirmed) apply(songId, liked) else unavailable()
                onDone(confirmed)
            }
        }
        return true
    }
}
