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

package com.music.spotui.extensions

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.BuildConfig
import com.music.spotui.threads.Workers
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Install counts for the extension store's Top charts, and the device's contribution to them.
 *
 * The site that publishes the extension catalog counts, for each extension, how many Spotishit
 * installations listed it as installed in the last 30 days ([CHARTS_URL]). The store orders Top
 * charts by these counts and falls back to the figures in the catalog while none are known.
 *
 * To be counted, the app sends the ids of the extensions installed on the device to
 * [INVENTORY_URL] with a random installation id that is made on the device and used for nothing
 * else, and the app version. Nothing else is sent: no account, song or device details. The report
 * goes at most once a day, or a minute after the installed list changes, and the
 * listener can turn it off in the store's settings ("Count my extensions in Top charts"); the
 * charts are still shown then.
 */
object ExtensionCharts {
    private const val TAG = "SpotishitCharts"

    /** Install counts of the last 30 days, sorted by count. */
    const val CHARTS_URL = "https://obeliskbots.us/spotishit/api/extensions/charts"

    /** Where the installed list of this installation is reported. */
    const val INVENTORY_URL = "https://obeliskbots.us/spotishit/api/extensions/inventory"

    private const val PREFS = "spotishit_extension_charts"
    private const val KEY_INSTANCE = "instance"
    private const val KEY_SHARE = "share"
    private const val KEY_COUNTS = "counts"
    private const val KEY_FETCHED_AT = "fetched_at"
    private const val KEY_REPORTED_AT = "reported_at"
    private const val KEY_REPORTED_SET = "reported_set"

    /** The charts are fetched again after this time. */
    private const val CHARTS_MAX_AGE_MS = 10L * 60_000L

    /** An unchanged installed list is reported again after this time. */
    private const val REPORT_INTERVAL_MS = 24L * 60L * 60_000L

    /** A changed installed list is reported this long after the last change. */
    private const val REPORT_DELAY_MS = 60_000L

    /** The service accepts at most this many ids per report. */
    const val MAX_IDS = 200

    private val ID_PATTERN = Regex("^[A-Za-z0-9._-]{1,128}$")
    private val worker = Workers.single("extension-charts")
    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var counts: Map<String, Long>? = null
    @Volatile private var pendingIds: List<String>? = null
    private val pendingReport = Runnable { sendPending() }
    @Volatile private var appContext: Context? = null

    private val mutableRevision = MutableStateFlow(0)

    /** Changes whenever new counts arrive, so the store can order its lists again. */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    private fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The count of installations of [id] in Top charts, or [fallback] while the charts are unknown. */
    fun installs(context: Context, id: String, fallback: Long): Long = loaded(context)[id] ?: fallback

    /** Whether this installation's extensions are counted in Top charts. */
    fun sharing(context: Context): Boolean = prefs(context).getBoolean(KEY_SHARE, true)

