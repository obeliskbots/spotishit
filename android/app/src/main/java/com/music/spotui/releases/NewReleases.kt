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
package com.music.spotui.releases

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.metrolist.spotify.Spotify
import com.music.spotui.BuildConfig
import com.music.spotui.R
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.Lang
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One release of a followed artist. [date] is the release date as the catalog gives it. */
data class Release(
    val id: String,
    val name: String,
    val type: String,
    val date: String,
    val imageUrl: String,
    val artistId: String,
    val artistName: String,
)

/** A followed artist to check. */
data class FollowedArtist(val id: String, val name: String)

/** What one check found. */
data class ReleaseCheck(val checked: Int, val followed: Int, val found: List<Release>, val error: String? = null)

/**
 * Notifies the listener about new releases from the artists they follow.
 *
 * A background job ([NewReleaseJob], run by the system's job scheduler about every six hours on
 * a network connection) reads the account's What's New feed, which lists the newest releases of
 * every artist the account follows in one request, and announces the ones released in the last
 * [FEED_MAX_AGE_DAYS] days that were not announced before. The very first check announces only
 * releases from today and yesterday and notes the rest, so turning the feature on does not post
 * a backlog. Artists followed only inside Spotishit are not in that feed; a rotating group of
 * them is checked through their discography, where the first check of an artist only records
 * their current releases. Each release is announced once.
 */
object NewReleases {

    private const val TAG = "NewReleases"
    private const val PREFS = "spotishit_releases"
    private const val KEY_ON = "on"
    private const val KEY_BASELINE = "baseline"
    private const val KEY_NOTIFIED = "notified"
    private const val KEY_CURSOR = "cursor"
    private const val KEY_LAST_RUN = "last_run"
    private const val KEY_LAST_FOUND = "last_found"
    private const val KEY_FOLLOWED = "followed_count"
    private const val KEY_FEED_SEEDED = "feed_seeded"

    const val CHANNEL_ID = "spotishit_new_releases"
    private const val JOB_ID = 0x5E1EA5
    private const val GROUP = "spotishit.new_releases"

    /** Artists checked per background run. */
    const val ARTISTS_PER_RUN = 30

    /** How old a release may be and still be announced. */
    const val MAX_AGE_DAYS = 21L

    /** How old a release from the What's New feed may be and still be announced. */
    const val FEED_MAX_AGE_DAYS = 7L

    /** Releases of the What's New feed read per check. */
    private const val FEED_ITEMS = 50

    /** Time between two background checks. */
    private val PERIOD_MS = TimeUnit.HOURS.toMillis(6)

    private const val MAX_IDS_PER_ARTIST = 80
    private const val MAX_NOTIFIED = 400

    private val running = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Receives the result of [checkNow] on the main thread. */
    fun interface CheckDone {
        fun done(result: ReleaseCheck)
    }

    /** Runs [check] over [budget] artists now, for the settings page, and reports the result on the main thread. */
    @JvmStatic
    fun checkNow(context: Context, budget: Int, done: CheckDone) {
        val app = context.applicationContext
        scope.launch {
            val result = runCatching { check(app, budget) }.getOrElse {
                ReleaseCheck(0, 0, emptyList(), Lang.t("Couldn't reach Spotify"))
            }
            withContext(Dispatchers.Main) { done.done(result) }
        }
    }

