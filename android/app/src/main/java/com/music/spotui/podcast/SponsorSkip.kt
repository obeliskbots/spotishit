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

package com.music.spotui.podcast

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.music.spotui.di.SongPlayer
import com.music.spotui.replay.PlaybackObserver
import com.music.spotui.stream.Lang
import com.music.spotui.threads.Workers
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Skips sponsor reads and the other chosen kinds of segment in podcast episodes, using the
 * community-maintained SponsorBlock list ([SponsorSegments]), and the advertisements a podcast
 * host added to the episode file ([InsertedAds]).
 *
 * While an episode plays, its segments are looked up once in the background; playback never waits
 * for the lookup. When the position enters a segment it is skipped once and the notice pill offers
 * Undo, which returns to where the skip started. Segments are used only when the recording they
 * were marked on has the same length as the audio that plays (within
 * [SponsorSegments.DURATION_TOLERANCE_MS]); for audio from the show's public feed the marked length
 * must be known. Answers are kept on this device (`spotishit_sponsor_segments`) so an episode is
 * not asked for again on every play. Settings are stored in `spotishit_sponsor_skip`.
 *
 * Adapted from Revera's `podcast/SponsorSkip.kt` and `SponsorBlockPref.kt` (caruno-git/Revera,
 * GPL-3.0).
 */
object SponsorSkip {
    private const val TAG = "SpotishitSponsor"
    private const val HOST = "sponsor.ajay.app"
    private const val PREFS = "spotishit_sponsor_skip"
    private const val CACHE_PREFS = "spotishit_sponsor_segments"
    private const val KEY_ON = "on"

    /** Between checks while a segment is near. */
    private const val CHECK_MS = 500L

    /** Between checks while nothing is to be skipped soon. */
    private const val IDLE_MS = 3_000L

    /** A stored answer that listed segments is used for this long. */
    private const val FOUND_TTL_MS = 3L * 24 * 60 * 60 * 1000

    /** A stored answer without segments is asked again after this long (segments are added later). */
    private const val EMPTY_TTL_MS = 12L * 60 * 60 * 1000

    /** A failed lookup is tried again after this long. */
    private const val RETRY_MS = 60_000L

    /** Stored answers kept on the device. */
    private const val CACHE_LIMIT = 300

    /** Display time of the notice with Undo. */
    private const val NOTICE_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private val io = Workers.single("SpotishitSponsor")
    private val memory = ConcurrentHashMap<String, List<SponsorSegments.Segment>>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val pending = ConcurrentHashMap.newKeySet<String>()

    private var appContext: Context? = null
    private var ticking = false
    private var trackerKey = ""
    private var tracker: SponsorSkipTracker? = null

