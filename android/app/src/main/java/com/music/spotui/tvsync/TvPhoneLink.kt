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

package com.music.spotui.tvsync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * Tells the paired phone what Spotishit TV is playing, so the phone shows the TV as its playback
 * device (like a Spotify Connect device) and its player controls the TV.
 *
 * The TV posts an encrypted, signed event to the phone's companion server (`POST /v1/tv/event`):
 * `state` whenever the track or the play state changes, with the queue, and `handoff` when the
 * user moves playback from the TV to the phone. Events are sent at most once per 400 ms; a phone
 * that is not reachable is simply not told.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object TvPhoneLink {

    private const val TAG = "TvPhoneLink"
    private const val PATH = "/v1/tv/event"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private var pending: Job? = null

    /** Sends the current state to the phone shortly, replacing a state event not yet sent. */
    fun stateChanged(context: Context) {
        if (!TvMode.isTv(context)) return
        val app = context.applicationContext
        pending?.cancel()
        pending = scope.launch(serial) {
            delay(400L)
            send(app, "state")
        }
    }

    /**
     * Moves playback to the phone: the phone continues the TV's track from its position and the
     * TV pauses. [done] receives whether the phone accepted it.
     */
    fun handoffToPhone(context: Context, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        scope.launch(serial) {
            val ok = send(app, "handoff")
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (ok) com.music.spotui.di.SongPlayer.pause()
                done(ok)
            }
        }
    }

    private fun send(context: Context, event: String): Boolean {
        val phone = TvSyncStore.pairedPhone(context) ?: return false
        val key = runCatching { TvSyncCrypto.decodeBase64Url(phone.pairKeyBase64) }.getOrNull() ?: return false
        val body = JSONObject()
            .put("event", event)
            .put("state", TvRemote.state(context, full = true))
            .put("sentAt", System.currentTimeMillis())
        val encrypted = TvSyncCrypto.encryptAesGcm(key, body.toString().toByteArray(StandardCharsets.UTF_8))
        val response = runCatching {
            TvLanHttp.execute(
                host = phone.phoneHost,
                port = phone.phonePort,
                method = "POST",
                pathAndQuery = PATH,
                headers = TvLanHttp.signedHeaders(phone.pairId, key, "POST", PATH, mapOf("Content-Type" to "application/octet-stream")),
                body = encrypted,
                connectTimeoutMs = 1_500,
                readTimeoutMs = 3_000,
            )
        }.getOrNull()
        val ok = response?.isSuccessful == true
        if (!ok) Log.d(TAG, "$event not delivered to ${phone.phoneName} (${response?.statusCode ?: "unreachable"})")
        return ok
    }
}