    /** Whether new-release notifications are on. They are on unless the listener turned them off. */
    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    /** Turns the notifications on or off and schedules or cancels the background check. */
    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        schedule(context)
    }

    /** When the last check ran, in milliseconds since the epoch, or 0. */
    @JvmStatic
    fun lastRun(context: Context): Long = prefs(context).getLong(KEY_LAST_RUN, 0L)

    /** How many releases the last check found. */
    @JvmStatic
    fun lastFound(context: Context): Int = prefs(context).getInt(KEY_LAST_FOUND, 0)

    /** Whether the app may post notifications. */
    @JvmStatic
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * Schedules the check at the start of the app, and looks again on a background thread whenever
     * the account changes, because the check is of use only with one (see [useful]).
     */
    fun start(context: Context) {
        schedule(context)
        HomeCache.addRetireListener(Runnable { lookAgain(context) })
    }

    /** [schedule] on a background thread: after a sign-in, and when the listener leaves the app. */
    fun lookAgain(context: Context) {
        scope.launch { runCatching { schedule(context) } }
    }

    /**
     * Whether a background check can tell the listener anything: the feature is on, an account is
     * signed in and Android shows the notifications. Every check starts the app's process, so none
     * is scheduled without that.
     */
    internal fun useful(context: Context): Boolean =
        enabled(context) && !BuildConfig.IS_TV && SpotifySession.spDc(context).isNotBlank() && canNotify(context)

    /** Schedules the periodic check while it is [useful], and cancels it otherwise. */
    @JvmStatic
    fun schedule(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (!useful(app)) {
            scheduler.cancel(JOB_ID)
            return
        }
        // A job scheduled by an older version keeps its old period until it is scheduled again.
        if (scheduler.getPendingJob(JOB_ID)?.intervalMillis == PERIOD_MS) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, NewReleaseJob::class.java))
            .setPeriodic(PERIOD_MS, TimeUnit.HOURS.toMillis(2))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }.onFailure { Log.w(TAG, "not scheduled: ${it.message}") }
    }

    /**
     * Reads the What's New feed and checks up to [budget] artists followed only in Spotishit,
     * starting where the last check stopped, and posts a notification for each new release. Safe
     * to call from any coroutine; one check runs at a time.
     */
    suspend fun check(context: Context, budget: Int = ARTISTS_PER_RUN): ReleaseCheck = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        running.withLock {
            if (!SpotifyTokenProvider.ensureToken(app)) {
                return@withLock ReleaseCheck(0, 0, emptyList(), Lang.t("Sign in to Spotify"))
            }
            val store = prefs(app)
            val notified = readIds(store.getString(KEY_NOTIFIED, null)).toMutableList()
            val today = LocalDate.now()
            val found = ArrayList<Release>()

            // Every artist the account follows, in one request.
            val feed = Spotify.newReleases(limit = FEED_ITEMS)
                .onFailure { Log.w(TAG, "What's New feed failed: ${it.message}") }
                .getOrNull()?.albums?.items
                ?.map { album ->
                    val lead = album.artists.firstOrNull()
                    Release(
                        id = album.id,
                        name = album.name,
                        type = album.albumType.orEmpty().lowercase(),
                        date = album.releaseDate.orEmpty(),
                        imageUrl = album.images.maxByOrNull { it.width ?: 0 }?.url.orEmpty(),
                        artistId = lead?.id.orEmpty(),
                        artistName = album.artists.joinToString(", ") { it.name },
                    )
                }
            if (feed != null) {
                val seeded = store.getBoolean(KEY_FEED_SEEDED, false)
                val fresh = feedReleases(feed, notified.toSet(), today, firstCheck = !seeded)
                found += fresh
                // Every release seen is noted, so one that was too old or came before the first
                // check is not announced later either.
                notified += out(feed, today).map { it.id }.filter { it.isNotBlank() && it !in notified }
                store.edit().putBoolean(KEY_FEED_SEEDED, true).apply()
            }

            // Artists followed in Spotishit and not on the account are not in the feed.
            val local = localArtists(app, feed.orEmpty())
            val baseline = readBaseline(store.getString(KEY_BASELINE, null))
            val start = store.getInt(KEY_CURSOR, 0).coerceAtLeast(0)
            val batch = rotation(local, start, budget)
            var checked = 0
            if (batch.isNotEmpty()) SpotifyTokenProvider.ensurePublicCatalogToken(app)
            for (artist in batch) {
                val releases = Spotify.artistDiscography(artist.id, maxItems = 20, pageSize = 20)
                    .getOrNull()
                    ?.map { album ->
                        Release(
                            id = album.id,
                            name = album.name,
                            type = album.albumType.orEmpty().lowercase(),
                            date = album.releaseDate.orEmpty(),
                            imageUrl = album.images.maxByOrNull { it.width ?: 0 }?.url.orEmpty(),
                            artistId = artist.id,
                            artistName = artist.name,
                        )
                    }
                    ?: continue
                checked++
                val known = baseline[artist.id]
                val fresh = newReleases(known, releases, today).filter { it.id !in notified }
                found += fresh
                baseline[artist.id] = (out(releases, today).map { it.id } + known.orEmpty()).distinct().take(MAX_IDS_PER_ARTIST).toSet()
                notified += fresh.map { it.id }
            }
            if (feed == null && batch.isEmpty()) {
                return@withLock ReleaseCheck(0, 0, emptyList(), Lang.t("Couldn't reach Spotify"))
            }
            val announced = found.distinctBy { it.id }
            store.edit()
                .putString(KEY_BASELINE, writeBaseline(baseline.filterKeys { id -> local.any { it.id == id } }))
                .putString(KEY_NOTIFIED, JSONArray(notified.distinct().takeLast(MAX_NOTIFIED)).toString())
                .putInt(KEY_CURSOR, if (local.isEmpty()) 0 else (start + batch.size) % local.size)
                .putLong(KEY_LAST_RUN, System.currentTimeMillis())
                .putInt(KEY_LAST_FOUND, announced.size)
                .putInt(KEY_FOLLOWED, local.size)
                .apply()
            if (announced.isNotEmpty() && enabled(app)) notify(app, announced)
            Log.i(TAG, "feed=${feed?.size ?: "failed"} local=$checked of ${local.size}, ${announced.size} new")
            ReleaseCheck(checked + (feed?.size ?: 0), local.size, announced)
        }
    }

    /**
     * The releases of the What's New feed to announce: those not in [notified] that came out
     * within [FEED_MAX_AGE_DAYS] days of [today], or on the [firstCheck] only those from today
     * and yesterday. Releases dated in the future, or with only a year or month, are left out.
     */
    internal fun feedReleases(feed: List<Release>, notified: Set<String>, today: LocalDate, firstCheck: Boolean): List<Release> {
        val maxAge = if (firstCheck) 1L else FEED_MAX_AGE_DAYS
        return feed.filter { release ->
            if (release.id.isBlank() || release.id in notified) return@filter false
            val date = parseDate(release.date.take(10)) ?: return@filter false
            !date.isAfter(today) && !date.isBefore(today.minusDays(maxAge))
        }
    }

    /** Artists followed inside Spotishit whose releases are not already in the [feed]. */
    private fun localArtists(context: Context, feed: List<Release>): List<FollowedArtist> {
        val inFeed = feed.map { it.artistId }.toSet()
        val owner = com.music.spotui.data.api.HomeCache.scope(context).owner
        return context.getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE).all
            .mapNotNull { (id, name) -> if (id.isBlank() || id in inFeed || com.music.spotui.data.preferences.followedByOther(context, id, owner)) null else FollowedArtist(id, name?.toString().orEmpty()) }
            .sortedBy { it.id }
    }

    @SuppressLint("MissingPermission")
    private fun notify(context: Context, found: List<Release>) {
        if (!canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, Lang.t("New releases"), NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = Lang.t("New music from artists you follow")
            manager.createNotificationChannel(channel)
        }
        val compat = NotificationManagerCompat.from(context)
        for (release in found.take(8)) {
            val open = Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/album/${release.id}"))
                .setClassName(context, "com.music.spotui.stream.LinkActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(
                context,
                release.id.hashCode(),
                open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_release)
                .setContentTitle(title(release))
                .setContentText(release.name)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setGroup(GROUP)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            cover(context, release.imageUrl)?.let { builder.setLargeIcon(it) }
            runCatching { compat.notify(release.id.hashCode(), builder.build()) }
        }
        if (found.size > 1) {
            val summary = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_new_release)
                .setContentTitle(Lang.t("New releases"))
                .setContentText(found.joinToString(", ") { it.artistName }.take(120))
                .setGroup(GROUP)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .build()
            runCatching { compat.notify(GROUP.hashCode(), summary) }
        }
    }

    /** The notification title for [release], by its kind. */
    internal fun title(release: Release): String {
        val template = when (release.type) {
            "single" -> Lang.t("New single from {}")
            "ep" -> Lang.t("New EP from {}")
            "compilation" -> Lang.t("New compilation from {}")
            else -> Lang.t("New album from {}")
        }
        return template.replace("{}", release.artistName)
    }

    private fun cover(context: Context, url: String): Bitmap? {
        if (!url.startsWith("http")) return null
        return runCatching {
            val target = com.bumptech.glide.Glide.with(context).asBitmap().load(url).submit(256, 256)
            try { target.get(15, TimeUnit.SECONDS).copy(android.graphics.Bitmap.Config.ARGB_8888, false) }
            finally { com.bumptech.glide.Glide.with(context).clear(target) }
        }.getOrNull()
    }

    /**
     * The releases in [releases] to announce: none on an artist's first check ([known] is null),
     * otherwise those not in [known] that came out within [MAX_AGE_DAYS] of [today] and are not
     * dated in the future.
     */
    internal fun newReleases(known: Set<String>?, releases: List<Release>, today: LocalDate): List<Release> {
        if (known == null) return emptyList()
        return releases.filter { release ->
            if (release.id.isBlank() || release.id in known) return@filter false
            val date = parseDate(release.date) ?: return@filter false
            !date.isAfter(today) && !date.isBefore(today.minusDays(MAX_AGE_DAYS))
        }
    }

    /**
     * [releases] without those dated after [today]. In America a release appears at midnight in
     * New York, which further west is still the evening before; it is announced once its day has
     * come, so it does not count as seen until then.
     */
    internal fun out(releases: List<Release>, today: LocalDate): List<Release> =
        releases.filterNot { parseDate(it.date.take(10))?.isAfter(today) == true }

    /** A full date, or null for a year-only or month-only date, which cannot be placed in the window. */
    internal fun parseDate(value: String): LocalDate? =
        if (value.length == 10) runCatching { LocalDate.parse(value) }.getOrNull() else null

    /** [size] artists starting at [start], wrapping around the list. */
    internal fun rotation(artists: List<FollowedArtist>, start: Int, size: Int): List<FollowedArtist> {
        if (artists.isEmpty() || size <= 0) return emptyList()
        val count = minOf(size, artists.size)
        return (0 until count).map { artists[(start + it) % artists.size] }
    }

    internal fun readBaseline(raw: String?): MutableMap<String, Set<String>> {
        val out = HashMap<String, Set<String>>()
        val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return out
        for (key in json.keys()) out[key] = readIds(json.optJSONArray(key)?.toString())
        return out
    }

    internal fun writeBaseline(map: Map<String, Set<String>>): String {
        val json = JSONObject()
        for ((key, ids) in map) json.put(key, JSONArray(ids.toList()))
        return json.toString()
    }

    private fun readIds(raw: String?): Set<String> {
        val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptySet()
        return (0 until array.length()).mapNotNullTo(LinkedHashSet()) { array.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