    private val client: OkHttpClient by lazy {
        com.music.spotui.net.SharedHttp.base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    // ---- settings -------------------------------------------------------------------------

    /** The setting key of each category choice; intro and outro share one choice. */
    private val CATEGORY_KEYS = linkedMapOf(
        SponsorSegments.SPONSOR to "sponsor",
        SponsorSegments.SELF_PROMO to "selfpromo",
        SponsorSegments.INTRO to "intro_outro",
        SponsorSegments.INTERACTION to "interaction",
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether sponsor segments are skipped. On by default. */
    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        if (on) track(context)
    }

    /**
     * Whether segments of [category] are skipped. Sponsor reads are on by default, the other
     * kinds off. [SponsorSegments.OUTRO] follows the intro choice.
     */
    @JvmStatic
    fun categoryOn(context: Context, category: String): Boolean {
        val key = CATEGORY_KEYS[if (category == SponsorSegments.OUTRO) SponsorSegments.INTRO else category] ?: return false
        return prefs(context).getBoolean(key, category == SponsorSegments.SPONSOR)
    }

    @JvmStatic
    fun setCategoryOn(context: Context, category: String, on: Boolean) {
        val key = CATEGORY_KEYS[if (category == SponsorSegments.OUTRO) SponsorSegments.INTRO else category] ?: return
        prefs(context).edit().putBoolean(key, on).apply()
    }

    /** The categories chosen in Settings, as the server names them. */
    fun categories(context: Context): Set<String> = buildSet {
        if (categoryOn(context, SponsorSegments.SPONSOR)) add(SponsorSegments.SPONSOR)
        if (categoryOn(context, SponsorSegments.SELF_PROMO)) add(SponsorSegments.SELF_PROMO)
        if (categoryOn(context, SponsorSegments.INTRO)) {
            add(SponsorSegments.INTRO)
            add(SponsorSegments.OUTRO)
        }
        if (categoryOn(context, SponsorSegments.INTERACTION)) add(SponsorSegments.INTERACTION)
    }

    // ---- playback -------------------------------------------------------------------------

    /**
     * Starts watching the episode that plays. Called when an episode starts; runs on the main
     * thread and stops by itself once something other than an episode plays, or nothing does.
     */
    @JvmStatic
    fun track(context: Context) {
        appContext = context.applicationContext
        playbackChanged()
    }

    /** Goes on watching when playback of an episode starts again after a pause. Any thread. */
    fun playbackChanged() {
        if (appContext == null) return
        main.post {
            if (ticking) return@post
            ticking = true
            main.post(tick)
        }
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            val context = appContext
            val query = SongPlayer.currentRequest
            if (context == null || !query.startsWith("episode:")) {
                ticking = false
                tracker = null
                trackerKey = ""
                return
            }
            val wait = runCatching { check(context, query.removePrefix("episode:").substringBefore('?')) }
                .getOrElse {
                    Log.w(TAG, "check failed: ${it.message}")
                    IDLE_MS
                }
            // A paused episode stays where it is; playbackChanged goes on with it.
            if (PlaybackObserver.playingOrAsked()) main.postDelayed(this, wait) else ticking = false
        }
    }

    /** One check on the main thread; returns how long to wait before the next one. */
    private fun check(context: Context, episodeId: String): Long {
        // While another device plays, the player's position is that device's.
        if (episodeId.isBlank() || com.music.spotui.connect.RemoteFollow.active) return IDLE_MS
        val duration = SongPlayer.getDuration()
        InsertedAds.observe(episodeId, duration, SongPlayer.getCurrentPosition())
        var segments: List<SponsorSegments.Segment>? = null
        if (enabled(context)) {
            segments = memory[episodeId] ?: stored(context, episodeId)?.also { memory[episodeId] = it }
            if (segments == null) lookUp(context, episodeId)
        }
        val inserted = InsertedAds.segments(context, episodeId)
        if (segments == null && inserted.isEmpty()) return IDLE_MS
        val categories = categories(context)
        val fromFeed = if (SongPlayer.currentSource == "Downloaded") {
            com.music.spotui.downloads.DownloadSources.get(context, SongPlayer.currentRequest)?.providerId == EpisodeDownloads.FEED_SOURCE
        } else {
            Podcasts.audioFromFeed(episodeId)
        }
        val key = "$episodeId|$duration|${categories.sorted()}|$fromFeed|${segments?.size}|${InsertedAds.version}"
        if (key != trackerKey) {
            val usable = segments?.let { SponsorSegments.usable(it, duration, categories, requireLength = fromFeed) }.orEmpty()
            // Within one episode, parts already skipped or played after Undo stay handled when the
            // list changes (inserted advertisements are found while the episode plays).
            val handled = tracker?.takeIf { trackerKey.substringBefore('|') == episodeId }?.handled().orEmpty()
            tracker = SponsorSkipTracker(SponsorSegments.combine(usable, inserted, duration), handled)
            trackerKey = key
        }
        val t = tracker ?: return IDLE_MS
        if (t.segments.isEmpty() || !SongPlayer.isPlaying()) return IDLE_MS
        val position = SongPlayer.getCurrentPosition()
        val segment = t.due(position)
        if (segment != null) {
            val target = SponsorSkipTracker.target(segment, duration)
            if (target > position && SongPlayer.seekTo(target)) {
                Log.i(TAG, "skipped ${segment.category} ${position / 1000} s to ${target / 1000} s in $episodeId")
                notice(context, episodeId, segment, position)
            }
            return CHECK_MS
        }
        val next = t.untilNext(position) ?: return IDLE_MS
        return next.coerceIn(CHECK_MS, IDLE_MS)
    }