    /** Turns the report of this installation's extensions on or off. */
    fun setSharing(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHARE, on).apply()
        if (!on) main.removeCallbacks(pendingReport)
    }

    private fun loaded(context: Context): Map<String, Long> {
        counts?.let { return it }
        val stored = prefs(context).getString(KEY_COUNTS, null)
        val parsed = stored?.let { runCatching { parseCharts(it) }.getOrNull() }.orEmpty()
        counts = parsed
        return parsed
    }

    /**
     * Fetches the charts when the stored copy is older than [CHARTS_MAX_AGE_MS] (or at once with
     * [force]) and calls [onUpdated] on the main thread when new counts arrived.
     */
    fun refresh(context: Context, force: Boolean = false, onUpdated: () -> Unit = {}) {
        val app = context.applicationContext
        appContext = app
        val fetchedAt = prefs(app).getLong(KEY_FETCHED_AT, 0L)
        if (!force && System.currentTimeMillis() - fetchedAt in 0 until CHARTS_MAX_AGE_MS) return
        worker.execute {
            val text = runCatching { request("GET", CHARTS_URL, null) }
                .onFailure { Log.i(TAG, "charts not fetched: ${it.message}") }
                .getOrNull()?.takeIf { it.first in 200..299 }?.second ?: return@execute
            val parsed = runCatching { parseCharts(text) }.getOrNull() ?: return@execute
            prefs(app).edit()
                .putString(KEY_COUNTS, text)
                .putLong(KEY_FETCHED_AT, System.currentTimeMillis())
                .apply()
            counts = parsed
            mutableRevision.value++
            main.post(onUpdated)
        }
    }

    /**
     * Notes the extensions installed on the device. A changed list is reported a minute later (so
     * several changes in a row make one report); an unchanged one once a day.
     */
    fun noteInstalled(context: Context, ids: Collection<String>) {
        val app = context.applicationContext
        appContext = app
        if (!sharing(app)) return
        val clean = cleanIds(ids)
        val prefs = prefs(app)
        val changed = prefs.getString(KEY_REPORTED_SET, null) != clean.joinToString(",")
        val due = System.currentTimeMillis() - prefs.getLong(KEY_REPORTED_AT, 0L) !in 0 until REPORT_INTERVAL_MS
        if (!changed && !due) return
        pendingIds = clean
        main.removeCallbacks(pendingReport)
        main.postDelayed(pendingReport, if (changed) REPORT_DELAY_MS else 5_000L)
    }

    private fun sendPending() {
        val app = appContext ?: return
        val ids = pendingIds ?: return
        pendingIds = null
        if (!sharing(app)) return
        worker.execute {
            val body = inventoryBody(instanceId(app), "spotishit-" + BuildConfig.VERSION_NAME, ids)
            val code = runCatching { request("POST", INVENTORY_URL, body).first }
                .onFailure { Log.i(TAG, "installed list not reported: ${it.message}") }
                .getOrNull() ?: return@execute
            // 204: counted. 429: this installation was counted a few minutes ago. Either way the
            // list is not sent again until it changes or a day has passed.
            if (code in 200..299 || code == 429) {
                prefs(app).edit()
                    .putLong(KEY_REPORTED_AT, System.currentTimeMillis())
                    .putString(KEY_REPORTED_SET, ids.joinToString(","))
                    .apply()
            }
            Log.i(TAG, "installed list of ${ids.size} extensions reported: HTTP $code")
        }
    }

    /** The random id of this installation, made on first use. */
    private fun instanceId(context: Context): String {
        val prefs = prefs(context)
        prefs.getString(KEY_INSTANCE, null)?.takeIf { it.matches(Regex("^[0-9a-f]{32}$")) }?.let { return it }
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val made = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_INSTANCE, made).apply()
        return made
    }

    /** The ids the service accepts, without repeats, sorted, at most [MAX_IDS]. */
    internal fun cleanIds(ids: Collection<String>): List<String> =
        ids.map { it.trim() }.filter { ID_PATTERN.matches(it) }.distinct().sorted().take(MAX_IDS)

    /** The JSON body of an inventory report. */
    internal fun inventoryBody(instance: String, app: String, ids: List<String>): String =
        JSONObject()
            .put("instance", instance)
            .put("app", app.take(32))
            .put("installed", JSONArray(ids))
            .toString()

    /** Reads the charts document: `{"extensions": [{"id", "installs", "new7d"}, ...]}`. */
    internal fun parseCharts(text: String): Map<String, Long> {
        val list = JSONObject(text).optJSONArray("extensions") ?: return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty() || !item.has("installs")) continue
            out[id] = item.optLong("installs", 0L).coerceAtLeast(0L)
        }
        return out
    }

    /** Sends one HTTPS request and returns the status code and body (at most 256 KB). */
    @Throws(IOException::class)
    private fun request(method: String, url: String, body: String?): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Spotishit-ExtensionStore")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > 256 * 1024) throw IOException("charts response too large")
                    out.write(buffer, 0, n)
                }
                out.toString("UTF-8")
            }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}
