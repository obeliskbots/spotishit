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
package com.music.spotui.cache

import android.content.Context
import android.util.Log
import com.music.spotui.accounts.SpotifyAccountPool
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.api.Api
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.di.SongPlayer
import com.music.spotui.orpheon.OrpheonProvider
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.media.HeaderInjectingHttpDataSourceFactory
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DirectPrefetch
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.TrackIdentityCheck
import com.music.spotui.update.NetworkNotice
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking

/**
 * Downloads songs into the playback cache before they are played, so they start at once.
 *
 * Work is ranked by how soon a song is likely to be played:
 *
 * | Priority      | Trigger                                   | What is cached                  |
 * |---------------|-------------------------------------------|---------------------------------|
 * | [Tier.NEXT]   | the next song in the queue                | the whole song                  |
 * | [Tier.VISIBLE]| songs on screen in a list or in Search    | the intro                       |
 * | [Tier.QUEUE]  | the following four queue songs            | the intro by default            |
 * | [Tier.CONTEXT]| an open playlist, album or page           | intros across familiar playlists |
 * | [Tier.PREDICT]| app start: songs predicted from history   | the intro                       |
 * | [Tier.DEEP]   | Wi-Fi: most played songs                  | the whole song                  |
 *
 * Screen and playlist work fetches up to [PLAYLIST_INTRO_BYTES] per song. [BackgroundBudget] limits
 * speculative tiers: screen and page work stops while the screen is off, in Data Saver or on
 * low battery, and covers fewer rows in Battery Saver. Predictions need an unmetered network
 * and the screen on, and on phones with little memory or few cores also a charger. Whole
 * favourites need an unmetered network and a charger. Newer screen offers
 * replace older ones that have not started. Two workers run at most, only one of them on a whole
 * song, and both pause while a tapped song is being prepared.
 *
 * Songs are cached through eligible stream extensions in the user's Playback order.
 * Downloaded songs are skipped.
 *
 * With the spread setting of Spotify accounts on, sources that request a licence per track are
 * used too: Sidify for the queue, the rows on screen and the first rows of an opened page, and
 * Direct through [com.music.spotui.stream.DirectPrefetch] for songs no extension ahead of it can
 * serve. Both draw on the per-account budget of [SpotifyAccountPool]. When an extension fails for
 * a song, the next source in the order is tried.
 *
 * Instant-start copies: when the first source in the order is an in-process extension that has
 * no checked stream for a song yet, the next song, the songs on screen, the queue and the first
 * rows of an opened page also get a short intro from the next external extension ahead of Direct
 * (such as NoteBurner). These run on their own workers, so a slow lookup in the first source does
 * not hold them up. A tap then starts from that copy at once while the first source finishes its
 * lookup (see HostTimeoutConfig.instantFallbackGraceMs).
 */
@OptIn(UnstableApi::class)
object PredictiveCache {

    private const val TAG = "PlaybackCache"
    private const val LOW_END_LIBRARY_BATCH_LIMIT = 80
    private const val PLAYLIST_HEAD_ROWS = 24
    private const val PLAYLIST_DEEP_INTROS = 3
    private const val MAX_PLAYLIST_WARM_ROWS = 64

    /** Work priorities, most urgent first. */
    enum class Tier { NEXT, VISIBLE, QUEUE, CONTEXT, PREDICT, LIBRARY, DEEP }

    private class Job(
        val song: SongsModel,
        val tier: Tier,
        val wholeSong: Boolean,
        val batch: Long,
        val index: Int,
        val visibleGen: Long = 0L,
    ) : Comparable<Job> {
        val key = song.spotifyTrackId to tier

        override fun compareTo(other: Job): Int {
            val byTier = tier.ordinal.compareTo(other.tier.ordinal)
            if (byTier != 0) return byTier
            val byBatch = other.batch.compareTo(batch)
            return if (byBatch != 0) byBatch else index.compareTo(other.index)
        }
    }

    private val batchSeq = AtomicLong(0L)
    private val visibleGeneration = AtomicLong(0L)
    private val clearGeneration = AtomicLong(0L)
    private val pending = ConcurrentHashMap<Pair<String, Tier>, Job>()
    private val running = ConcurrentHashMap<CacheWriter, Job>()
    private val wholeSongRunning = AtomicInteger(0)
    /** Songs being cached now, mapped to whether the whole song is being cached. */
    private val activeTracks = ConcurrentHashMap<String, Boolean>()
    private val executor = ThreadPoolExecutor(
        2, 2, 30L, TimeUnit.SECONDS, PriorityBlockingQueue<Runnable>(),
    ) { r -> Thread(r, "spotishit-predictive-cache").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
        .apply { allowCoreThreadTimeOut(true) }
    private val nextExecutor = ThreadPoolExecutor(
        1, 1, 30L, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>(),
    ) { r -> Thread(r, "spotishit-predictive-next").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 2 } }
        .apply { allowCoreThreadTimeOut(true) }
    private val instantPending = ConcurrentHashMap<Pair<String, Tier>, Job>()
    private val instantExecutor = ThreadPoolExecutor(
        INSTANT_WORKERS, INSTANT_WORKERS, 30L, TimeUnit.SECONDS, PriorityBlockingQueue<Runnable>(),
    ) { r -> Thread(r, "spotishit-predictive-instant").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
        .apply { allowCoreThreadTimeOut(true) }
    private val workerBuffer = ThreadLocal<ByteArray>()
    private val libraryOffsets = ConcurrentHashMap<String, Int>()
    private val timer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "spotishit-predictive-timer").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var lastInteractiveMs = 0L
    @Volatile
    private var currentSpotifyId: String? = null

    private class Task(val job: Job) : Runnable, Comparable<Task> {
        override fun run() = execute(job)
        override fun compareTo(other: Task): Int = job.compareTo(other.job)
    }

    private class InstantTask(val job: Job) : Runnable, Comparable<InstantTask> {
        override fun run() = executeInstant(job)
        override fun compareTo(other: InstantTask): Int = job.compareTo(other.job)
    }

    /** Starts the predictive cache: loads history and schedules the start-up and periodic passes. */
    fun start(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        if (BackgroundBudget.lowEndDevice(app)) {
            executor.corePoolSize = 1
            executor.maximumPoolSize = 1
        }
        PlaybackCache.cache(app)
        timer.schedule({ runCatching { predictPass(startup = true) } }, 8, TimeUnit.SECONDS)
        timer.scheduleWithFixedDelay({ runCatching { predictPass(startup = false) } }, 20, 20, TimeUnit.MINUTES)
    }

    /** Resumes cache coverage from saved playlist snapshots when the app returns. */
    fun onForeground() {
        val context = appContext ?: return
        timer.execute { runCatching { warmLibrary(context) } }
    }

    // ------------------------------------------------------------------------------------
    // Signals from the UI and the player
    // ------------------------------------------------------------------------------------

    /**
     * A playlist, album, artist page or Liked Songs was opened with [songs] in screen order.
     * The visit is recorded and the first songs are cached ahead. On unmetered networks,
     * playlists visited before also get intros prepared beyond the currently visible rows.
     */
    fun onContextOpened(context: Context, contextId: String, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        // A list that loads page by page reports each longer version. The first report is
        // handled at once; later ones within CONTEXT_COALESCE_MS are combined into a single pass
        // over the newest list, so earlier rows are not offered again for every page.
        val now = android.os.SystemClock.elapsedRealtime()
        val last = contextOffers[contextId]
        if (last != null && now - last < CONTEXT_COALESCE_MS) {
            contextTrailing.remove(contextId)?.cancel(false)
            val app = context.applicationContext
            // The delayed pass belongs to the cache state it was scheduled in: when [cancelAll]
            // runs before it, the visit is still recorded but nothing is cached ahead. When the
            // listening history was cleared before it, the visit is not recorded either.
            val generation = clearGeneration.get()
            val history = ListeningSignals.historyEpoch()
            contextTrailing[contextId] = timer.schedule({
                contextTrailing.remove(contextId)
                contextOffers[contextId] = android.os.SystemClock.elapsedRealtime()
                runCatching { handleContextOpened(app, contextId, songs, generation, history) }
            }, CONTEXT_TRAILING_MS, TimeUnit.MILLISECONDS)
            contextOffers[contextId] = now
            return
        }
        if (contextOffers.size > 64) contextOffers.clear()
        contextOffers[contextId] = now
        handleContextOpened(context, contextId, songs)
    }

