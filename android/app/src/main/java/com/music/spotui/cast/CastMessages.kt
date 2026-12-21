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

import org.json.JSONArray
import org.json.JSONObject

/** The app running on a Cast receiver, as its receiver status reports it. */
data class CastRunningApp(
    val appId: String,
    val sessionId: String,
    val transportId: String,
    val displayName: String,
)

/** A receiver status: the app it runs, if any, and its volume (0..1). */
data class CastReceiverStatus(
    val app: CastRunningApp?,
    val volume: Float,
    val muted: Boolean,
    val stepInterval: Float,
)

/** One media status entry of the Default Media Receiver. */
data class CastMediaStatus(
    val mediaSessionId: Int,
    val playerState: String,
    val idleReason: String,
    val currentTimeMs: Long,
    val durationMs: Long,
    val contentId: String,
) {
    val playing: Boolean get() = playerState == PLAYING
    val buffering: Boolean get() = playerState == BUFFERING || playerState == LOADING
    val idle: Boolean get() = playerState == IDLE

    companion object {
        const val PLAYING = "PLAYING"
        const val PAUSED = "PAUSED"
        const val BUFFERING = "BUFFERING"
        const val LOADING = "LOADING"
        const val IDLE = "IDLE"
        const val FINISHED = "FINISHED"
        const val ERROR = "ERROR"
    }
}

/** What the media server knows about a song it offers to a receiver. */
data class CastMediaInfo(
    val url: String,
    val contentType: String,
    val title: String,
    val artist: String,
    val album: String,
    val imageUrl: String,
    val durationMs: Long,
)

/**
 * Builds the JSON messages that Spotishit sends to a Cast receiver and reads the ones it answers
 * with. The namespaces and message shapes are those of the Cast V2 receiver and media channels
 * used by the Default Media Receiver, which plays a media URL with title, artist and artwork.
 */
object CastMessages {
    const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
    const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

    /** The app id of the Default Media Receiver. */
    const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"

    const val SENDER_ID = "sender-0"
    const val RECEIVER_ID = "receiver-0"

    fun connect(): JSONObject = JSONObject().put("type", "CONNECT").put("origin", JSONObject())
    fun close(): JSONObject = JSONObject().put("type", "CLOSE")
    fun ping(): JSONObject = JSONObject().put("type", "PING")
    fun pong(): JSONObject = JSONObject().put("type", "PONG")

    fun getReceiverStatus(): JSONObject = JSONObject().put("type", "GET_STATUS")
    fun launch(appId: String = DEFAULT_MEDIA_RECEIVER): JSONObject = JSONObject().put("type", "LAUNCH").put("appId", appId)
    fun stopApp(sessionId: String): JSONObject = JSONObject().put("type", "STOP").put("sessionId", sessionId)
    fun setVolume(level: Float): JSONObject =
        JSONObject().put("type", "SET_VOLUME").put("volume", JSONObject().put("level", level.coerceIn(0f, 1f).toDouble()))

    /** A LOAD message that starts [media] at [positionMs], playing at once when [autoplay]. */
    fun load(sessionId: String, media: CastMediaInfo, positionMs: Long, autoplay: Boolean): JSONObject {
        val metadata = JSONObject()
            .put("metadataType", 3) // MusicTrackMediaMetadata
            .put("title", media.title)
            .put("artist", media.artist)
            .put("albumName", media.album)
        if (media.imageUrl.startsWith("http://") || media.imageUrl.startsWith("https://")) {
            metadata.put("images", JSONArray().put(JSONObject().put("url", media.imageUrl)))
        }
        val info = JSONObject()
            .put("contentId", media.url)
            .put("contentUrl", media.url)
            .put("streamType", "BUFFERED")
            .put("contentType", media.contentType)
            .put("metadata", metadata)
        if (media.durationMs > 0L) info.put("duration", media.durationMs / 1000.0)
        return JSONObject()
            .put("type", "LOAD")
            .put("sessionId", sessionId)
            .put("media", info)
            .put("autoplay", autoplay)
            .put("currentTime", positionMs.coerceAtLeast(0L) / 1000.0)
    }

    fun mediaCommand(type: String, mediaSessionId: Int): JSONObject =
        JSONObject().put("type", type).put("mediaSessionId", mediaSessionId)

    fun seek(mediaSessionId: Int, positionMs: Long, resume: Boolean?): JSONObject =
        mediaCommand("SEEK", mediaSessionId).put("currentTime", positionMs.coerceAtLeast(0L) / 1000.0).apply {
            if (resume != null) put("resumeState", if (resume) "PLAYBACK_START" else "PLAYBACK_PAUSE")
        }

    fun getMediaStatus(): JSONObject = JSONObject().put("type", "GET_STATUS")

    /** Reads a RECEIVER_STATUS message, or returns null for any other message. */
    fun receiverStatus(json: JSONObject): CastReceiverStatus? {
        if (json.optString("type") != "RECEIVER_STATUS") return null
        val status = json.optJSONObject("status") ?: return null
        val apps = status.optJSONArray("applications")
        var app: CastRunningApp? = null
        if (apps != null) {
            for (i in 0 until apps.length()) {
                val a = apps.optJSONObject(i) ?: continue
                // Backdrop and idle screens are reported as apps without a transport.
                if (a.optString("transportId").isBlank()) continue
                app = CastRunningApp(
                    appId = a.optString("appId"),
                    sessionId = a.optString("sessionId"),
                    transportId = a.optString("transportId"),
                    displayName = a.optString("displayName"),
                )
                break
            }
        }
        val volume = status.optJSONObject("volume")
        return CastReceiverStatus(
            app = app,
            volume = volume?.optDouble("level", 1.0)?.toFloat()?.takeIf { !it.isNaN() } ?: 1f,
            muted = volume?.optBoolean("muted", false) ?: false,
            stepInterval = volume?.optDouble("stepInterval", 0.05)?.toFloat()?.takeIf { it > 0f && !it.isNaN() } ?: 0.05f,
        )
    }

    /** Reads the first entry of a MEDIA_STATUS message, or returns null when it has none. */
    fun mediaStatus(json: JSONObject): CastMediaStatus? {
        if (json.optString("type") != "MEDIA_STATUS") return null
        val list = json.optJSONArray("status") ?: return null
        val entry = list.optJSONObject(0) ?: return null
        val media = entry.optJSONObject("media")
        return CastMediaStatus(
            mediaSessionId = entry.optInt("mediaSessionId", -1),
            playerState = entry.optString("playerState", CastMediaStatus.IDLE),
            idleReason = entry.optString("idleReason"),
            currentTimeMs = seconds(entry.optDouble("currentTime", 0.0)),
            durationMs = seconds(media?.optDouble("duration", 0.0) ?: 0.0),
            contentId = media?.optString("contentId").orEmpty(),
        )
    }

    /** Whether a MEDIA_STATUS message reports no media session at all (the player was emptied). */
    fun mediaStatusEmpty(json: JSONObject): Boolean =
        json.optString("type") == "MEDIA_STATUS" && (json.optJSONArray("status")?.length() ?: 0) == 0

    private fun seconds(value: Double): Long =
        if (value.isNaN() || value.isInfinite() || value < 0.0) 0L else (value * 1000.0).toLong()
}
