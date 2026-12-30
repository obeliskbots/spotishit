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
import com.music.spotui.BuildConfig
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.DriveJobs
import com.music.spotui.threads.Workers
import com.music.spotui.tvsync.PhoneStreamClient
import com.music.spotui.update.NetworkNotice
import java.util.concurrent.TimeUnit

/**
 * Downloads songs into the playback cache before they are played, so they start at once.
 *
 * Work is ranked by how soon a song is likely to be played:
 *
 * | Priority      | Trigger                                   | What is cached                  |
 * |---------------|-------------------------------------------|---------------------------------|
 * | [Tier.NEXT]   | the next song in the queue                | the whole song                  |
 * | [Tier.VISIBLE]| songs on screen in a list or in Search    | the intro                       |
 * | [Tier.QUEUE]  | the four to eight queue songs after it    | the intro by default            |
 * | [Tier.CONTEXT]| an open playlist, album or page           | intros across familiar playlists |
 * | [Tier.PREDICT]| app start: songs predicted from history   | the intro                       |
 * | [Tier.LIBRARY]| Liked Songs and playlists opened often    | the intro                       |
 * | [Tier.DEEP]   | Wi-Fi: most played songs                  | the whole song                  |
 *
 * Screen and playlist work fetches up to [PrefetchPlan.PLAYLIST_INTRO_BYTES] per song.
 * [BackgroundBudget] limits speculative tiers: screen and page work stops while the screen is off, in Data Saver or on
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
 * serve. Both draw on the per-account budget of [com.music.spotui.accounts.SpotifyAccountPool]. When
 * an extension fails for a song, the next source in the order is tried.
 *
 * Instant-start copies: when the first source in the order is an in-process extension that has
 * no checked stream for a song yet, the next song, the songs on screen, the queue and the first
 * rows of an opened page also get a short intro from the next external extension ahead of Direct
 * (such as NoteBurner). These run on their own workers, so a slow lookup in the first source does
 * not hold them up. A tap then starts from that copy at once while the first source finishes its
 * lookup (see HostTimeoutConfig.instantFallbackGraceMs).
 *
 * The work passes through these parts: [OpenedPages] and [LibraryPass] choose the songs, the
 * [PrefetchQueue] holds them until a worker is free, the [PrefetchWorker] checks that a song is
 * still wanted, [RouteSearch] and [InstantRoute] find its source, and [SongCopies] writes it to the
 * cache. The [LicenceLane] prepares songs of the library for Sidify on its own.
 */
object PredictiveCache {

    /** Work priorities, most urgent first. */
    enum class Tier { NEXT, VISIBLE, QUEUE, CONTEXT, PREDICT, LIBRARY, DEEP }

    @Volatile
    private var appContext: Context? = null
    private val timer = Workers.timer("spotishit-predictive-timer")

    private val waiting: PrefetchQueue = PrefetchQueue(
        context = { appContext },
        prepare = { context, job -> worker.prepare(context, job) },
        prepareInstant = { context, job -> worker.prepareInstant(context, job) },
    )
    private val listener = ListenerTurn()
    private val writes = CacheWrites()
    private val copies = SongCopies(waiting, listener, writes)
    private val worker: PrefetchWorker = PrefetchWorker(waiting, copies, listener)
    private val library = LibraryPass(waiting, LicenceLane(waiting, copies, listener))
    private val pages = OpenedPages(waiting, library, timer)

    /** Starts the predictive cache: loads history and schedules the start-up and periodic passes. */
    fun start(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        if (BackgroundBudget.lowEndDevice(app)) waiting.useOneWorker()
        PlaybackCache.cache(app)
        timer.schedule({ runCatching { predictPass(startup = true) } }, 8, TimeUnit.SECONDS)
        timer.scheduleWithFixedDelay({ runCatching { predictPass(startup = false) } }, 20, 20, TimeUnit.MINUTES)
    }

    private val foregroundPasses = RepeatGate(gapNanos = TimeUnit.SECONDS.toNanos(2))

    /** Resumes cache coverage from saved playlist snapshots when the app returns. */
    fun onForeground() {
        val context = appContext ?: return
        // A start reaches this twice within moments: from the screen and from the connection's
        // first report. One pass serves both, unless the queue was cleared in between.
        if (!foregroundPasses.claim(waiting.generation)) return
        timer.execute { runCatching { library.run(context) } }
    }

    /**
     * A playlist, album, artist page or Liked Songs was opened with [songs] in screen order.
     * The visit is recorded and the first songs are cached ahead. On unmetered networks,
     * playlists visited before also get intros prepared beyond the currently visible rows.
     */
    fun onContextOpened(context: Context, contextId: String, songs: List<SongsModel>) {
        if (songs.isNotEmpty()) pages.opened(context, contextId, songs)
    }

    /** Songs are on screen (a scrolled list or Search results). Their intros are cached first. */
    fun onVisible(context: Context, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        if (BuildConfig.IS_TV) PhoneStreamClient.hint(context, "visible", songs.take(12))
        ListeningSignals.initialize(context.applicationContext)
        ListeningSignals.remember(songs)
        ListeningSignals.noteSeen(songs.mapNotNull { it.spotifyTrackId.takeIf { id -> id.length == 22 } })
        if (!PrefetchPlan.enabled(context)) return
        val conditions = BackgroundBudget.conditions(context)
        if (!BackgroundBudget.allows(conditions, BackgroundBudget.Work.VISIBLE)) return
        val batch = waiting.nextBatch()
        val generation = waiting.nextVisibleGeneration()
        songs.take(BackgroundBudget.visibleRows(conditions, 16)).forEachIndexed { index, song ->
            waiting.offer(song, Tier.VISIBLE, wholeSong = false, batch = batch, index = index, visibleGen = generation)
        }
    }