    private const val CONTEXT_COALESCE_MS = 2_000L
    private const val CONTEXT_TRAILING_MS = 900L
    private val contextOffers = ConcurrentHashMap<String, Long>()
    private val contextTrailing = ConcurrentHashMap<String, java.util.concurrent.ScheduledFuture<*>>()

    private fun handleContextOpened(
        context: Context,
        contextId: String,
        songs: List<SongsModel>,
        observed: Long = clearGeneration.get(),
        history: Long = ListeningSignals.historyEpoch(),
    ) {
        // Scheduled before the listening history was cleared: the visit belongs to the history
        // that was removed, so it is not recorded again.
        if (history != ListeningSignals.historyEpoch()) return
        if (observed != clearGeneration.get()) {
            // Scheduled before the cache was cleared: record the visit only.
            ListeningSignals.initialize(context.applicationContext)
            ListeningSignals.rememberContextOpened(contextId, songs)
            return
        }
        if (com.music.spotui.BuildConfig.IS_TV) com.music.spotui.tvsync.PhoneStreamClient.hint(context, "context", songs.take(30), contextId)
        ListeningSignals.initialize(context.applicationContext)
        // The songs and the visit are recorded together, so the history is trimmed only after
        // the visit counts towards the songs it showed.
        val visited = ListeningSignals.rememberContextOpened(contextId, songs) >= 0.5
        if (!enabled(context)) return
        val conditions = BackgroundBudget.conditions(context)
        if (!BackgroundBudget.allows(conditions, BackgroundBudget.Work.CONTEXT)) return
        val playlist = contextId == "liked" || contextId.startsWith("playlist:")
        val introCount = if (playlist && !com.music.spotui.BuildConfig.IS_TV) {
            playlistIntroCount(conditions, songs.size, visited || contextId == "liked", CacheSettings.songBudgetBytes(context))
        } else {
            BackgroundBudget.visibleRows(conditions, if (ListeningSignals.contextVisits(contextId) >= 2.5) 30 else 8)
        }
        val batch = batchSeq.incrementAndGet()
        val generation = observed
        if (generation != clearGeneration.get()) return
        timer.execute {
            val candidates = songs.asSequence()
                .filter { it.spotifyTrackId.length == 22 && it.url.isNotBlank() }
                .distinctBy { it.spotifyTrackId }
                .toList()
            if (contextId == "liked") PlaybackCache.retainLikedIntros(candidates)
            val count = minOf(introCount, candidates.size)
            if (playlist && !com.music.spotui.BuildConfig.IS_TV) {
                val head = if (conditions.unmetered && !conditions.saving && !conditions.lowEnd) 16 else PLAYLIST_HEAD_ROWS
                queuePlaylistIntros(candidates, count, batch, generation, head)
            } else {
                candidates.take(count).forEachIndexed { index, song ->
                    if (generation != clearGeneration.get()) return@execute
                    enqueue(song, Tier.CONTEXT, wholeSong = false, batch = batch, index = index)
                }
            }
        }
    }

    private fun queuePlaylistIntros(
        songs: List<SongsModel>, count: Int, batch: Long, generation: Long, headRows: Int = PLAYLIST_HEAD_ROWS,
    ) {
        val head = minOf(headRows, count)
        for (index in 0 until head) {
            if (generation != clearGeneration.get()) return
            enqueue(songs[index], Tier.CONTEXT, wholeSong = false, batch = batch, index = index)
        }
        playlistWarmOrder(songs.size).filter { it >= head }.take(count - head).forEachIndexed { index, row ->
            if (generation != clearGeneration.get()) return
            enqueue(songs[row], Tier.LIBRARY, wholeSong = false, batch = batch, index = index)
        }
    }

    /**
     * Where a Liked Songs list came from: the list held in memory (compared by identity and not
     * kept alive by this record) or, when none was held, the stamp of the saved list.
     */
    private class LikedSource(list: List<SongsModel>?, private val stamp: String) {
        private val list = list?.let { java.lang.ref.WeakReference(it) }

        fun sameAs(other: LikedSource): Boolean = stamp == other.stamp && list?.get() === other.list?.get()
    }

    /** The source of the list last given to [PlaybackCache.retainLikedIntros]; used on the timer thread. */
    @Volatile
    private var retainedLiked: LikedSource? = null