    private fun notice(context: Context, episodeId: String, segment: SponsorSegments.Segment, from: Long) {
        val what = when (segment.category) {
            InsertedAds.CATEGORY -> Lang.t("Skipped an inserted ad")
            SponsorSegments.SELF_PROMO -> Lang.t("Skipped self-promotion")
            SponsorSegments.INTRO -> Lang.t("Skipped the intro")
            SponsorSegments.OUTRO -> Lang.t("Skipped the outro")
            SponsorSegments.INTERACTION -> Lang.t("Skipped a call to subscribe")
            else -> Lang.t("Skipped a sponsor read")
        }
        val app = context.applicationContext
        AppNotice.show(what, AppNoticeKind.INFO, NOTICE_MS, Lang.t("Undo"), Runnable {
            SongPlayer.seekTo(from)
            if (segment.category == InsertedAds.CATEGORY) InsertedAds.undone(app, episodeId, segment)
        })
    }

    // ---- lookup ---------------------------------------------------------------------------

    private fun lookUp(context: Context, episodeId: String) {
        val failed = failedAt[episodeId]
        if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) return
        if (dataSaver(context)) return
        if (!pending.add(episodeId)) return
        io.execute {
            try {
                val found = runCatching { fetch(episodeId) }
                    .onFailure { Log.w(TAG, "lookup failed: ${it.message}") }
                    .getOrNull()
                if (found == null) {
                    failedAt[episodeId] = System.currentTimeMillis()
                } else {
                    failedAt.remove(episodeId)
                    memory[episodeId] = found
                    store(context, episodeId, found)
                    if (found.isNotEmpty()) Log.i(TAG, "${found.size} segment(s) listed for $episodeId")
                }
            } finally {
                pending.remove(episodeId)
            }
        }
    }

    /** One hash-prefix request: the segments of [episodeId] (empty: none), or null when it failed. */
    private fun fetch(episodeId: String): List<SponsorSegments.Segment>? {
        val categories = SponsorSegments.ALL_CATEGORIES.joinToString(",", "[", "]") { "\"$it\"" }
        val url = HttpUrl.Builder().scheme("https").host(HOST)
            .addPathSegments("api/skipSegments")
            .addPathSegment(SponsorSegments.hashPrefix(episodeId))
            .addQueryParameter("service", "Spotify")
            .addQueryParameter("categories", categories)
            .addQueryParameter("actionTypes", "[\"skip\"]")
            .build()
        val request = Request.Builder().url(url).header("X-CLIENT-NAME", "Spotishit").build()
        return client.newCall(request).execute().use { response ->
            when {
                // No segments for any id with that prefix.
                response.code == 404 -> emptyList()
                !response.isSuccessful -> null
                else -> SponsorSegments.parse(response.body.string(), episodeId)
            }
        }
    }

    private fun cache(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)

    /** The stored answer for [episodeId] while it is fresh, or null. */
    private fun stored(context: Context, episodeId: String): List<SponsorSegments.Segment>? {
        val raw = cache(context).getString(episodeId, null) ?: return null
        val at = raw.substringBefore('|').toLongOrNull() ?: return null
        val segments = SponsorSegments.decode(raw.substringAfter('|', ""))
        val ttl = if (segments.isEmpty()) EMPTY_TTL_MS else FOUND_TTL_MS
        return segments.takeIf { System.currentTimeMillis() - at < ttl }
    }

    private fun store(context: Context, episodeId: String, segments: List<SponsorSegments.Segment>) {
        val prefs = cache(context)
        val editor = prefs.edit()
        val all = prefs.all
        if (all.size >= CACHE_LIMIT) {
            // The oldest answers make room.
            all.entries.sortedBy { (it.value as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L }
                .take(all.size - CACHE_LIMIT + 1)
                .forEach { editor.remove(it.key) }
        }
        editor.putString(episodeId, "${System.currentTimeMillis()}|${SponsorSegments.encode(segments)}").apply()
    }

    private fun dataSaver(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        com.music.spotui.net.DataMode.offlineNow() || (cm.isActiveNetworkMetered &&
            (cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED ||
                com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER))
    }.getOrDefault(false)
}
