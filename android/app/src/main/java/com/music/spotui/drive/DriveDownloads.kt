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
package com.music.spotui.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.cache.CachedSong
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.cache.betweenStarts
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.DownloadPlace
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.KeptLists
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import com.music.spotui.plugin.host.dispatch.DownloadPatienceLimits
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.DownloadRules
import com.music.spotui.stream.EarlierAnswers
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NobodyHasSong
import com.music.spotui.stream.PluginProviderBridge
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.SongSources
import com.music.spotui.ui.drive.DriveActivity
import com.music.spotui.update.AppNotice
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How a song is wanted in Google Drive. */
internal class DriveWish(
    /** The quality it is asked for in. */
    val tier: String,
    /** Whether the listener asked for the song, which then never makes room for another. */
    val chosen: Boolean,
    /** Whether the listener follows the download, so that it waits for a source without requests left. */
    val followed: Boolean = false,
    /** Whether it comes from its sources once more although Drive or the phone has it. */
    val again: Boolean = false,
    /** The one source to ask, or null for all in their order. */
    val only: String? = null,
    /** Whether a compressed file is of no use. */
    val losslessOnly: Boolean = false,
    /** How long the listener once waited for the song. */
    val waitedMs: Long = 0L,
)

/**
 * Puts songs into the listener's Google Drive: the ones they choose, which work like downloads, and
 * at night those of the playlists they open often. A song that the phone holds is sent as it is; any
 * other comes from the Downloads order in the Downloads quality, from the sources that Drive takes
 * ([DriveSongs.takes]).
 */
internal object DriveDownloads : DownloadPlace {
    private const val TAG = "SpotishitDrive"

    /** What [put] says when Drive takes no more songs: the account is full, or what songs may use of it is. */
    const val FULL = "Google Drive is full"
    const val LIMIT = "Storage limit reached"
    const val NOT_REACHED = "Couldn't reach Google Drive"

    /** What [put] says when the phone has no room for the song on its way to Drive. */
    private const val PHONE_FULL = "Not enough storage"

    override val board = DownloadBoard()

    /** One more than on the phone, because each song is sent on after it came. */
    override val songsAtOnce: Int get() = 4
    override val lists: KeptLists get() = DriveLists

    private val changes = mutableIntStateOf(0)
    override val revision: State<Int> get() = changes

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<String, Job>()
    private val failures = ConcurrentHashMap<String, String>()

    /** One song is sent once at a time, by the listener's wish or by itself. */
    private val oneAtATime = ConcurrentHashMap<String, Mutex>()

    /** The songs on their way to Drive, by the listener's wish or by themselves. Changed on the main thread. */
    val sending = mutableStateOf<List<SongsModel>>(emptyList())
    private val main = Handler(Looper.getMainLooper())

    /** Whether [song] can be put into Drive. */
    @JvmStatic
    fun takes(context: Context, song: SongsModel): Boolean = hasPlace(song) && Drive.available(context)

    /** Whether Drive has a place for [song]: it knows songs by their Spotify id. */
    override fun hasPlace(song: SongsModel): Boolean = song.spotifyTrackId.length == 22

    override fun takes(providerId: String): Boolean = DriveSongs.takes(providerId)

    /** Whether Drive holds [song], by the listener's choice or as good as a download would be. */
    @JvmStatic
    @JvmOverloads
    fun holds(context: Context, song: SongsModel, tier: String = PluginRoutes.downloadTier(context)): Boolean =
        copyOf(context, song, tier) != null

    private fun copyOf(context: Context, song: SongsModel, tier: String): DriveCopy? =
        DriveCopies.of(context, song.spotifyTrackId).run { firstOrNull { it.chosen } ?: firstOrNull { it.meets(tier) } }

    override fun saved(context: Context, songs: List<SongsModel>): Set<Int> {
        val tier = PluginRoutes.downloadTier(context)
        return songs.filter { copyOf(context, it, tier) != null }.mapTo(HashSet()) { it.id }
    }