    private fun warmLibrary(context: Context) {
        if (!enabled(context) || com.music.spotui.BuildConfig.IS_TV) return
        val api = Api(context)
        val account = api.accountCacheKey()
        if (account.isBlank()) {
            PlaybackCache.retainLikedIntros(emptyList())
            retainedLiked = null
            return
        }
        val conditions = BackgroundBudget.conditions(context)
        val passAllowed = allowsLibraryPass(conditions) && !NetworkNotice.isPoorOrOffline(context)
        // The list in memory is used when present, so the saved copy is not read a second time.
        // When no pass can run and the list is the one the kept intros were last taken from, the
        // saved list is neither read nor parsed: this runs every 20 minutes.
        val inMemory = Api.likedSongs
        val source = LikedSource(inMemory, if (inMemory == null) api.feedCache.likedSongsStamp(account) else "")
        if (!passAllowed && retainedLiked?.sameAs(source) == true) return
        val liked = (inMemory ?: api.feedCache.likedSongs(account)).orEmpty()
        PlaybackCache.retainLikedIntros(liked)
        retainedLiked = source
        if (!passAllowed) return
        val lowEnd = BackgroundBudget.lowEndDevice(context)
        if (lowEnd && pending.size >= LOW_END_LIBRARY_BATCH_LIMIT) return
        val generation = clearGeneration.get()
        val limit = CacheSettings.songBudgetBytes(context)
        val frequentIds = ListeningSignals.frequentPlaylists()
        val lists = frequentIds.map { api.feedCache.playlistSongs(account, it).orEmpty() } + listOf(liked)
        if (!lowEnd) fillLicenceLane(context, liked, lists.dropLast(1).flatten())
        var libraryBudget = if (lowEnd) LOW_END_LIBRARY_BATCH_LIMIT else Int.MAX_VALUE
        for ((index, songs) in lists.withIndex()) {
            if (generation != clearGeneration.get() || api.accountCacheKey() != account || libraryBudget <= 0) return
            val candidates = songs.filter { it.spotifyTrackId.length == 22 && it.url.isNotBlank() }
                .distinctBy { it.spotifyTrackId }
            val count = playlistIntroCount(conditions, candidates.size, familiar = true, cacheLimitBytes = limit)
            if (lowEnd) {
                val listKey = if (index < frequentIds.size) frequentIds[index] else "liked"
                val scheduled = queueLowEndLibrarySlice(
                    listKey = listKey,
                    songs = candidates,
                    count = count,
                    budget = libraryBudget,
                    batch = batchSeq.incrementAndGet(),
                    generation = generation,
                )
                libraryBudget -= scheduled
            } else {
                if (count > PLAYLIST_HEAD_ROWS) {
                    Log.i(TAG, "library intro pass scheduled for ${candidates.size} tracks (target=$count, liked=${index == lists.lastIndex})")
                }
                queuePlaylistIntros(candidates, count, batchSeq.incrementAndGet(), generation)
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Library lane for extensions that request a licence per track
    // ------------------------------------------------------------------------------------

    /** Songs waiting in the library lane, in the order they are prepared. */
    private val laneSongs = java.util.concurrent.LinkedBlockingDeque<SongsModel>()
    private val laneRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private const val LANE_MAX_SONGS = 400

    /**
     * Fills the library lane with Liked Songs, then songs of frequent playlists, for Sidify.
     *
     * The regular library pass never reaches Sidify: it requests a licence for every song, so
     * library rows were left out of its prefetching. With Prefetch across accounts on, this lane
     * prepares whole songs one at a time, each on an account that still has its library
     * allowance ([SpotifyAccountPool.LIBRARY_PER_HOUR], at least
     * [SpotifyAccountPool.LIBRARY_MIN_GAP_MS] apart), and sleeps while none has. Songs that the
     * source ahead of Sidify in the order is known not to carry come first, because a tap on them
     * would otherwise wait for that source to answer.
     */
    private fun fillLicenceLane(context: Context, liked: List<SongsModel>, playlists: List<SongsModel>) {
        if (SpotifyAccountPool.libraryWaitMs(context, SpotifyAccountPool.SIDIFY_ID) < 0L) {
            laneSongs.clear()
            return
        }
        val tier = PluginRoutes.playbackTier(context)
        val rows = PluginRoutes.sourceRows(context, tier).map { it.providerId }
        val sidifyAt = rows.indexOf(SpotifyAccountPool.SIDIFY_ID)
        if (sidifyAt < 0) {
            laneSongs.clear()
            return
        }
        val directAt = rows.indexOf(ProviderDefaults.DIRECT_ID)
        if (directAt in 0 until sidifyAt) {
            laneSongs.clear()
            return
        }
        val ahead = rows.take(sidifyAt).filter { !it.startsWith(OrpheonRuntime.PROVIDER_PREFIX) }
        val host = PluginRoutes.host()
        val songs = (liked + playlists)
            .filter { it.spotifyTrackId.length == 22 && it.url.isNotBlank() }
            .distinctBy { it.spotifyTrackId }
        val (missingAhead, rest) = songs.partition { song ->
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
            ahead.isNotEmpty() && host != null &&
                ahead.all { host.dispatcher.isKnownUnavailable(it, descriptor) }
        }
        val ordered = (missingAhead + rest).take(LANE_MAX_SONGS)
        laneSongs.clear()
        laneSongs.addAll(ordered)
        Log.i(TAG, "library lane: ${ordered.size} songs for Sidify (${missingAhead.size} not carried by the sources ahead)")
        startLane(context)
    }

    private fun startLane(context: Context) {
        if (!laneRunning.compareAndSet(false, true)) return
        Thread({
            try {
                runLane(context)
            } catch (_: InterruptedException) {
            } catch (error: Throwable) {
                Log.i(TAG, "library lane stopped: ${error.javaClass.simpleName} ${error.message}")
            } finally {
                laneRunning.set(false)
            }
        }, "spotishit-library-lane").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    private fun runLane(context: Context) {
        val generation = clearGeneration.get()
        while (true) {
            if (generation != clearGeneration.get() || !enabled(context)) return
            val net = BackgroundBudget.conditions(context)
            if (!allowsLibraryPass(net) || NetworkNotice.isPoorOrOffline(context)) return
            val wait = SpotifyAccountPool.libraryWaitMs(context, SpotifyAccountPool.SIDIFY_ID)
            if (wait < 0L) return
            if (wait > 0L) {
                Thread.sleep(minOf(wait, 30_000L))
                continue
            }
            // Songs the listener is about to hear come first; the lane only uses quiet moments.
            if (pending.keys.any { it.second <= Tier.CONTEXT }) {
                Thread.sleep(5_000L)
                continue
            }
            waitForInteractive()
            val song = laneSongs.pollFirst() ?: return
            if (isDownloaded(context, song) || downloadedPathForQuery(context, song.url) != null) continue
            if (findSpotifyCachedPath(context, song, 32L * 1024L) != null) continue
            if (readyInPlaybackCache(context, song)) continue
            val route = laneRoute(context, song) ?: continue
            warm(context, Job(song, Tier.LIBRARY, wholeSong = true, batch = 0L, index = 0), route, C.LENGTH_UNSET.toLong())
        }
    }

    /**
     * True when the playback cache already holds a copy of [song] that a tap starts from at once:
     * enough of it from an extension ahead of Sidify in the order, or the whole song from Sidify.
     * Such a song needs no licence from the library lane; before this check the lane spent its
     * hourly allowance on the same leading songs again after every library pass.
     */
    private fun readyInPlaybackCache(context: Context, song: SongsModel): Boolean {
        val trackId = song.spotifyTrackId
        if (trackId.length != 22) return false
        val tier = PluginRoutes.playbackTier(context)
        val canonical = "spotify:track:$trackId"
        val keys = runCatching { PlaybackCache.cache(context).keys }.getOrDefault(emptySet())
        if (keys.isEmpty()) return false
        for (row in PluginRoutes.sourceRows(context, tier)) {
            val providerId = row.providerId
            if (providerId == ProviderDefaults.DIRECT_ID || providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) continue
            val sidify = providerId == SpotifyAccountPool.SIDIFY_ID
            val ready = PlaybackCache.cachedExtensionAsset(
                keys = keys,
                keyPrefix = PlaybackCache.extensionKey(providerId, tier, canonical, ""),
                preferredAsset = PlaybackCache.externalAssetKey(providerId, tier, trackId),
            ) { key ->
                if (sidify) PlaybackCache.isFullyCached(context, key)
                else PlaybackCache.hasInstantStart(context, key)
            } != null
            if (ready) return true
            if (sidify) return false
        }
        return false
    }

    /** Sidify's route for [song] in the library lane, or null when another source serves it. */
    private fun laneRoute(context: Context, song: SongsModel): Route.External? {
        if (PluginRoutes.pinFor(context, song) != PluginRoutes.Pin.None) return null
        val tier = PluginRoutes.playbackTier(context)
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        val excluded = PluginRoutes.unplayableExclusions(song) + PluginRoutes.switchedOffFor(context, song)
        val host = PluginRoutes.host() ?: return null
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) return null
            if (row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
                // A lossless copy that is already checked plays first; Sidify is not needed.
                if (OrpheonRuntime.streamProvider(row.providerId)?.hasCachedStream(descriptor) == true) return null
                continue
            }
            if (row.providerId != SpotifyAccountPool.SIDIFY_ID) continue
            if (host.dispatcher.isKnownUnavailable(row.providerId, descriptor)) return null
            if (host.dispatcher.rateLimitRemainingMs(row.providerId) > 0L) return null
            if (!BackgroundBudget.mayStartExternalForPrefetch(context) &&
                !host.bindingManager.isBound(row.providerId)
            ) return null
            return Route.External(row.providerId, tier, descriptor)
        }
        return null
    }

    private fun queueLowEndLibrarySlice(
        listKey: String,
        songs: List<SongsModel>,
        count: Int,
        budget: Int,
        batch: Long,
        generation: Long,
    ): Int {
        if (budget <= 0 || count <= 0 || songs.isEmpty()) return 0
        val head = minOf(PLAYLIST_HEAD_ROWS, count)
        var queued = 0
        for (index in 0 until head) {
            if (generation != clearGeneration.get() || queued >= budget) return queued
            if (enqueue(songs[index], Tier.CONTEXT, wholeSong = false, batch = batch, index = index)) {
                queued++
            }
        }
        val totalTail = (count - head).coerceAtLeast(0)
        if (totalTail == 0 || queued >= budget) return queued
        val startOffset = (libraryOffsets[listKey] ?: 0) % totalTail
        var advanced = 0
        val iter = playlistWarmOrder(songs.size)
            .filter { it >= head }
            .take(totalTail)
            .drop(startOffset)
            .iterator()
        while (iter.hasNext() && queued < budget) {
            if (generation != clearGeneration.get()) return queued
            val row = iter.next()
            advanced++
            if (enqueue(songs[row], Tier.LIBRARY, wholeSong = false, batch = batch, index = startOffset + advanced)) {
                queued++
            }
        }
        libraryOffsets[listKey] = if (totalTail > 0) (startOffset + advanced) % totalTail else 0
        return queued
    }

    internal fun allowsLibraryPass(conditions: BackgroundBudget.Conditions): Boolean =
        conditions.unmetered && !conditions.saving && !conditions.dataSaver &&
            (conditions.screenOn || (conditions.charging && !conditions.lowEnd))

    /** Offers a short run of nearby rows from each section before filling in those sections. */
    internal fun playlistWarmOrder(trackCount: Int): Sequence<Int> = sequence {
        val sections = if (trackCount >= 128) listOf(0, 4, 2, 6, 1, 3, 5, 7) else listOf(0)
        val longest = (trackCount + sections.size - 1) / sections.size
        for (offset in 0 until longest step 8) {
            for (section in sections) {
                val start = trackCount * section / sections.size
                val end = trackCount * (section + 1) / sections.size
                yieldAll((start + offset until minOf(start + offset + 8, end)).asSequence())
            }
        }
    }

    internal fun playlistIntroCount(
        conditions: BackgroundBudget.Conditions,
        trackCount: Int,
        familiar: Boolean,
        cacheLimitBytes: Long,
    ): Int {
        val capacity = cacheLimitBytes / PLAYLIST_INTRO_BYTES
        val maxTracks = if (conditions.unmetered && (familiar || trackCount <= minOf(256L, capacity / 16))) {
            minOf(MAX_PLAYLIST_WARM_ROWS.toLong(), capacity / 8)
        } else {
            8L
        }
        return BackgroundBudget.visibleRows(conditions, minOf(trackCount.toLong(), maxTracks).toInt())
    }

    /** Songs are on screen (a scrolled list or Search results). Their intros are cached first. */
    fun onVisible(context: Context, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        if (com.music.spotui.BuildConfig.IS_TV) com.music.spotui.tvsync.PhoneStreamClient.hint(context, "visible", songs.take(12))
        ListeningSignals.initialize(context.applicationContext)
        ListeningSignals.remember(songs)
        ListeningSignals.noteSeen(songs.mapNotNull { it.spotifyTrackId.takeIf { id -> id.length == 22 } })
        if (!enabled(context)) return
        val conditions = BackgroundBudget.conditions(context)
        if (!BackgroundBudget.allows(conditions, BackgroundBudget.Work.VISIBLE)) return
        val batch = batchSeq.incrementAndGet()
        val generation = visibleGeneration.incrementAndGet()
        songs.take(BackgroundBudget.visibleRows(conditions, 16)).forEachIndexed { index, song ->
            enqueue(song, Tier.VISIBLE, wholeSong = false, batch = batch, index = index, visibleGen = generation)
        }
    }

    /**
     * The queue changed or advanced. The next song is cached whole and nearby tracks get
     * their intros. An unmetered connection allows a longer lookahead.
     */
    fun onQueue(context: Context, queue: List<SongsModel>, currentSongId: Int) {
        if (queue.isEmpty()) return
        val index = queue.indexOfFirst { it.id == currentSongId }
        val conditions = BackgroundBudget.conditions(context)
        val lookahead = queueIntroCount(conditions)
        val upcoming = queue.drop(index + 1).take(lookahead)
        val current = queue.getOrNull(index)
        PlaybackCache.protectTracks(
            listOfNotNull(current?.spotifyTrackId) + upcoming.map { it.spotifyTrackId },
        )
        ListeningSignals.initialize(context.applicationContext)
        ListeningSignals.remember(listOfNotNull(current) + upcoming)
        // On the TV the paired phone prepares the next track with its own sources, and the TV
        // keeps only its first bytes.
        if (com.music.spotui.BuildConfig.IS_TV) {
            com.music.spotui.tvsync.PhoneStreamClient.prepareNext(context, upcoming.firstOrNull())
            com.music.spotui.tvsync.PhoneStreamClient.hint(context, "queue", listOfNotNull(current) + upcoming)
        }
        if (!enabled(context)) return
        val queueAllowed = BackgroundBudget.allows(conditions, BackgroundBudget.Work.QUEUE)
        val cellularFull = !conditions.unmetered && CacheSettings.cellularFullTracks(context)
        val batch = batchSeq.incrementAndGet()
        upcoming.forEachIndexed { offset, song ->
            if (offset == 0) {
                enqueue(song, Tier.NEXT, wholeSong = true, batch = batch, index = 0)
            } else if (queueAllowed) {
                enqueue(song, Tier.QUEUE, wholeSong = cellularFull && offset <= 2, batch = batch, index = offset)
            }
        }
    }

    internal fun queueIntroCount(conditions: BackgroundBudget.Conditions): Int = when {
        !canPrioritizeForegroundCache(conditions) || com.music.spotui.BuildConfig.IS_TV -> 5
        conditions.powerSave -> 7
        else -> 9
    }

    private fun canPrioritizeForegroundCache(conditions: BackgroundBudget.Conditions): Boolean =
        conditions.unmetered && conditions.screenOn && !conditions.lowEnd && !conditions.lowBattery && !conditions.dataSaver

    /** A song started playing. It is recorded and protected; background work yields briefly. */
    fun onPlayStarted(song: SongsModel?) {
        lastInteractiveMs = System.currentTimeMillis()
        val id = song?.spotifyTrackId?.takeIf { it.length == 22 } ?: return
        currentSpotifyId = id
        PlaybackCache.protectTracks(listOf(id), forMs = 3 * 60 * 60_000L)
        ListeningSignals.remember(listOf(song))
        ListeningSignals.notePlayStarted(id)
        // Preempt active speculative transfers for other songs so the tapped song gets full
        // network, extension, and disk bandwidth immediately.
        for ((writer, job) in running) {
            if (job.song.spotifyTrackId == id) continue
            writer.cancel()
        }
    }

    /** The song [song] stopped at [positionMs] of [durationMs]; used to learn finishes and skips. */
    fun onPlayEnded(song: SongsModel?, positionMs: Long, durationMs: Long) {
        val id = song?.spotifyTrackId?.takeIf { it.length == 22 } ?: return
        ListeningSignals.notePlayEnded(id, positionMs, durationMs)
    }

    /** Cancels queued and running work, for example after the cache was cleared. */
    fun cancelAll() {
        clearGeneration.incrementAndGet()
        executor.queue.clear()
        nextExecutor.queue.clear()
        instantExecutor.queue.clear()
        pending.clear()
        instantPending.clear()
        for (writer in running.keys) runCatching { writer.cancel() }
    }

    // ------------------------------------------------------------------------------------
    // Scheduling
    // ------------------------------------------------------------------------------------

    /**
     * Whether songs may be cached ahead: the switches are on and the storage limit leaves the
     * cached songs at least [MIN_PREFETCH_BUDGET_BYTES], so what is cached ahead is not removed
     * again at once.
     */
    private fun enabled(context: Context): Boolean =
        CacheSettings.smartPrefetch(context) && com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled(context) &&
            CacheSettings.songBudgetBytes(context) >= MIN_PREFETCH_BUDGET_BYTES

    /** The smallest song budget (see [CacheSettings.songBudgetBytes]) at which songs are cached ahead. */
    private const val MIN_PREFETCH_BUDGET_BYTES: Long = 64L * 1024L * 1024L

    private fun enqueue(song: SongsModel, tier: Tier, wholeSong: Boolean, batch: Long, index: Int, visibleGen: Long = 0L): Boolean {
        // While the TV can reach its paired phone, the phone resolves and caches songs; the TV
        // does not ask its own extensions ahead of time.
        if (com.music.spotui.BuildConfig.IS_TV &&
            appContext?.let { com.music.spotui.tvsync.PhoneStreamClient.available(it) } == true
        ) return false
        val id = song.spotifyTrackId.takeIf { it.length == 22 } ?: return false
        if (song.url.isBlank()) return false
        // On the TV build only the next track is cached whole; other songs get their intro.
        val whole = wholeSong && (!com.music.spotui.BuildConfig.IS_TV || tier == Tier.NEXT)
        val job = Job(song, tier, whole, batch, index, visibleGen)
        // Keep the playlist sweep queued when the same track is offered by the viewport.
        val queued = pending.compute(job.key) { _, existing ->
            if (existing == null || (tier == Tier.VISIBLE && existing.visibleGen < visibleGen)) job else existing
        }
        if (queued === job) {
            val targetExecutor = if (tier == Tier.NEXT && appContext?.let { BackgroundBudget.lowEndDevice(it) } == true) {
                nextExecutor
            } else {
                executor
            }
            enqueueInstant(job)
            return runCatching {
                targetExecutor.execute(Task(job))
                true
            }.onFailure {
                pending.remove(job.key, job)
            }.getOrDefault(false)
        }
        return false
    }

    /**
     * True when [job] is close enough to being played to justify an instant-start copy. Low-end
     * phones prepare one only for the next song, to keep background work light.
     */
    private fun wantsInstantCopy(job: Job): Boolean {
        if (appContext?.let { BackgroundBudget.lowEndDevice(it) } == true) return job.tier == Tier.NEXT
        return when (job.tier) {
            Tier.NEXT, Tier.VISIBLE, Tier.QUEUE -> true
            Tier.CONTEXT -> job.index < INSTANT_CONTEXT_ROWS
            else -> false
        }
    }

    private fun enqueueInstant(job: Job) {
        if (!wantsInstantCopy(job)) return
        val queued = instantPending.compute(job.key) { _, existing ->
            if (existing == null || (job.tier == Tier.VISIBLE && existing.visibleGen < job.visibleGen)) job else existing
        }
        if (queued !== job) return
        runCatching { instantExecutor.execute(InstantTask(job)) }
            .onFailure { instantPending.remove(job.key, job) }
    }

    /**
     * Caches an instant-start intro of [job]'s song from the external extension that follows an
     * uncached in-process extension in the Playback order. Does nothing when the first source
     * already has a checked stream or cached intro, or when no such external extension exists.
     */
    private fun executeInstant(job: Job) {
        val context = appContext ?: return
        if (instantPending[job.key] !== job) return
        try {
            if (!enabled(context) || NetworkNotice.isOffline(context)) return
            val net = BackgroundBudget.conditions(context)
            if (!BackgroundBudget.allows(net, workOf(job.tier))) return
            if (job.tier == Tier.CONTEXT && job.index >= BackgroundBudget.visibleRows(net, Int.MAX_VALUE)) return
            if (isStaleVisible(job)) return
            waitForTapStart()
            if (isStaleVisible(job) || instantPending[job.key] !== job) return
            if (isDownloaded(context, job.song) || downloadedPathForQuery(context, job.song.url) != null) return
            if (findSpotifyCachedPath(context, job.song, 32L * 1024L) != null) return
            val route = instantRouteFor(context, job.song, job.tier) ?: return
            val id = "${job.song.spotifyTrackId}|instant"
            if (activeTracks.putIfAbsent(id, false) != null) return
            try {
                warmExternal(context, job, route, BackgroundBudget.introBytes(net, INSTANT_INTRO_BYTES))
            } finally {
                activeTracks.remove(id, false)
            }
        } catch (error: Throwable) {
            count("failed")
            Log.i(TAG, "instant copy ${job.tier} '${job.song.title}' failed: ${error.javaClass.simpleName} ${error.message}")
        } finally {
            instantPending.remove(job.key, job)
        }
    }

    /**
     * The external extension that would serve [song] when the in-process extension ahead of it
     * has nothing ready, or null. Only sources ahead of Direct are considered, matching the
     * dispatcher's instant start.
     */
    private fun instantRouteFor(context: Context, song: SongsModel, tierWork: Tier): Route.External? {
        if (!PluginRoutes.streamRouted()) return null
        val tier = PluginRoutes.playbackTier(context)
        if (PluginRoutes.pinFor(context, song) != PluginRoutes.Pin.None) return null
        val excluded = PluginRoutes.switchedOffFor(context, song) + PluginRoutes.unplayableExclusions(song)
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        val canonical = "spotify:track:${song.spotifyTrackId}"
        val host = PluginRoutes.host() ?: return null
        var aheadUncached = false
        for (row in PluginRoutes.sourceRows(context, tier)) {
            if (row.providerId in excluded) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) return null
            if (row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
                val provider = OrpheonRuntime.streamProvider(row.providerId) ?: continue
                if (provider.isCatalogMiss(descriptor) || provider.isPaused()) continue
                if (provider.hasCachedStream(descriptor)) return null
                val key = PlaybackCache.extensionKey(row.providerId, tier, canonical, provider.assetKey(descriptor))
                if (PlaybackCache.cachedPrefixBytes(context, key) >= PlaybackCache.INSTANT_START_BYTES) return null
                aheadUncached = true
                continue
            }
            // When the first source is external, the regular pass already caches it.
            if (!aheadUncached) return null
            val external = host.catalog.findById(row.providerId) ?: continue
            if (host.dispatcher.rateLimitRemainingMs(row.providerId) > 0L) return null
            if (row.providerId == SpotifyAccountPool.SIDIFY_ID &&
                !SpotifyAccountPool.prefetchAllowed(context, row.providerId)
            ) return null
            if (!BackgroundBudget.mayStartExternalForPrefetch(context) &&
                !host.bindingManager.isBound(external.pluginId)
            ) return null
            if (!ExtensionPacing.tryStart(row.providerId, urgencyOf(tierWork))) return null
            return Route.External(row.providerId, tier, descriptor)
        }
        return null
    }

    /**
     * Start-up and periodic pass: caches the songs [ListeningSignals.predictions] ranks highest,
     * intros for the top 24 and, on Wi-Fi with enough battery, whole copies of the top 10.
     */
    private fun predictPass(startup: Boolean) {
        val context = appContext ?: return
        if (!enabled(context)) return
        warmLibrary(context)
        if (NetworkNotice.isPoorOrOffline(context)) return
        val budget = BackgroundBudget.conditions(context)
        // Predictions are speculative: they run on an unmetered network with the screen on. The
        // periodic pass may also run on a charger, where it only refreshes whole favourites.
        val introsAllowed = BackgroundBudget.allows(budget, BackgroundBudget.Work.PREDICT)
        val deepAllowed = BackgroundBudget.allows(budget, BackgroundBudget.Work.DEEP)
        if (!introsAllowed && !deepAllowed) return
        val predictions = ListeningSignals.predictions(40)
        if (predictions.isEmpty()) return
        val batch = batchSeq.incrementAndGet()
        var queued = 0
        predictions.forEachIndexed { index, prediction ->
            val song = ListeningSignals.song(prediction.trackId) ?: return@forEachIndexed
            if (index < 24 && introsAllowed) {
                enqueue(song, Tier.PREDICT, wholeSong = false, batch = batch, index = index)
                queued++
            }
            if (index < 10 && deepAllowed && CacheSettings.deepCacheFavorites(context)) {
                enqueue(song, Tier.DEEP, wholeSong = true, batch = batch, index = index)
            }
        }
        Log.i(TAG, "prediction pass (startup=$startup) queued $queued of ${predictions.size} songs; top=${predictions.take(3).joinToString { "${it.trackId}:${"%.2f".format(it.score)}/${it.reason}" }}")
    }

    // ------------------------------------------------------------------------------------
    // Work
    // ------------------------------------------------------------------------------------

    private sealed class Route(
        val providerId: String,
        val tier: String,
        val track: TrackDescriptor,
    ) {
        class Orpheon(
            val provider: OrpheonProvider,
            providerId: String,
            tier: String,
            track: TrackDescriptor,
        ) : Route(providerId, tier, track)

        class External(
            providerId: String,
            tier: String,
            track: TrackDescriptor,
        ) : Route(providerId, tier, track)

        /** Direct, which caches through its own paced queue ([DirectPrefetch]). */
        class Direct(
            tier: String,
            track: TrackDescriptor,
        ) : Route(ProviderDefaults.DIRECT_ID, tier, track)
    }

    /**
     * The provider that would serve [song] first and can be cached here, or null when no cacheable
     * provider applies for [tierWork] (for example, speculative visible-row offers never trigger
     * license requests on host-account external plugins or Direct).
     */
    private val lastRouteReason = ThreadLocal<String>()

    private fun routeFor(context: Context, song: SongsModel, tierWork: Tier, skip: Set<String> = emptySet()): Route? {
        lastRouteReason.set("no stream source")
        if (!PluginRoutes.streamRouted()) return null
        val tier = PluginRoutes.playbackTier(context)
        val pin = PluginRoutes.pinFor(context, song)
        if (pin is PluginRoutes.Pin.Unrouted) {
            lastRouteReason.set("pinned to an unrouted source")
            return null
        }
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        val rows = PluginRoutes.sourceRows(context, tier).let { all ->
            if (pinnedId != null) all.filter { it.providerId == pinnedId } else all
        }
        val excluded = PluginRoutes.unplayableExclusions(song) +
            if (pinnedId != null) emptySet() else PluginRoutes.switchedOffFor(context, song)
        val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
        val host = PluginRoutes.host()
        val spread = SpotifyAccountPool.spreadPrefetch(context)
        // Speculative work (rows on screen, opened pages, predictions, library and favourites) may
        // start only the first external extension in the order. Any other extension is used only
        // while it already runs, so caching ahead never starts a second extension process; the
        // next song and the queue may start the extension that will serve them.
        val firstExternalId = rows.firstOrNull { row ->
            row.providerId != ProviderDefaults.DIRECT_ID &&
                !row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX) &&
                row.providerId !in excluded &&
                !(pinnedId == null && host?.dispatcher?.isKnownUnavailable(row.providerId, descriptor) == true)
        }?.providerId
        val startsOnlyFirst = tierWork != Tier.NEXT && tierWork != Tier.QUEUE
        for (row in rows) {
            if (row.providerId in excluded || row.providerId in skip) continue
            if (row.providerId == ProviderDefaults.DIRECT_ID) {
                if (directPriority(tierWork) != null && DirectPrefetch.enabled(context)) {
                    return Route.Direct(tier, descriptor)
                }
                lastRouteReason.set("direct-only")
                return null
            }
            if (row.providerId.startsWith(OrpheonRuntime.PROVIDER_PREFIX)) {
                val provider = OrpheonRuntime.streamProvider(row.providerId) ?: continue
                if (provider.isCatalogMiss(descriptor)) continue
                if (provider.isPaused()) {
                    // A paused extension is skipped like a song it does not carry, so the next
                    // cacheable source in the order is used.
                    lastRouteReason.set("${row.providerId} is paused")
                    continue
                }
                if (!ExtensionPacing.tryStart(row.providerId, urgencyOf(tierWork))) {
                    lastRouteReason.set("paced")
                    return null
                }
                return Route.Orpheon(provider, row.providerId, tier, descriptor)
            }
            val external = host?.catalog?.findById(row.providerId) ?: continue
            if (pinnedId == null && host.dispatcher.isKnownUnavailable(row.providerId, descriptor)) continue
            // A provider that asked for a rate-limit wait gets no speculative work until the
            // wait has passed. Playback skips it meanwhile too, so the next source is the one
            // worth caching.
            val waitMs = host.dispatcher.rateLimitRemainingMs(row.providerId)
            if (waitMs > 0L) {
                lastRouteReason.set("${row.providerId} rate limited for ${(waitMs + 999L) / 1000L} s")
                continue
            }
            // A provider whose server failed several requests in a row is left alone by
            // background work for a while; the next source is cached instead.
            val heldMs = host.dispatcher.backgroundHoldRemainingMs(row.providerId)
            if (heldMs > 0L) {
                lastRouteReason.set("${row.providerId} failing, held for ${(heldMs + 999L) / 1000L} s")
                continue
            }
            if (!BackgroundBudget.mayStartExternalForPrefetch(context) &&
                !host.bindingManager.isBound(external.pluginId)
            ) {
                lastRouteReason.set("external-deferred")
                return null
            }
            if (startsOnlyFirst && row.providerId != firstExternalId && !host.bindingManager.isBound(external.pluginId)) {
                // A later source that is not running is left for a tap; Direct or a running
                // source further down the order may still take the song.
                lastRouteReason.set("external-deferred")
                continue
            }
            val usesHostAccount = external.hostAccounts.isNotEmpty()
            // External plugins backed by a user account (such as NoteBurner) are cached ahead for
            // songs that are likely to be played soon: the queue, the rows on screen and the first
            // rows of an opened page. Predictions, library passes and whole favourites are left
            // out so speculative requests to the account stay bounded.
            // Sidify requests a licence for every track it prepares. Only the next track is
            // prepared ahead by default; the spread setting also allows the queue, the rows on
            // screen and the first rows of an opened page, within the per-account budget of
            // SpotifyAccountPool. While that budget is spent, the next source is considered, so
            // Direct can still prepare the song with another account.
            val licencePerTrack = row.providerId == SpotifyAccountPool.SIDIFY_ID
            val allowedForTier = when {
                licencePerTrack -> tierWork == Tier.NEXT ||
                    (tierWork <= Tier.CONTEXT && SpotifyAccountPool.prefetchAllowed(context, row.providerId))
                usesHostAccount -> tierWork <= Tier.CONTEXT
                else -> tierWork <= Tier.CONTEXT || tierWork == Tier.LIBRARY
            }
            if (!allowedForTier) {
                if (licencePerTrack && spread) continue
                lastRouteReason.set("external-deferred")
                return null
            }
            // Songs cached ahead are spaced out per extension, so a long list does not send a
            // burst of requests to one extension's server (see ExtensionPacing).
            if (!ExtensionPacing.tryStart(row.providerId, urgencyOf(tierWork))) {
                lastRouteReason.set("paced")
                return null
            }
            return Route.External(row.providerId, tier, descriptor)
        }
        return null
    }