    /**
     * The queue changed or advanced. The next song is cached whole and nearby tracks get
     * their intros. An unmetered connection allows a longer lookahead; with Data saver on, only
     * the start of the next song is cached.
     */
    fun onQueue(context: Context, queue: List<SongsModel>, currentSongId: Int) {
        if (queue.isEmpty()) return
        val index = com.music.spotui.di.SongPlayer.occurrence(queue, currentSongId)
        if (index < 0) return
        val conditions = BackgroundBudget.conditions(context)
        val lookahead = PrefetchPlan.queueIntroCount(conditions)
        val upcoming = queue.drop(index + 1).take(lookahead)
        val current = queue.getOrNull(index)
        PlaybackCache.protectTracks(
            listOfNotNull(current?.spotifyTrackId) + upcoming.map { it.spotifyTrackId },
        )
        ListeningSignals.initialize(context.applicationContext)
        ListeningSignals.remember(listOfNotNull(current) + upcoming)
        // On the TV the paired phone prepares the next track with its own sources, and the TV
        // keeps only its first bytes.
        if (BuildConfig.IS_TV) {
            PhoneStreamClient.prepareNext(context, upcoming.firstOrNull())
            PhoneStreamClient.hint(context, "queue", listOfNotNull(current) + upcoming)
        }
        if (!PrefetchPlan.enabled(context)) return
        val queueAllowed = BackgroundBudget.allows(conditions, BackgroundBudget.Work.QUEUE)
        val cellularFull = !conditions.unmetered && CacheSettings.cellularFullTracks(context)
        val batch = waiting.nextBatch()
        upcoming.forEachIndexed { offset, song ->
            if (offset == 0) {
                waiting.offer(song, Tier.NEXT, wholeSong = true, batch = batch, index = 0)
            } else if (queueAllowed) {
                waiting.offer(song, Tier.QUEUE, wholeSong = cellularFull && offset <= 2, batch = batch, index = offset)
            }
        }
    }

    /** A song started playing. It is recorded and protected; background work yields briefly. */
    fun onPlayStarted(song: SongsModel?) {
        listener.touched()
        val id = song?.spotifyTrackId?.takeIf { it.length == 22 } ?: return
        listener.plays(id)
        PlaybackCache.protectTracks(listOf(id), forMs = 3 * 60 * 60_000L)
        ListeningSignals.remember(listOf(song))
        ListeningSignals.notePlayStarted(id)
        // Preempt active speculative transfers for other songs so the tapped song gets full
        // network, extension, and disk bandwidth immediately.
        writes.cancelOthers(id)
    }

    /** [song] took over in a blend. It is recorded like a started one; it is loaded already, so nothing makes way for it. */
    fun onBlendedIn(song: SongsModel) {
        val id = song.spotifyTrackId.takeIf { it.length == 22 } ?: return
        listener.plays(id)
        ListeningSignals.remember(listOf(song))
        ListeningSignals.notePlayStarted(id)
    }

    /**
     * The song [song], which [provider] played, stopped at [positionMs] of [durationMs]; used to learn
     * finishes and skips.
     */
    fun onPlayEnded(song: SongsModel?, provider: String?, positionMs: Long, durationMs: Long) {
        val id = song?.spotifyTrackId?.takeIf { it.length == 22 } ?: return
        ListeningSignals.notePlayEnded(id, positionMs, durationMs)
        appContext?.let { DriveJobs.songPlayed(it, song, provider, positionMs) }
    }

    /** Fetches the rest of [song], of which the cache holds a part, while the network is not metered. */
    fun finish(song: SongsModel) {
        waiting.offer(song, Tier.QUEUE, wholeSong = true, batch = waiting.nextBatch(), index = 0)
    }

    /** Cancels queued and running work, for example after the cache was cleared. */
    fun cancelAll() {
        waiting.clear()
        writes.cancelAll()
    }

    /**
     * Start-up and periodic pass: caches the songs [ListeningSignals.predictions] ranks highest,
     * intros for the top 24 and, on Wi-Fi with enough battery, whole copies of the top 10.
     */
    private fun predictPass(startup: Boolean) {
        val context = appContext ?: return
        if (!PrefetchPlan.enabled(context)) return
        library.run(context)
        if (NetworkNotice.isPoorOrOffline(context)) return
        val budget = BackgroundBudget.conditions(context)
        // Predictions are speculative: they run on an unmetered network with the screen on. The
        // periodic pass may also run on a charger, where it only refreshes whole favourites.
        val introsAllowed = BackgroundBudget.allows(budget, BackgroundBudget.Work.PREDICT)
        val deepAllowed = BackgroundBudget.allows(budget, BackgroundBudget.Work.DEEP)
        if (!introsAllowed && !deepAllowed) return
        val predictions = ListeningSignals.predictions(40)
        if (predictions.isEmpty()) return
        val batch = waiting.nextBatch()
        var queued = 0
        predictions.forEachIndexed { index, prediction ->
            val song = ListeningSignals.song(prediction.trackId) ?: return@forEachIndexed
            if (index < 24 && introsAllowed) {
                waiting.offer(song, Tier.PREDICT, wholeSong = false, batch = batch, index = index)
                queued++
            }
            if (index < 10 && deepAllowed && CacheSettings.deepCacheFavorites(context)) {
                waiting.offer(song, Tier.DEEP, wholeSong = true, batch = batch, index = index)
            }
        }
        val top = predictions.take(3).joinToString { "${it.trackId}:${"%.2f".format(it.score)}/${it.reason}" }
        Log.i(PREFETCH_TAG, "prediction pass (startup=$startup) queued $queued of ${predictions.size} songs; top=$top")
    }
}
