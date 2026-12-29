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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.stream.Lang
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import org.json.JSONObject

/**
 * Asks Shazam's public tag service which song an audio fingerprint belongs to.
 *
 * The watch makes the fingerprint from its microphone (see RecognitionSignature in the watch app);
 * only the fingerprint is sent, never the recording. The request names this app in its user agent
 * and carries the phone's time zone. The answer is turned into the reply the watch shows: title,
 * artist, album, ISRC and a small JPEG of the cover.
 */
object SongRecognition {
    private const val TAG = "SpotishitWear"
    private const val COVER_PX = 160
    private const val MAX_ANSWER_BYTES = 512 * 1024
    private const val MAX_COVER_BYTES = 4 * 1024 * 1024

    private fun readLimited(input: java.io.InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > max) throw java.io.IOException("Answer is too large")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /** The reply for the watch: `match` plus the song, or `error`. Blocking; call off the main thread. */
    fun recognize(context: Context, uri: String, sampleMs: Long): JSONObject {
        if (!uri.startsWith("data:audio/vnd.shazam.sig;base64,")) return JSONObject().put("error", Lang.t("Not a fingerprint"))
        val now = System.currentTimeMillis()
        val body = JSONObject()
            .put("signature", JSONObject().put("samplems", sampleMs).put("timestamp", now).put("uri", uri))
            .put("timestamp", now / 1000)
            .put("timezone", TimeZone.getDefault().id)
        val address = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
            "${UUID.randomUUID().toString().uppercase(Locale.ROOT)}/${UUID.randomUUID()}" +
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Content-Language", "en_US")
            connection.setRequestProperty("User-Agent", "Spotishit/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            when (val code = connection.responseCode) {
                404 -> JSONObject().put("match", false)
                429 -> JSONObject().put("error", Lang.t("Too many tries. Wait a minute and try again."))
                in 200..299 -> parse(connection.inputStream.use { String(readLimited(it, MAX_ANSWER_BYTES), Charsets.UTF_8) })
                else -> {
                    Log.w(TAG, "Recognition service answered HTTP $code")
                    JSONObject().put("error", Lang.t("The recognition service is not answering"))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Recognition request failed: ${e.javaClass.simpleName}")
            JSONObject().put("error", Lang.t("Your phone could not reach the recognition service"))
        } finally {
            connection.disconnect()
        }
    }

    /** The watch's reply from the service's answer; no `track` means no match. */
    internal fun parse(text: String): JSONObject {
        val answer = JSONObject(text)
        val track = answer.optJSONObject("track") ?: return JSONObject().put("match", false)
        val title = track.optString("title")
        if (title.isEmpty()) return JSONObject().put("match", false)
        var album = ""
        val sections = track.optJSONArray("sections")
        if (sections != null) {
            for (i in 0 until sections.length()) {
                val section = sections.optJSONObject(i) ?: continue
                if (section.optString("type") != "SONG") continue
                val metadata = section.optJSONArray("metadata") ?: continue
                for (j in 0 until metadata.length()) {
                    val entry = metadata.optJSONObject(j) ?: continue
                    if (entry.optString("title") == "Album") album = entry.optString("text")
                }
            }
        }
        val images = track.optJSONObject("images")
        val cover = images?.optString("coverarthq")?.takeIf { it.isNotEmpty() } ?: images?.optString("coverart").orEmpty()
        val reply = JSONObject()
            .put("match", true)
            .put("title", title)
            .put("artist", track.optString("subtitle"))
            .put("album", album)
            .put("isrc", track.optString("isrc"))
            .put("cover", cover)
        if (cover.startsWith("https://")) smallCover(cover)?.let { reply.put("coverJpeg", it) }
        return reply
    }

    /** The cover as a small base64 JPEG for the watch, or null. */
    private fun smallCover(address: String): String? = runCatching {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        val bytes = try {
            connection.inputStream.use { readLimited(it, MAX_COVER_BYTES) }
        } finally {
            connection.disconnect()
        }
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
        val small = Bitmap.createScaledBitmap(full, COVER_PX, COVER_PX, true)
        try {
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 80, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (small !== full) small.recycle()
            full.recycle()
        }
    }.getOrNull()
}