    /** The spacing a song cached for [tier] gets from [ExtensionPacing]. */
    internal fun urgencyOf(tier: Tier): ExtensionPacing.Urgency = when (tier) {
        Tier.NEXT -> ExtensionPacing.Urgency.NEXT
        Tier.QUEUE -> ExtensionPacing.Urgency.QUEUE
        Tier.VISIBLE, Tier.CONTEXT -> ExtensionPacing.Urgency.NEARBY
        Tier.PREDICT, Tier.LIBRARY, Tier.DEEP -> ExtensionPacing.Urgency.FAR
    }

    private fun count(name: String, job: Job? = null) {
        if (job != null && name != "hit" && name != "external-deferred" && name != "direct-only" && name != "paced") {
            Log.i(TAG, "predictive cache ${job.tier} '${job.song.title}': $name")
        }
    }

    private fun execute(job: Job) {
        val context = appContext ?: return
        if (pending[job.key] !== job) return
        try {
            if (!enabled(context) || NetworkNotice.isOffline(context)) return
            val heavyTier = job.tier == Tier.LIBRARY || job.tier == Tier.PREDICT || job.tier == Tier.DEEP
            if (heavyTier && NetworkNotice.isPoorOrOffline(context)) return
            val net = BackgroundBudget.conditions(context)
            // Conditions may have changed since the job was queued (screen off, charger removed).
            val allowed = if (job.tier == Tier.LIBRARY) allowsLibraryPass(net) else BackgroundBudget.allows(net, workOf(job.tier))
            if (!allowed) {
                count("deferred")
                return
            }
            if ((job.tier == Tier.CONTEXT || job.tier == Tier.VISIBLE) &&
                job.index >= BackgroundBudget.visibleRows(net, Int.MAX_VALUE)
            ) return
            if (isStaleVisible(job)) return
            if (canPrioritizeForegroundCache(net) && job.tier <= Tier.CONTEXT) {
                waitForTapStart()
            } else {
                waitForInteractive()
            }
            if (isStaleVisible(job) || pending[job.key] !== job) return
            val whole = job.wholeSong && (net.unmetered || CacheSettings.cellularFullTracks(context) || job.tier == Tier.NEXT)
            if (isDownloaded(context, job.song) || downloadedPathForQuery(context, job.song.url) != null) {
                count("downloaded", job)
                return
            }
            if (findSpotifyCachedPath(context, job.song, 32L * 1024L) != null) {
                count("hit")
                return
            }
            val route = routeFor(context, job.song, job.tier) ?: run {
                val reason = lastRouteReason.get() ?: "no stream source"
                if (reason == "external-deferred" || reason == "direct-only" || reason == "paced") {
                    count(reason)
                } else {
                    count("unrouted ($reason)", job)
                }
                return
            }
            val useWholeSlot = whole && (job.tier == Tier.NEXT || wholeSongRunning.compareAndSet(0, 1))
            if (useWholeSlot) {
                if (job.tier == Tier.NEXT) wholeSongRunning.incrementAndGet()
                try {
                    warm(context, job, route, C.LENGTH_UNSET.toLong())
                } finally {
                    wholeSongRunning.decrementAndGet()
                }
            } else {
                val isLossless = route is Route.Orpheon
                val fullIntro = if (isLossless) PlaybackCache.LOSSLESS_INTRO_WARM_BYTES else PlaybackCache.INTRO_WARM_BYTES
                val bytes = when {
                    job.tier == Tier.CONTEXT && job.index < PLAYLIST_DEEP_INTROS -> fullIntro
                    job.tier == Tier.VISIBLE || job.tier == Tier.CONTEXT || job.tier == Tier.LIBRARY ->
                        if (isLossless) PlaybackCache.LOSSLESS_INTRO_WARM_BYTES / 2L else PLAYLIST_INTRO_BYTES
                    else -> fullIntro
                }
                warm(context, job, route, BackgroundBudget.introBytes(net, bytes))
            }
        } catch (error: Throwable) {
            count("failed")
            Log.i(TAG, "predictive cache ${job.tier} '${job.song.title}' failed: ${error.javaClass.simpleName} ${error.message}")
        } finally {
            pending.remove(job.key, job)
        }
    }

