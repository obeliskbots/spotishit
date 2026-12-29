/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The request and the way the answer is kept follow BitChord
 * (app/src/main/java/com/music/bitchord/ui/replay/year/BestParts.kt and
 * shared/.../data/innertube/Innertube.kt, commit 06b6585), GPL-3.0, by Kushagra Singh and
 * contributors. See NOTICE.md.
 */

package com.music.spotui.bestpart

import android.content.Context
import android.util.Log
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.YouTubeClient
import com.music.spotui.net.SharedHttp
import com.music.spotui.replay.ui.year.BestPart
import com.music.spotui.replay.ui.year.Heatmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * YouTube's "Most replayed" curve for a video ([Heatmap]), read from the watch page data that
 * youtube.com's `next` endpoint returns for the video.
 *
 * Curves are kept on the phone: a curve for 30 days, "this video has none" for 7 days, since a
 * new upload gets enough views for one soon. A failed request is not kept: offline or a timeout
 * says nothing about the video.
 */
internal object YouTubeHeat {
    private const val TAG = "SpotishitBestPart"
    private const val ORIGIN = "https://www.youtube.com"
    private const val FILE_NAME = "best-part-heat.json"
    private const val MAX_KEPT = 500
    private const val MONTH_MS = 30L * 24 * 3600 * 1000
    private const val WEEK_MS = 7L * 24 * 3600 * 1000

    private class Stored(val segmentMs: Long, val intensity: List<Float>, val at: Long) {
        fun heatmap(): Heatmap? = if (segmentMs > 0 && intensity.isNotEmpty()) Heatmap(segmentMs, intensity) else null
    }

    private val client by lazy {
        SharedHttp.base.newBuilder()
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private var file: File? = null
    private val stored = ConcurrentHashMap<String, Stored>()

    /**
     * The curve of [videoId], or null when the video has none or the request failed. A stored
     * answer younger than its keep time is used without asking; a stale one stands in when the
     * network does not answer.
     */
    suspend fun curve(context: Context, videoId: String): Heatmap? {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        stored[videoId]?.let { kept ->
            val heat = kept.heatmap()
            if (now - kept.at in 0 until (if (heat != null) MONTH_MS else WEEK_MS)) return heat
        }
        val answer = try {
            withContext(Dispatchers.IO) { fetch(videoId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "No replay curve answer for $videoId: ${e.javaClass.simpleName}")
            null
        } ?: return stored[videoId]?.heatmap()
        val heat = runCatching { BestPart.parseHeatmap(answer) }.getOrNull()
        stored[videoId] = Stored(heat?.segmentMs ?: 0L, heat?.intensity.orEmpty(), now)
        trimStored()
        save()
        return heat
    }

    /** Asks youtube.com for the watch data of [videoId], as its own web client does. */
    private fun fetch(videoId: String): JsonObject? {
        val web = YouTubeClient.WEB
        val locale = YouTube.locale
        val body = JSONObject().apply {
            put("context", JSONObject().put("client", JSONObject().apply {
                put("clientName", web.clientName)
                put("clientVersion", web.clientVersion)
                put("hl", locale.hl)
                put("gl", locale.gl)
            }))
            put("videoId", videoId)
        }.toString()
        val request = Request.Builder()
            .url("$ORIGIN/youtubei/v1/next?prettyPrint=false")
            .post(body.toRequestBody("application/json".toMediaType()))
            .header("User-Agent", web.userAgent)
            .header("Origin", ORIGIN)
            .header("Referer", "$ORIGIN/")
            .header("X-YouTube-Client-Name", web.clientId)
            .header("X-YouTube-Client-Version", web.clientVersion)
            .header("Accept-Language", "${locale.hl},${locale.gl};q=0.9,en;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.d(TAG, "Replay curve request for $videoId answered ${response.code}")
                return null
            }
            val text = response.body?.string() ?: return null
            return json.parseToJsonElement(text) as? JsonObject
        }
    }

    // ── Disk ────────────────────────────────────────────────────────────────

    private suspend fun ensureLoaded(context: Context) = lock.withLock {
        if (file != null) return@withLock
        val target = File(context.applicationContext.filesDir, FILE_NAME)
        file = target
        withContext(Dispatchers.IO) {
            if (!target.isFile) return@withContext
            runCatching {
                val root = JSONObject(target.readText())
                for (key in root.keys()) {
                    val entry = root.optJSONObject(key) ?: continue
                    val values = entry.optJSONArray("heat") ?: JSONArray()
                    val intensity = List(values.length()) { values.optDouble(it, 0.0).toFloat() }
                    stored[key] = Stored(entry.optLong("segment"), intensity, entry.optLong("at"))
                }
            }.onFailure {
                Log.w(TAG, "Discarding unreadable replay curve file", it)
                target.delete()
            }
        }
    }

    /** Keeps the in-memory map as small as the file, removing the oldest entries. */
    private fun trimStored() {
        while (stored.size > MAX_KEPT) {
            val oldest = stored.entries.minByOrNull { it.value.at } ?: break
            if (!stored.remove(oldest.key, oldest.value)) break
        }
    }

    private suspend fun save() = lock.withLock {
        val target = file ?: return@withLock
        withContext(Dispatchers.IO) {
            runCatching {
                val root = JSONObject()
                stored.entries.sortedByDescending { it.value.at }.take(MAX_KEPT).forEach { (key, kept) ->
                    root.put(key, JSONObject().apply {
                        put("segment", kept.segmentMs)
                        put("heat", JSONArray().also { array -> kept.intensity.forEach { array.put(it.toDouble()) } })
                        put("at", kept.at)
                    })
                }
                val temp = File(target.parentFile, "$FILE_NAME.tmp")
                temp.writeText(root.toString())
                if (!temp.renameTo(target)) {
                    target.delete()
                    temp.renameTo(target)
                }
            }.onFailure { Log.w(TAG, "Could not write replay curve file", it) }
        }
    }
}