    /** Whether Drive holds all of [songs] that it can hold, and any at all. */
    fun holdsAll(context: Context, songs: List<SongsModel>): Boolean {
        val fitting = songs.filter(::hasPlace)
        return fitting.isNotEmpty() && saved(context, fitting).size == fitting.distinctBy { it.id }.size
    }

    /** Whether Drive holds [song] by the listener's choice, so that it never makes room for another. */
    fun holdsChosen(context: Context, song: SongsModel): Boolean = DriveCopies.of(context, song.spotifyTrackId).any(DriveCopy::chosen)

    /** The songs that came to Drive by themselves are the listener's choice from now on. */
    override fun chosenToo(context: Context, songs: List<SongsModel>) {
        val app = context.applicationContext
        scope.launch {
            for (song in songs) if (!holdsChosen(app, song)) putByItself(app, song, DriveWish(PluginRoutes.downloadTier(app), chosen = true))
        }
    }

    /** An account that is full, or that the listener has to sign in to again, says the same a minute later. */
    override fun worthAnotherTry(context: Context, url: String): Boolean = when (failures[url]) {
        FULL, LIMIT -> false
        NOT_REACHED -> DriveStore.now(context).run { connected && problem != DriveStore.Problem.SIGNED_OUT }
        else -> true
    }

    override fun sources(context: Context): Map<String, DownloadSources.Source> = DriveCopies.all(context).associate { copy ->
        copy.song.url to copy.audio.copy(providerId = copy.name.provider, name = copy.source)
    }

    override fun onItsWay(url: String): Boolean = running.containsKey(url)

    override fun failure(url: String): String? = failures[url]

    override fun save(context: Context, song: SongsModel, done: (Boolean) -> Unit) =
        bring(context, song, DriveWish(PluginRoutes.downloadTier(context), chosen = true, followed = true), done)

    override fun saveFrom(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) {
        val wish = DriveWish(PluginRoutes.downloadTier(context), chosen = true, followed = true, again = true, only = providerId)
        SongSources.downloadFrom(context, song, providerId, start = { ended -> bring(context, song, wish, ended) }, done = done)
    }