    private fun isStaleVisible(job: Job): Boolean =
        job.tier == Tier.VISIBLE && job.visibleGen < visibleGeneration.get()

    private fun workOf(tier: Tier): BackgroundBudget.Work = when (tier) {
        Tier.NEXT -> BackgroundBudget.Work.NEXT
        Tier.QUEUE -> BackgroundBudget.Work.QUEUE
        Tier.VISIBLE -> BackgroundBudget.Work.VISIBLE
        Tier.CONTEXT -> BackgroundBudget.Work.CONTEXT
        Tier.PREDICT -> BackgroundBudget.Work.PREDICT
        Tier.LIBRARY -> BackgroundBudget.Work.CONTEXT
        Tier.DEEP -> BackgroundBudget.Work.DEEP
    }

    private fun temporaryBuffer(context: Context): ByteArray {
        val targetSize = if (BackgroundBudget.lowEndDevice(context)) 32 * 1024 else 64 * 1024
        val existing = workerBuffer.get()
        if (existing != null && existing.size == targetSize) return existing
        return ByteArray(targetSize).also { workerBuffer.set(it) }
    }

    /**
     * Waits while a tapped song is starting so speculative prefetch never contends with an
     * interactive playback request for extension workers or mobile bandwidth.
     */
    private fun waitForTapStart() {
        var waited = 0
        while (waited < 80 && SongPlayer.awaitingStart) {
            Thread.sleep(100)
            waited++
        }
    }

