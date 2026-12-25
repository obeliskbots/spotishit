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

package com.metrolist.spotify

import com.metrolist.http.HttpClient
import okhttp3.MediaType.Companion.toMediaType

/**
 * Fetches Spotify Canvas — the short looping videos that play behind a track on
 * the mobile app. Uses Spotify's internal `canvaz-cache` service, which speaks
 * Protobuf. We hand-encode the tiny request and hand-decode the response (no
 * protobuf runtime dependency) since the messages are trivial:
 *
 *   EntityCanvazRequest { repeated Entity { string entity_uri = 1 } = 1 }
 *   EntityCanvazResponse { repeated Canvaz { string url = 2; string entity_uri = 5 } = 1 }
 *
 * Auth reuses the web-player access token (same Bearer token as color-lyrics).
 */
object SpotifyCanvas {

    private const val ENDPOINT = "https://spclient.wg.spotify.com/canvaz-cache/v0/canvases"

    private var logger: ((String, String) -> Unit)? = null
    fun setLogger(l: (String, String) -> Unit) { logger = l }
    private fun log(level: String, msg: String) = logger?.invoke(level, "SpotifyCanvas: $msg")

    internal val PROTOBUF = "application/protobuf".toMediaType()

    /** Also sends the requests of [SpotifyTags] and [SpotifyWatchFeed]. The services know them by this name. */
    internal val client by lazy {
        HttpClient(SpotifyRequests.connections) { header("User-Agent", "ktor-client") }
    }

    /**
     * Returns the canvas video URL (…cnvs.mp4) for a track, or null when the
     * service answers that the track has no canvas. A request that fails (no
     * token, an HTTP error status or a transport error) throws
     * [java.io.IOException], so a caller can tell a failure from a confirmed
     * absence. [accessToken] is Spotify's web-player Bearer token (see
     * [Spotify.accessToken]).
     */
    suspend fun canvasUrl(trackId: String, accessToken: String): String? {
        if (trackId.isBlank()) return null
        if (accessToken.isBlank()) throw java.io.IOException("canvas($trackId): no access token")
        val uri = "spotify:track:$trackId"
        val body = encodeRequest(uri)
        return try {
            val resp = client.post(ENDPOINT) {
                header("Authorization", "Bearer $accessToken")
                header("Accept", "application/protobuf")
                setBody(body, PROTOBUF)
            }
            Spotify.hooks.recordNetworkRequest("canvas", trackId, resp.status.value)
            if (resp.status.value !in 200..299) {
                throw java.io.IOException("canvas($trackId) HTTP ${resp.status.value}")
            }
            val url = decodeFirstUrl(resp.readRawBytes())
            log("D", "canvas($trackId) -> ${url ?: "none"}")
            url
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("W", "canvas($trackId) failed: ${e.message}")
            throw e as? java.io.IOException ?: java.io.IOException(e.message, e)
        }
    }

    /** EntityCanvazRequest with a single Entity{entity_uri}. */
    private fun encodeRequest(uri: String): ByteArray =
        ProtoWriter().bytes(1, ProtoWriter().string(1, uri).toByteArray()).toByteArray()

    /** Walks EntityCanvazResponse to the first Canvaz that has an address (field 2). */
    private fun decodeFirstUrl(data: ByteArray): String? {
        val response = ProtoReader(data)
        while (response.next()) {
            if (response.field != 1 || !response.isBytes) {
                response.skip()
                continue
            }
            val canvaz = ProtoReader(response.bytes())
            while (canvaz.next()) {
                if (canvaz.field == 2 && canvaz.isBytes) return canvaz.string()
                canvaz.skip()
            }
        }
        return null
    }
}