    override fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit) {
        val wish = DriveWish(PluginRoutes.downloadTier(context), chosen = true, followed = true, again = true, losslessOnly = true)
        bring(context, song, wish) { done(it, null) }
    }

    /** Puts [song] into Drive as [wish] says while the listener can follow it on the [board]. */
    private fun bring(context: Context, song: SongsModel, wish: DriveWish, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        // This stays for a song that is stopped before its turn, which never runs.
        var why: String? = "Stopped"
        val job = scope.launch(start = CoroutineStart.LAZY) {
            why = try {
                put(app, song, wish, { board.work(song.url, it) }, { board.step(song.url, it) }) { board.progress(song.url, it) }
            } catch (stopped: CancellationException) {
                "Stopped"
            } catch (error: Exception) {
                Log.w(TAG, "'${song.title}' not sent", error)
                "Download failed. Try again."
            }
        }
        if (running.putIfAbsent(song.url, job) != null) {
            job.cancel()
            return done(false)
        }
        failures.remove(song.url)
        board.running(song.url)
        job.invokeOnCompletion {
            running.remove(song.url)
            val failure = why
            if (failure != null) failures[song.url] = failure
            // A copy that was to be replaced is still there.
            val there = failure == null || wish.again && DriveCopies.of(app, song.spotifyTrackId).isNotEmpty()
            scope.launch(Dispatchers.Main) {
                board.finished(song.url, saved = there)
                changes.intValue++
                done(failure == null)
            }
        }
        job.start()
    }

    override fun cancel(urls: Collection<String>) {
        for (url in urls) running[url]?.cancel()
    }

    /** Stops every song on its way, because the account was disconnected. */
    fun cancelAll() = running.values.forEach(Job::cancel)

    override fun remove(context: Context, songs: List<SongsModel>, done: (Int) -> Unit) {
        val app = context.applicationContext
        scope.launch {
            // A new copy of a song that is still on its way would bring it back.
            songs.mapNotNull { running[it.url] }.onEach { it.cancel() }.joinAll()
            val held = songs.filter { DriveCopies.of(app, it.spotifyTrackId).isNotEmpty() }
            Drive.attempt(app, "removing") { api -> DriveSongs.discard(app, api, held.flatMap { DriveCopies.of(app, it.spotifyTrackId) }) }
            val gone = held.count { DriveCopies.of(app, it.spotifyTrackId).isEmpty() }
            withContext(Dispatchers.Main) {
                if (gone < held.size) AppNotice.error(Lang.t(NOT_REACHED))
                songs.forEach { board.forget(it.url) }
                changes.intValue++
                done(gone)
            }
        }
    }

    /** Sends [song] in the quality [tier] while nobody follows it; see the other [put]. */
    suspend fun put(context: Context, song: SongsModel, tier: String, chosen: Boolean): String? = put(context, song, DriveWish(tier, chosen))

    /**
     * Sends [song] as [wish] says. Returns why that did not work, or null when Drive holds it. One that
     * the listener did not choose is only sent when it is as good as the quality asks for. [step] tells
     * what its sources do, [work] when it is sent, and [progress] the share that is done.
     */
    suspend fun put(
        context: Context,
        song: SongsModel,
        wish: DriveWish,
        work: (DownloadBoard.Work) -> Unit = {},
        step: (DownloadStep) -> Unit = {},
        progress: (Float) -> Unit = {},
    ): String? = oneAtATime.getOrPut(song.spotifyTrackId, ::Mutex).withLock {
        shown(song) { send(context, song, wish, work, step, progress) }
    }

    /** Runs [work], which sends [song], unless the song is on its way to Drive already. */
    inline fun ifNotOnItsWay(song: SongsModel, work: () -> Unit) {
        val turn = oneAtATime.getOrPut(song.spotifyTrackId, ::Mutex)
        if (!turn.tryLock()) return
        try {
            work()
        } finally {
            turn.unlock()
        }
    }

    /** Lists [song] among those [sending] while [work] runs. */
    private inline fun <T> shown(song: SongsModel, work: () -> T): T {
        main.post { sending.value = sending.value.filterNot { it.url == song.url } + song }
        try {
            return work()
        } finally {
            main.post { sending.value = sending.value.filterNot { it.url == song.url } }
        }
    }

    /** Sends [song] by itself as [wish] says; the page of the songs in Drive shows it meanwhile. */
    suspend fun putByItself(context: Context, song: SongsModel, wish: DriveWish): String? = byItself(song) {
        put(context, song, wish, { board.work(song.url, it) }, { board.step(song.url, it) }) { board.progress(song.url, it) }
    }

    /**
     * Runs [work], which sends [song] by itself, and has the page of the songs in Drive show it meanwhile.
     * The row of a song that the listener asks for at the same time belongs to that request.
     */
    inline fun <T> byItself(song: SongsModel, work: () -> T): T {
        if (!running.containsKey(song.url)) board.running(song.url)
        try {
            return shown(song, work)
        } finally {
            if (!running.containsKey(song.url)) board.forget(song.url)
        }
    }

    private suspend fun send(
        context: Context,
        song: SongsModel,
        wish: DriveWish,
        work: (DownloadBoard.Work) -> Unit,
        step: (DownloadStep) -> Unit,
        progress: (Float) -> Unit,
    ): String? {
        val tier = wish.tier
        val chosen = wish.chosen
        val askedAt = System.currentTimeMillis()
        val job = currentCoroutineContext()
        val stopped = { !job.isActive }
        val held = if (wish.again) null else copyOf(context, song, tier) ?: if (wish.followed) null else sentByAnotherPhone(context, song, tier)
        if (held != null) {
            if (!chosen) return null
            return sending(context) { api -> held.also { DriveSongs.choose(context, api, it) } }
        }
        if (wish.followed) untilConnected(context, step)
        refusal(context, song, wish)?.let { return it }
        // A lossless copy may lie on the phone; a song wanted from its sources once more comes from them.
        val here = if (wish.again && !wish.losslessOnly) null else onPhone(context, song, tier)
        val found = here ?: try {
            fetched(context, song, wish, step) { share ->
                progress(share / 2f)
                if (share >= 1f) work(DownloadBoard.Work.Saving)
            }
        } catch (error: NobodyHasSong) {
            return missing(context, song, error)
        } catch (error: IOException) {
            Log.w(TAG, "'${song.title}' not fetched", error)
            return reason(error, DriveCopy.usualBytes(tier, song.durationMs), context.cacheDir.usableSpace)
        }
        // The file is on the phone now, which was half of the way when it had to be fetched.
        val half = if (found.fetched) 0.5f else 0f
        work(DownloadBoard.Work.Sending)
        return found.file.use { file ->
            if (!chosen && !DriveCopy.meets(tier, file.container, DriveCopy.kbpsOf(file.file.length(), song.durationMs))) {
                return missing(context, song, NobodyHasSong())
            }
            val name = PlaybackCache.CopyName(found.provider, tier, song.spotifyTrackId, PlaybackCache.rulesOf(found.provider), "")
            val order = DriveOrder(name, song, found.quality, wish.waitedMs, chosen, askedAt)
            val bytes = file.file.length()
            sending(context) { api -> DriveSongs.put(context, api, order, file, stopped) { progress(half + it * (1f - half)) } }
                .also { if (it == LIMIT && found.fetched) sizes(context).edit().putLong(sizeKey(song, tier), bytes).apply() }
        }
    }

    /** The copy of [song] that is in Drive although the list on this phone does not name it yet, or null. */
    private fun sentByAnotherPhone(context: Context, song: SongsModel, tier: String): DriveCopy? = try {
        if (Drive.connected(context) && !NetworkNotice.isOffline(context)) DriveSongs.lookFor(context, Drive.api(context), song.spotifyTrackId)
        copyOf(context, song, tier)
    } catch (error: IOException) {
        Log.w(TAG, "Drive could not be asked: ${error.message}")
        null
    }

    /** What to say when [error] ended the way of a song of about [bytes] to the phone, which has [free] bytes left. */
    internal fun reason(error: IOException, bytes: Long, free: Long): String? {
        val refused = generateSequence<Throwable>(error) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
        return if (refused || free < bytes) PHONE_FULL else error.message ?: "Download failed. Try again."
    }

    /** Leaves [song] alone for a while, because no source has it, and returns what [error] says. */
    private fun missing(context: Context, song: SongsModel, error: NobodyHasSong): String? {
        DriveNotFound.add(context, song.spotifyTrackId)
        return error.message ?: "No source has this song"
    }

    /**
     * The sizes of the songs that were larger than usual and found no room once they had been fetched,
     * so that they are not fetched again before there is room for them.
     */
    private fun sizes(context: Context) = context.getSharedPreferences("spotishit_drive_sizes", Context.MODE_PRIVATE)
    private fun sizeKey(song: SongsModel, tier: String) = "${song.spotifyTrackId} $tier"

    /** Waits until the phone is connected, for as long as the sources of a song do. */
    private suspend fun untilConnected(context: Context, step: (DownloadStep) -> Unit) {
        if (!NetworkNotice.isOffline(context)) return
        step(DownloadStep.Offline)
        withTimeoutOrNull(DownloadPatienceLimits().offlineMs) { NetworkNoticeStore.state.first { !NetworkNotice.isOffline(context) } }
    }

    /** Why Drive would not take [song], known before it is fetched for nothing, or null. */
    private fun refusal(context: Context, song: SongsModel, wish: DriveWish): String? = try {
        val api = Drive.api(context)
        val worth = if (wish.chosen) DriveCopy.CHOSEN_WORTH else DriveCopy.worth(song.spotifyTrackId, wish.waitedMs)
        val bytes = maxOf(DriveCopy.usualBytes(wish.tier, song.durationMs), sizes(context).getLong(sizeKey(song, wish.tier), 0L))
        when {
            !Drive.connected(context) || NetworkNotice.isOffline(context) || !api.signedIn() -> NOT_REACHED
            DriveSongs.hasRoomFor(context, api, bytes, worth) -> null
            DriveStore.now(context).problem == DriveStore.Problem.FULL -> FULL
            else -> LIMIT
        }
    } catch (error: IOException) {
        Log.w(TAG, "Drive could not be asked: ${error.message}")
        NOT_REACHED
    }

    /** Runs [work] with Drive, which gives null when there is no room, and says what went wrong, or null. */
    private suspend fun sending(context: Context, work: (DriveApi) -> DriveCopy?): String? {
        var copy: DriveCopy? = null
        // Known from the answer itself: other work with Drive may have noted its own success since.
        var full = false
        val worked = Drive.attempt(context, "download") { api ->
            try {
                copy = work(api)
            } catch (error: DriveException) {
                full = error.reason == DriveException.Reason.FULL
                throw error
            }
        }
        if (!currentCoroutineContext().isActive) throw CancellationException("Stopped")
        return when {
            copy != null -> null
            worked -> LIMIT
            full -> FULL
            else -> NOT_REACHED
        }
    }

    /** A song that is ready to be sent: [file], where its audio came from and what that calls its quality. */
    private class Found(val file: DriveSongFile, val provider: String, val quality: String, val fetched: Boolean)

    /** The audio of [song] when the phone holds it in the quality [tier], as a download or in the cache. */
    private fun onPhone(context: Context, song: SongsModel, tier: String): Found? = try {
        downloaded(context, song, tier) ?: cached(context, song, tier)
    } catch (error: Exception) {
        Log.w(TAG, "'${song.title}' could not be read on the phone", error)
        null
    }

    /** Whether Drive takes [song] from [provider], and the listener fixed no other source for its downloads. */
    private fun mayComeFrom(context: Context, song: SongsModel, provider: String): Boolean =
        DriveSongs.takes(provider) && SongSources.keptDownload(context, song).let { it.isEmpty() || it == provider }

    private fun downloaded(context: Context, song: SongsModel, tier: String): Found? {
        val source = DownloadSources.get(context, song.url)?.takeIf { mayComeFrom(context, song, it.providerId) } ?: return null
        val saved = savedPlaybackPath(context, song, song.url)?.let { DownloadFolder.asFile(context, it) } ?: return null
        if (!DriveCopy.meets(tier, saved.extension, DriveCopy.kbpsOf(saved.length(), song.durationMs))) return null
        if (!DriveSongs.phoneHasRoomFor(context, saved.length())) return null
        val file = DriveSongFile.of(context, song, saved.extension) { saved.copyTo(it) }
        return Found(file, source.providerId, source.format, fetched = false)
    }

    private fun cached(context: Context, song: SongsModel, tier: String): Found? {
        val copy = CachedSong.find(context, song, tier) { mayComeFrom(context, song, it) } ?: return null
        if (!DriveSongs.phoneHasRoomFor(context, copy.bytes)) return null
        return Found(DriveSongFile.of(context, copy, song), copy.provider, copy.quality, fetched = false)
    }

    /**
     * Gets [song] from its sources. Throws with the reason when none has it. Without a listener who
     * waits, a compressed file is only taken for a lossless quality once every lossless source has
     * said that it does not have the song, and not because one of them is busy.
     */
    private suspend fun fetched(context: Context, song: SongsModel, wish: DriveWish, step: (DownloadStep) -> Unit, progress: (Float) -> Unit): Found {
        val strict = !wish.followed && PluginRoutes.isLosslessTier(wish.tier)
        if (!wish.chosen) {
            // Such a copy is there to be played, which one of a source that is switched off for the song is not.
            val off = PluginRoutes.switchedOffFor(context, song)
            return fetched(context, song, wish, strict || wish.losslessOnly, { takes(it) && it !in off }, step, progress)
        }
        if (!strict) return fetched(context, song, wish, wish.losslessOnly, ::takes, step, progress)
        if (losslessSource(context) == null) return fetched(context, song, wish, false, ::takes, step, progress)
        return try {
            fetched(context, song, wish, true, ::takes, step, progress)
        } catch (_: NobodyHasSong) {
            val compressed = PluginRoutes.lossySourceIds()
            fetched(context, song, wish, false, { takes(it) && it in compressed }, step, progress)
        }
    }

    private suspend fun fetched(
        context: Context,
        song: SongsModel,
        wish: DriveWish,
        losslessOnly: Boolean,
        accepts: (providerId: String) -> Boolean,
        step: (DownloadStep) -> Unit,
        progress: (Float) -> Unit,
    ): Found {
        val bridge = ProviderBridge.current() as? PluginProviderBridge ?: throw IOException(DownloadRules.message(DownloadRules.Failure.UNAVAILABLE))
        val earlier = EarlierAnswers()
        suspend fun fetch() = bridge.fetchFile(
            context, song, wish.tier, losslessOnly, accepts, wish.only, waits = wish.followed, step, earlier,
            alone = wish.followed && !board.inList(song.url),
        ) { came, all -> if (all > 0L) progress(came.toFloat() / all) }
        val outcome: DownloadOutcome = (if (wish.followed) fetch() else betweenStarts(::fetch)).getOrThrow()
        val came = outcome.stagingFile ?: throw IOException("The download didn't finish.")
        try {
            val container = outcome.metadata.container?.ifBlank { null } ?: "m4a"
            val file = DriveSongFile.of(context, song, container) { target ->
                if (!came.renameTo(target)) came.copyTo(target)
            }
            return Found(file, outcome.providerId, outcome.metadata.qualityLabel.orEmpty(), fetched = true)
        } catch (error: IOException) {
            // The system's own text is not for the listener.
            throw IOException(DownloadRules.message(DownloadRules.Failure.SAVE_FAILED), error)
        } finally {
            came.delete()
        }
    }

    /** Puts one [song] into Drive from its menu; the page that connects Drive opens first when it has to. */
    @JvmStatic
    fun download(context: Context, song: SongsModel) {
        if (!Drive.connected(context)) return DriveActivity.open(context)
        save(context, song) { ok -> if (!ok) failure(song.url)?.let { AppNotice.error(Lang.t(it)) } }
    }

    /**
     * Opens the download sheet for the list [name] of [songs], which go to Drive; the page that connects
     * Drive opens first when it has to. A list with a [kind] and an [id] can be kept in Drive. One that is
     * still being read is not [whole] (see [DownloadPanel.follow]).
     */
    @JvmStatic
    @JvmOverloads
    fun show(context: Context, songs: List<SongsModel>, kind: String?, id: String?, name: String, cover: String, whole: Boolean = true) {
        if (!Drive.connected(context)) return DriveActivity.open(context)
        val sent = songs.filter(::hasPlace)
        if (sent.isEmpty()) return AppNotice.error(Lang.t("Nothing to send"))
        DownloadPanel.show(this, context, sent, null, kind, id, name, cover, name, whole)
    }

    /** Takes one [song] out of Drive again. */
    @JvmStatic
    fun takeOut(context: Context, song: SongsModel) = remove(context, listOf(song)) {}
}