    /** Waits while a tapped song is being prepared or immediately after a user tap. */
    private fun waitForInteractive() {
        var waited = 0
        while (waited < 80 && (SongPlayer.awaitingStart || System.currentTimeMillis() - lastInteractiveMs < 1_200L)) {
            Thread.sleep(100)
            waited++
        }
    }

    /**
     * Caches [job]'s song unless the same or larger work for it is already running. A whole-song
     * request waits for a running intro of the same song to finish first.
     */
    private fun warm(context: Context, job: Job, route: Route, targetBytes: Long) {
        val id = job.song.spotifyTrackId
        val whole = targetBytes <= 0L
        var waited = 0
        while (true) {
            val running = activeTracks.putIfAbsent(id, whole) ?: break
            val needsLargerIntro = targetBytes > PLAYLIST_INTRO_BYTES && job.tier == Tier.CONTEXT
            if (running || (!whole && !needsLargerIntro) || waited >= 150) {
                count("hit")
                return
            }
            Thread.sleep(100)
            waited++
        }
        try {
            // When an extension cannot serve the song, the next source in the order is tried, up
            // to two more, so a song NoteBurner or Sidify cannot serve still gets a copy.
            var current = route
            val tried = HashSet<String>()
            var attempts = 0
            while (!warmOnce(context, job, current, targetBytes) && current is Route.External && attempts < 2) {
                tried += current.providerId
                val alternate = routeFor(context, job.song, job.tier, skip = tried) ?: break
                if (alternate.providerId in tried) break
                // A row that left the screen, or a job a newer offer of the same song replaced,
                // gets no further extension lookups. A Direct offer is still made: it only joins
                // the paced DirectPrefetch list, where newer and higher-priority offers go
                // first, and it is the only way a song the extensions ahead cannot serve gets a
                // copy before it is tapped.
                if ((isStaleVisible(job) || pending[job.key] !== job) && alternate !is Route.Direct) break
                current = alternate
                attempts++
            }
        } finally {
            activeTracks.remove(id, whole)
        }
    }

    /** Caches [job]'s song through [route]. Returns false when the source could not serve it. */
    private fun warmOnce(context: Context, job: Job, route: Route, targetBytes: Long): Boolean =
        when (route) {
            is Route.Orpheon -> {
                warmOrpheon(context, job, route, targetBytes)
                true
            }
            is Route.External -> warmExternal(context, job, route, targetBytes)
            is Route.Direct -> {
                val priority = directPriority(job.tier)
                val queued = priority != null &&
                    DirectPrefetch.offer(context, job.song, priority, workOf(job.tier))
                count(if (queued) "direct-queued" else "direct-only", job)
                true
            }
        }

    /** Priority of a Direct background copy for work of [tier], or null when it gets none. */
    private fun directPriority(tier: Tier): DirectPrefetch.Priority? = when (tier) {
        Tier.NEXT -> DirectPrefetch.Priority.NEXT
        Tier.QUEUE -> DirectPrefetch.Priority.QUEUE
        Tier.VISIBLE -> DirectPrefetch.Priority.VISIBLE
        Tier.CONTEXT -> DirectPrefetch.Priority.CONTEXT
        Tier.PREDICT -> DirectPrefetch.Priority.PREDICT
        Tier.LIBRARY, Tier.DEEP -> null
    }

    private fun warmOrpheon(context: Context, job: Job, route: Route.Orpheon, targetBytes: Long) {
        val canonical = "spotify:track:${job.song.spotifyTrackId}"
        val guessKey = PlaybackCache.extensionKey(route.providerId, route.tier, canonical, route.provider.assetKey(route.track))
        if (alreadyCached(context, guessKey, targetBytes)) {
            count("hit")
            return
        }
        if (SongPlayer.awaitingStart && job.song.spotifyTrackId != currentSpotifyId) return
        val lowPriority = job.tier == Tier.PREDICT || job.tier == Tier.LIBRARY || job.tier == Tier.DEEP
        val stream: StreamResult = runBlocking { route.provider.warmStream(route.track, lowPriority) } ?: run {
            count("no verified stream", job)
            return
        }
        val url = stream.streamUrl?.takeIf { it.isNotBlank() && stream.transportType == PluginContract.TransportType.URL }
            ?: return
        // Playlists and manifests are read as many files and are not cached ahead as one file.
        if (com.music.spotui.plugin.host.media.PluginStreamBridge.isSegmentedStream(url, stream.audio?.mimeType)) {
            count("segmented stream", job)
            return
        }
        val asset = stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() } ?: url
        val key = PlaybackCache.extensionKey(route.providerId, route.tier, canonical, asset)
        val length = stream.audio?.contentLengthBytes ?: -1L
        // A different copy that a player reads now stays, and this stream is not cached ahead.
        if (!PlaybackCache.admitStream(context, key, length)) {
            count("copy in use", job)
            return
        }
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
        )
        if (alreadyCached(context, key, targetBytes)) {
            count("hit")
            return
        }
        val cache = PlaybackCache.cache(context)
        val upstream = HeaderInjectingHttpDataSourceFactory(stream.headers, DeferredStreamDataSource.USER_AGENT).createDataSource()
        val source = CacheDataSource(
            cache,
            upstream,
            FileDataSource(),
            PlaybackCache.sinkFactory(cache).createDataSink(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )
        val bounded = if (targetBytes > 0L && length > 0L) minOf(targetBytes, length) else targetBytes
        val spec = DataSpec.Builder()
            .setUri(url)
            .setKey(key)
            .setPosition(0L)
            .setLength(if (bounded > 0L) bounded else C.LENGTH_UNSET.toLong())
            .build()
        val writer = CacheWriter(source, spec, temporaryBuffer(context), null)
        running[writer] = job
        val started = System.nanoTime()
        try {
            writer.cache()
            val ms = (System.nanoTime() - started) / 1_000_000L
            count(if (targetBytes > 0L) "intro" else "whole")
            if (PlaybackCache.isFullyCached(context, key)) {
                PlaybackCache.evictDuplicateProviders(context, job.song.spotifyTrackId, key)
                PlaybackCache.notifyCacheUpdated()
            }
            Log.i(
                TAG,
                "cached ${if (targetBytes > 0L) "intro" else "whole song"} of '${job.song.title}' " +
                    "(${job.tier}, ${CacheSettings.format(PlaybackCache.cachedPrefixBytes(context, key))}) in $ms ms",
            )
        } catch (error: java.io.InterruptedIOException) {
            count("cancelled")
        } finally {
            running.remove(writer)
            runCatching { source.close() }
        }
    }

    /**
     * Caches a seekable external stream into [PlaybackCache] so playback can use its local bytes.
     * Returns false only when the extension could not serve the song, so the caller may try the
     * next source.
     */
    private fun warmExternal(context: Context, job: Job, route: Route.External, requestedBytes: Long): Boolean {
        // Sidify decrypts the whole track for its licence and serves it from a local file, so
        // the whole song is copied; a shorter copy would spend a licence on an intro.
        val targetBytes = if (route.providerId == SpotifyAccountPool.SIDIFY_ID) C.LENGTH_UNSET.toLong() else requestedBytes
        val trackId = job.song.spotifyTrackId
        val canonical = "spotify:track:$trackId"
        val keyPrefix = PlaybackCache.extensionKey(route.providerId, route.tier, canonical, "")
        val asset = PlaybackCache.externalAssetKey(route.providerId, route.tier, trackId)
        val cachedAsset = PlaybackCache.cachedExtensionAsset(
            keys = runCatching { PlaybackCache.cache(context).keys }.getOrDefault(emptySet()),
            keyPrefix = keyPrefix,
            preferredAsset = asset,
        ) { key -> alreadyCached(context, key, targetBytes) }
        if (cachedAsset != null) {
            count("hit")
            return true
        }
        // While a tapped song starts, background lookups wait. The tapped song itself is left to
        // playback: a second lookup of it would race the tap's own request to the same provider
        // and, for Sidify, spend the account's licence the tap needs.
        if (SongPlayer.awaitingStart) {
            if (job.song.spotifyTrackId == currentSpotifyId) count("left to playback", job)
            return true
        }
        val host = PluginRoutes.host() ?: return true
        // The route was chosen before this job waited in the queue; a rate limit reported in the
        // meantime by another request also holds this one back.
        if (host.dispatcher.rateLimitRemainingMs(route.providerId) > 0L) {
            count("rate-limited")
            return false
        }
        // The same song is often queued from several tiers at once. A provider that failed it
        // while this job waited is not asked again; the caller moves on to the next source.
        if (PluginRoutes.pinFor(context, job.song) == PluginRoutes.Pin.None &&
            host.dispatcher.isKnownUnavailable(route.providerId, route.track)
        ) {
            count("known-miss")
            return false
        }
        // Speculative work for an extension that requests a licence per track takes one slot
        // of an account's budget and runs on that account.
        val speculativeLicence = route.providerId == SpotifyAccountPool.SIDIFY_ID && job.tier != Tier.NEXT
        if (speculativeLicence &&
            !SpotifyAccountPool.reservePrefetch(context, route.providerId, library = job.tier == Tier.LIBRARY)
        ) {
            count("account-budget")
            return false
        }
        val resolved = (
            try {
                runBlocking {
                    host.dispatcher.resolvePlayback(
                        track = route.track,
                        interactiveTap = false,
                        pinnedProviderId = route.providerId,
                        enrichIdentity = false,
                        cachedStream = { _, _ -> null },
                    )
                }
            } finally {
                if (speculativeLicence) SpotifyAccountPool.releasePrefetch(route.providerId)
            }
            ) as? PluginHostResult.Success ?: run {
            count("external-miss", job)
            return false
        }
        val stream = resolved.value.streamResult ?: return true
        val matchedMs = resolved.value.matchResult?.matchedDurationMs ?: 0L
        if (PluginRoutes.pinFor(context, job.song) == PluginRoutes.Pin.None &&
            TrackIdentityCheck.lengthMismatch(job.song.durationMs.toLong(), matchedMs, PluginRoutes.isCatalogSource(route.providerId))
        ) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            host.dispatcher.reportWrongTrack(route.providerId, route.track)
            count("mismatched stream", job)
            return false
        }
        if (!stream.seekable ||
            (stream.transportType == PluginContract.TransportType.URL &&
                com.music.spotui.plugin.host.media.PluginStreamBridge.isSegmentedStream(stream.streamUrl, stream.audio?.mimeType))
        ) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return true
        }
        val resolvedTier = resolved.value.streamTier ?: route.tier
        val actualAsset = when (stream.transportType) {
            PluginContract.TransportType.URL ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: stream.streamUrl?.takeIf { it.isNotBlank() }
                    ?: return true
            PluginContract.TransportType.SEEKABLE_FD ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: PlaybackCache.externalAssetKey(route.providerId, resolvedTier, trackId)
            else -> {
                runCatching { stream.streamFd?.close() }
                runCatching { stream.introPrefixFd?.close() }
                return true
            }
        }
        val key = PlaybackCache.extensionKey(route.providerId, resolvedTier, canonical, actualAsset)
        val growing = stream.extras.getBoolean(
            com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD,
            false,
        )
        val length = (stream.audio?.contentLengthBytes ?: -1L).let { declared ->
            if (declared > 0L) declared
            else if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && !growing) {
                runCatching { stream.streamFd?.statSize ?: -1L }.getOrDefault(-1L)
            } else -1L
        }
        // A different copy that a player reads now stays, and this stream is not cached ahead.
        if (!PlaybackCache.admitStream(context, key, length)) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            count("copy in use", job)
            return true
        }
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
        )
        if (alreadyCached(context, key, targetBytes)) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            count("hit")
            return true
        }
        val bridged = host.streamBridge.bridge(
            pluginId = route.providerId,
            streamResult = stream,
            title = job.song.title,
            artist = job.song.singer,
            coverUri = job.song.coverUri,
            album = job.song.album,
        ) as? PluginHostResult.Success ?: run {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return true
        }
        val mediaSource = bridged.value
        val uri = mediaSource.mediaItem.localConfiguration?.uri ?: run {
            mediaSource.close()
            return true
        }
        val cache = PlaybackCache.cache(context)
        val source = CacheDataSource(
            cache,
            mediaSource.dataSourceFactory.createDataSource(),
            FileDataSource(),
            PlaybackCache.sinkFactory(cache).createDataSink(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )
        val effectiveTarget = if (targetBytes > 0L && length > 0L) minOf(targetBytes, length) else targetBytes
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(key)
            .setPosition(0L)
            .setLength(if (effectiveTarget > 0L) effectiveTarget else C.LENGTH_UNSET.toLong())
            .build()
        val writer = CacheWriter(source, spec, temporaryBuffer(context), null)
        running[writer] = job
        val started = System.nanoTime()
        try {
            writer.cache()
            val cached = PlaybackCache.cachedPrefixBytes(context, key)
            if (effectiveTarget <= 0L && length <= 0L && cached > 0L) {
                PlaybackCache.recordContentLength(context, key, cached)
            }
            if (PlaybackCache.isFullyCached(context, key)) {
                PlaybackCache.evictDuplicateProviders(context, trackId, key)
                PlaybackCache.notifyCacheUpdated()
            }
            val ms = (System.nanoTime() - started) / 1_000_000L
            count(if (effectiveTarget > 0L) "intro" else "whole")
            Log.i(
                TAG,
                "cached ${if (effectiveTarget > 0L) "intro" else "whole song"} of '${job.song.title}' " +
                    "via ${route.providerId} (${job.tier}, ${CacheSettings.format(cached)}) in $ms ms",
            )
            PlaybackCache.scheduleSweep()
        } catch (error: java.io.InterruptedIOException) {
            count("cancelled")
        } finally {
            running.remove(writer)
            runCatching { source.close() }
            runCatching { mediaSource.close() }
        }
        return true
    }

    private fun alreadyCached(context: Context, key: String, targetBytes: Long): Boolean {
        val have = PlaybackCache.cachedPrefixBytes(context, key)
        if (have <= 0L) return false
        val length = PlaybackCache.contentLength(context, key)
        if (length > 0L && have >= length) return true
        return targetBytes > 0L && have >= targetBytes
    }

    private const val PLAYLIST_INTRO_BYTES = 256L * 1024L
    /** Size of an instant-start copy from the source after an uncached in-process extension. */
    private const val INSTANT_INTRO_BYTES = 256L * 1024L
    /** Rows at the top of an opened page that get an instant-start copy. */
    private const val INSTANT_CONTEXT_ROWS = 8
    /** Workers that prepare instant-start copies, independent of the regular cache workers. */
    private const val INSTANT_WORKERS = 2
}
