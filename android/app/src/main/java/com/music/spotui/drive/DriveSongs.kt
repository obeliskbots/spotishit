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
import android.content.SharedPreferences
import android.util.Log
import com.music.spotui.cache.CachedSongIndex
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.cache.CachedSong
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.update.NetworkNotice
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source

/**
 * Keeps the songs that take long to start in Google Drive, within the space the listener gives them,
 * so that they play at once the next time.
 *
 * Only complete copies from the playback cache are sent. Every extension takes part ([takes]);
 * [DriveWishes] has the songs that played compressed because their lossless source was slow or took
 * no requests, which are fetched from another source instead.
 */
internal object DriveSongs {
    private const val TAG = "SpotishitDrive"
    private const val SONG = "song"
    private const val TRACK = "track"
    private const val CHOSEN = "chosen"
    private const val ASSET = "asset"

    /** The list is read from Drive again after this time, for songs that other phones sent. */
    private const val LIST_MS = 24L * 60L * 60L * 1000L

    /** For a song without room the use of the account is read again after this time; the listener may have made room. */
    private const val SPACE_MS = 60L * 1000L

    /** Space in the account that songs never use, because mail and photos share it. */
    const val SPARE = DriveStore.GB

    /** Folders that were moved or removed in Drive are noticed after this time. */
    private const val FOLDERS_MS = 10L * 60L * 1000L

    /** Free storage a phone needs next to the two copies of a song that are made while it is sent. */
    private const val PHONE_SPARE = 200_000_000L

    /** The most bytes that the name and the value of a property of a file may have together. */
    private const val MARK_BYTES = 124

    private const val REMOVED_AT_ONCE = 20

    private var listedAt = 0L

    /** When the use of the account was read last. */
    private var spaceAt = 0L

    /** The most songs that are sent at once. */
    private const val SENT_AT_ONCE = 3
    private val sending = Semaphore(SENT_AT_ONCE, true)

    /**
     * Held while a song gets its place in Drive and in the list of songs, which is done for one after the
     * other, so that the room is not given away twice and no folder is made twice.
     */
    private val placing = Any()

    /** The pauses before a song is sent again whose way to Drive broke off; shorter in tests. */
    internal var againMs = longArrayOf(2_000L, 8_000L, 20_000L, 40_000L)

    /** The bytes of the songs on their way, whose room is taken. */
    @Volatile
    private var takenRoom = 0L
    private var folders: DriveFolders? = null
    private var foldersAt = 0L

    /** Whether songs of [provider] may be kept in Drive. Every extension takes part. */
    fun takes(provider: String): Boolean = provider.isNotBlank()

    /**
     * The lossless sources that a copy of [song] can come from which is only there to be played. A copy
     * of a source that the listener switched off for the song would not be.
     */
    fun losslessSources(context: Context, song: SongsModel, tier: String): List<String> =
        PluginRoutes.losslessDownloadSources(tier).filter(::takes) - PluginRoutes.switchedOffFor(context, song)

    /**
     * How long it takes until the first source that may have [song] as [wish] says, and that had too many
     * requests, is asked again, or 0 when none pauses.
     */
    fun sourcePauseMs(context: Context, song: SongsModel, wish: DriveWish): Long {
        val sources = PluginRoutes.host()?.dispatcher ?: return 0L
        val asked = if (!wish.chosen && PluginRoutes.isLosslessTier(wish.tier)) losslessSources(context, song, wish.tier) else PluginRoutes.savingSourceIds().filter(::takes)
        return asked.map(sources::rateLimitRemainingMs).filter { it > 0L }.minOrNull() ?: 0L
    }

    /**
     * Notes that the listener waited [ms] until [provider] played the song [trackId], or went on with it.
     * On a poor connection every source takes long, which says nothing about this one.
     */
    fun waited(context: Context, trackId: String, provider: String, ms: Long) {
        if (ms < SlowSources.SLOW_MS || !Drive.connected(context) || NetworkNotice.isPoorOrOffline(context)) return
        if (!takes(provider)) return DriveWishes.waited(trackId, ms)
        waits(context).run { edit().putLong(trackId, maxOf(ms, getLong(trackId, 0L))).apply() }
    }

    /** Notes that [provider] played [song] for a while. One of a slow source goes to Drive also when it was prepared ahead. */
    fun songPlayed(context: Context, song: SongsModel, provider: String) {
        val waits = waits(context)
        if (!takes(provider) || waits.contains(song.spotifyTrackId)) return
        val usualMs = SlowSources.usualWaitMs(context, provider)
        if (usualMs > 0L) waits.edit().putLong(song.spotifyTrackId, usualMs).apply()
    }

    /** Whether the phone holds a whole song for Drive that its source was slow with. */
    fun slowOneWaits(context: Context): Boolean = waiting(context).isNotEmpty()

    /**
     * Whether the phone holds [song], which its source was slow with, as far as it was played, which is
     * [heardMs], but not to its end.
     */
    fun holdsPart(context: Context, song: SongsModel, heardMs: Long): Boolean {
        if (!waits(context).contains(song.spotifyTrackId)) return false
        return PlaybackCache.cache(context).keys.any { key ->
            song.spotifyTrackId in key && PlaybackCache.nameOf(key)?.provider?.let(::takes) == true &&
                !PlaybackCache.isFullyCached(context, key) &&
                PlaybackCache.cachedPrefixBytes(context, key) * song.durationMs >= PlaybackCache.contentLength(context, key) * heardMs
        }
    }

    /** Whether the phone plays [song] without any source, because it is downloaded or lies in the cache as a whole. */
    fun onPhone(context: Context, song: SongsModel): Boolean =
        savedPlaybackPath(context, song, song.url) != null || PlaybackCache.cache(context).keys.any { key ->
            song.spotifyTrackId in key && PlaybackCache.nameOf(key) != null && PlaybackCache.isFullyCached(context, key)
        }

    /** Sends the played songs that took long to start and that Drive does not hold yet, the most useful first. Blocking. */
    fun send(context: Context, api: DriveApi, stopped: () -> Boolean) {
        if (System.currentTimeMillis() - listedAt > LIST_MS) refresh(context, api)
        val waits = waits(context)
        val tried = HashSet<String>()
        while (true) {
            if (stopped() || !DriveStore.now(context).run { connected && keepsSongs }) return
            // Looked up anew each time, because the listener goes on playing meanwhile.
            val (name, song) = waiting(context)
                .filter { (name, _) -> name.key !in tried }
                .maxByOrNull { (name, _) -> DriveCopy.worth(name.trackId, waits.getLong(name.trackId, 0L)) } ?: break
            tried += name.key
            val bytes = PlaybackCache.contentLength(context, name.key)
            val order = DriveOrder(name, song, PlaybackCache.streamQualityLabel(context, name.key).orEmpty(), waits.getLong(name.trackId, 0L))
            // Asked before the song is copied out of the cache, which would be for nothing after every played song.
            if (!hasRoomFor(context, api, bytes, order.worth)) return
            // One that the listener is sending meanwhile needs no second copy.
            DriveDownloads.ifNotOnItsWay(song) {
                if (sentAlready(context, api, name)) continue
                if (!phoneHasRoomFor(context, bytes)) return
                try {
                    val file = fromCache(context, name.key, song) ?: continue
                    val copy = file.use {
                        DriveDownloads.byItself(song) {
                            DriveDownloads.board.work(song.url, DownloadBoard.Work.Sending)
                            put(context, api, order, it, stopped) { share -> DriveDownloads.board.progress(song.url, share) }
                        }
                    }
                    if (copy == null) return
                } catch (error: RuntimeException) {
                    // A song that cannot be read does not keep the others from being sent.
                    Log.w(TAG, "'${song.title}' not sent", error)
                }
            }
        }
        forgetLostOnes(context, waits)
    }

    /** Drops the songs from [waits] that the cache let go of meanwhile. */
    private fun forgetLostOnes(context: Context, waits: SharedPreferences) {
        val cached = PlaybackCache.cache(context).keys.mapNotNullTo(HashSet()) { PlaybackCache.nameOf(it)?.trackId }
        val lost = waits.all.keys - cached
        if (lost.isNotEmpty()) waits.edit().apply { lost.forEach(::remove) }.apply()
    }

    /** The complete cached songs that their source was slow with and that Drive could hold and does not. */
    private fun waiting(context: Context): List<Pair<PlaybackCache.CopyName, SongsModel>> {
        val slow = waits(context).all.keys
        if (slow.isEmpty()) return emptyList()
        val played = CachedSongIndex.all(context).associateBy { it.spotifyTrackId }
        return PlaybackCache.cache(context).keys
            .mapNotNull(PlaybackCache::nameOf)
            .filter { takes(it.provider) && it.trackId in slow && it.trackId in played && it.trackId.length == 22 }
            .filter { !held(context, it) }
            .filter { PlaybackCache.isFullyCached(context, it.key) && !DriveLeftOut.contains(context, it.trackId) }
            .distinctBy { it.trackId to it.tier }
            .map { it to played.getValue(it.trackId) }
    }

    /**
     * Whether Drive holds the song [name] although the list on this phone does not say so: another
     * phone sent it since the list was read, or the answer to its upload was lost.
     */
    private fun sentAlready(context: Context, api: DriveApi, name: PlaybackCache.CopyName): Boolean {
        lookFor(context, api, name.trackId)
        return held(context, name)
    }

    /** Adds the copies of the song [trackId] that Drive holds to the list on this phone. Blocking. */
    fun lookFor(context: Context, api: DriveApi, trackId: String) {
        val known = DriveCopies.all(context).mapTo(HashSet(), DriveCopy::file)
        for (copy in api.list(SONG, TRACK, trackId).mapNotNull(::copyOf)) if (copy.file !in known) DriveCopies.add(context, copy)
    }

    /** Whether the list on this phone has a copy that plays in place of [name]. */
    private fun held(context: Context, name: PlaybackCache.CopyName): Boolean =
        DriveCopies.of(context, name.trackId).any { it.chosen || it.name.tier == name.tier || it.meets(name.tier) }

    /** Whether the phone can make the copies of a song of [bytes] that sending it takes. */
    fun phoneHasRoomFor(context: Context, bytes: Long): Boolean = context.cacheDir.usableSpace >= 2 * bytes + PHONE_SPARE

    /** The complete cached stream [key] of [song] as a file, or null when the cache let go of it. */
    private fun fromCache(context: Context, key: String, song: SongsModel): DriveSongFile? =
        CachedSong.of(context, key)?.let { DriveSongFile.of(context, it, song) }

    /**
     * Sends [file] as [order] says, in place of the copies it makes needless, and tells [progress] the
     * share that was sent. Null when the space the listener allows is taken by songs worth more. Drive
     * does not keep a song that the listener took out since it was asked for. Blocking.
     */
    fun put(
        context: Context,
        api: DriveApi,
        order: DriveOrder,
        file: DriveSongFile,
        stopped: () -> Boolean,
        progress: (Float) -> Unit = {},
    ): DriveCopy? {
        while (!sending.tryAcquire(200L, TimeUnit.MILLISECONDS)) if (stopped()) throw IOException("Stopped")
        val room = Room(file.file.length())
        try {
            val name = order.name
            // The file differs from the stream it was made of, so its bytes get a name of their own in the cache.
            val own = PlaybackCache.CopyName(name.provider, name.tier, name.trackId, name.rules, OWN_ASSET + UUID.randomUUID().toString().take(12))
            val label = synchronized(placing) {
                if (!makeRoom(context, api, room.bytes, order.worth)) return null
                room.take()
                file.label(order.song, marks(own, order, file.container), folders(api))
            }
            val sent = try {
                delivered(api, label, Bytes(file.file, stopped, progress), stopped)
            } catch (error: DriveException) {
                // The folder may have been removed in Drive.
                if (error.reason == DriveException.Reason.GONE) synchronized(placing) { folders = null }
                // The next songs are then not made ready for nothing.
                if (error.reason == DriveException.Reason.FULL) {
                    // The refusal is what the listener is told, also when this question fails.
                    try {
                        readSpace(context, api)
                    } catch (unanswered: IOException) {
                        error.addSuppressed(unanswered)
                    }
                }
                throw error
            }
            if (!Drive.connected(context)) throw IOException("Disconnected")
            val copy = copyOf(sent) ?: throw IOException("Drive lost the marks of the song")
            val earlier = synchronized(placing) {
                if (DriveLeftOut.contains(context, name.trackId, since = order.askedAt)) {
                    api.delete(copy.file)
                    return copy
                }
                val held = if (order.chosen) DriveCopies.of(context, name.trackId) else DriveCopies.of(context, name.trackId, name.tier)
                DriveCopies.add(context, copy)
                room.giveBack()
                held
            }
            DriveStreams.keepOpening(context, copy, file)
            try {
                remove(context, api, earlier)
            } catch (error: IOException) {
                // The new copy counts all the same. The earlier one goes when the song is taken out.
                Log.w(TAG, "an earlier copy of '${order.song.title}' stays: ${error.message}")
            }
            waits(context).edit().remove(name.trackId).apply()
            Log.i(TAG, "sent '${order.song.title}' (${sent.bytes / 1_000} KB)")
            return copy
        } finally {
            room.giveBack()
            sending.release()
        }
    }

    /**
     * Sends the file [label] with the bytes [body], and again after a pause when the connection broke
     * off or the service failed, so that the song is not fetched from its source once more. Drive may
     * have the file although its answer was lost, so it is asked for that first.
     */
    private fun delivered(api: DriveApi, label: DriveLabel, body: RequestBody, stopped: () -> Boolean): DriveFile {
        var tries = 0
        while (true) {
            try {
                if (tries > 0) api.list(SONG, ASSET, label.marks.getValue(ASSET)).firstOrNull()?.let { return it }
                return api.send(label, body)
            } catch (error: IOException) {
                val passes = error !is DriveException || error.reason == DriveException.Reason.FAILING
                if (!passes || tries == againMs.size || stopped()) throw error
                Log.w(TAG, "'${label.name}' is sent again: ${error.message}")
            }
            var left = againMs[tries++]
            while (left > 0L) {
                if (stopped()) throw IOException("Stopped")
                Thread.sleep(minOf(left, 200L))
                left -= 200L
            }
        }
    }

    /** The room for a song of [bytes], which is taken from the time the song is let in until it is in the list. */
    private class Room(val bytes: Long) {
        private var taken = false

        fun take() = synchronized(placing) {
            takenRoom += bytes
            taken = true
        }

        fun giveBack() = synchronized(placing) {
            if (taken) takenRoom -= bytes
            taken = false
        }
    }

    private fun folders(api: DriveApi): DriveFolders {
        val now = System.currentTimeMillis()
        folders?.takeIf { now - foldersAt < FOLDERS_MS }?.let { return it }
        foldersAt = now
        return DriveFolders(api).also { folders = it }
    }

    /** Makes the song [copy], which came to Drive by itself, one that the listener chose. Blocking. */
    fun choose(context: Context, api: DriveApi, copy: DriveCopy) {
        if (copy.chosen) return
        val marked = copyOf(api.mark(copy.file, mapOf(CHOSEN to "1"))) ?: return
        DriveCopies.exchange(context, copy, marked)
    }

    private fun marks(name: PlaybackCache.CopyName, order: DriveOrder, container: String) = mapOf(
        DriveApi.KIND to SONG,
        TRACK to name.trackId,
        "source" to name.provider,
        "tier" to name.tier,
        "rules" to name.rules,
        ASSET to name.asset,
        "container" to container,
        "quality" to order.quality,
        "ms" to "${order.song.durationMs}",
        "explicit" to if (order.song.explicit) "1" else "",
        "waited" to if (order.waited > 0L) "${order.waited}" else "",
        "cover" to order.song.coverUri,
        CHOSEN to if (order.chosen) "1" else "",
    ).filter { (mark, value) -> value.isNotEmpty() && (mark + value).toByteArray().size <= MARK_BYTES }

    /** Whether [makeRoom] will find room for a song of [bytes]. Blocking. */
    fun hasRoomFor(context: Context, api: DriveApi, bytes: Long, worth: Double): Boolean = leavingFor(context, api, bytes, worth) != null

    /**
     * Makes room for a song of [bytes] within the space the listener allows, by removing songs that
     * are worth less than [worth]. False when it does not fit.
     */
    private fun makeRoom(context: Context, api: DriveApi, bytes: Long, worth: Double): Boolean {
        remove(context, api, leavingFor(context, api, bytes, worth) ?: return false)
        return true
    }

    /** The copies that give way to a song of [bytes], or null when it does not fit. */
    private fun leavingFor(context: Context, api: DriveApi, bytes: Long, worth: Double): List<DriveCopy>? {
        fun leaving() = DriveStore.now(context).let { leaving(DriveCopies.all(context), it.songBytes + takenRoom + bytes - it.sendingRoom, worth, DriveCopy::worth) }
        leaving()?.let { return it }
        if (System.currentTimeMillis() - spaceAt < SPACE_MS) return null
        readSpace(context, api)
        return leaving()
    }

    /** Removes the songs worth least until the others fit into the space the listener allows. Blocking. */
    fun shrink(context: Context, api: DriveApi) {
        val held = DriveCopies.all(context)
        val tooMuch = held.sumOf(DriveCopy::bytes) - DriveStore.now(context).allowed
        remove(context, api, leaving(held, tooMuch, Double.MAX_VALUE, DriveCopy::worth).orEmpty())
        readSpace(context, api)
    }

    /**
     * The copies of [held] to remove so that [tooMuch] bytes become free, those worth least first,
     * or null when that takes a song worth as much as the new one with its [value].
     */
    fun leaving(held: List<DriveCopy>, tooMuch: Long, value: Double, valueOf: (DriveCopy) -> Double): List<DriveCopy>? {
        if (tooMuch <= 0L) return emptyList()
        val out = ArrayList<DriveCopy>()
        var missing = tooMuch
        for ((copy, worth) in held.map { it to valueOf(it) }.sortedBy { it.second }) {
            if (missing <= 0L) break
            if (worth >= value) return null
            out += copy
            missing -= copy.bytes
        }
        return out.takeIf { missing <= 0L }
    }

    /**
     * Reads the list of songs and the state of the account from Drive. A song whose file is gone was
     * removed there by the listener, so it is not sent again until it is played again. Blocking.
     */
    fun refresh(context: Context, api: DriveApi) {
        val before = DriveCopies.all(context).mapTo(HashSet(), DriveCopy::file)
        val listed = api.list(SONG).mapNotNull(::copyOf)
        val files = listed.mapTo(HashSet(), DriveCopy::file)
        // A song that was sent while the list was read may not be in it.
        val (gone, sent) = DriveCopies.all(context).filter { it.file !in files }.partition { it.file in before }
        DriveLeftOut.add(context, gone.map { it.name.trackId })
        DriveCopies.replace(context, listed + sent)
        DriveStreams.askAgain()
        readSpace(context, api)
        listedAt = System.currentTimeMillis()
    }

    /** Reads how much of the account is used. */
    private fun readSpace(context: Context, api: DriveApi) {
        val account = api.account()
        spaceAt = System.currentTimeMillis()
        DriveStore.update(context) { it.copy(used = account.used, limit = account.limit) }
    }

    private fun copyOf(file: DriveFile): DriveCopy? {
        val marks = file.marks
        val track = marks[TRACK] ?: return null
        // The first lines of the description, as [DriveSongFile] wrote them.
        val about = file.description.split('\n')
        return DriveCopy(
            file = file.id,
            name = PlaybackCache.CopyName(
                provider = marks["source"] ?: return null,
                tier = marks["tier"] ?: return null,
                trackId = track,
                rules = marks["rules"].orEmpty(),
                asset = marks[ASSET] ?: return null,
            ),
            song = DriveCopies.song(
                trackId = track,
                title = about[0].ifBlank { file.name.substringBeforeLast('.') },
                artists = about.getOrElse(1) { "" },
                album = about.getOrElse(2) { "" },
                cover = marks["cover"].orEmpty(),
                durationMs = marks["ms"]?.toIntOrNull() ?: 0,
                explicit = marks["explicit"] == "1",
            ),
            bytes = file.bytes,
            container = marks["container"] ?: "m4a",
            quality = marks["quality"].orEmpty(),
            waitedMs = marks["waited"]?.toLongOrNull() ?: 0L,
            sentAt = runCatching { Instant.parse(file.changedAt).toEpochMilli() }.getOrDefault(0L),
            chosen = marks[CHOSEN] == "1",
        )
    }

    /** Removes the songs [copies] from Drive at the listener's wish. Blocking. */
    fun discard(context: Context, api: DriveApi, copies: List<DriveCopy>) {
        // Noted before, so that a better copy that arrives meanwhile is not kept.
        DriveLeftOut.add(context, copies.map { it.name.trackId })
        remove(context, api, copies)
        readSpace(context, api)
    }

    /**
     * Removes [copies] from Drive. The list on this phone, which is one file, is written after every
     * [REMOVED_AT_ONCE] of them and when one could not be removed.
     */
    private fun remove(context: Context, api: DriveApi, copies: List<DriveCopy>) {
        for (part in copies.chunked(REMOVED_AT_ONCE)) {
            val gone = ArrayList<DriveCopy>(part.size)
            try {
                for (copy in part) {
                    api.delete(copy.file)
                    gone += copy
                }
            } finally {
                DriveCopies.remove(context, gone)
            }
        }
    }

    /** Forgets the songs on this phone; they stay in Drive. */
    fun forget(context: Context) {
        listedAt = 0L
        spaceAt = 0L
        folders = null
        DriveCopies.forget(context)
        DriveLeftOut.clear(context)
        DriveWishes.clear(context)
        waits(context).edit().clear().apply()
    }

    /** How long the listener waited for each song that is not in Drive yet. */
    private fun waits(context: Context) = context.getSharedPreferences("spotishit_drive_waits", Context.MODE_PRIVATE)

    /** Whether the cache [key] names bytes that only Drive has. */
    fun owns(key: String): Boolean = PlaybackCache.nameOf(key)?.asset?.startsWith(OWN_ASSET) == true

    private const val OWN_ASSET = "drive-"

    /** The bytes of [file], read while they are sent. */
    private class Bytes(
        private val file: File,
        private val stopped: () -> Boolean,
        private val progress: (Float) -> Unit,
    ) : RequestBody() {
        private val length = file.length()

        override fun contentType(): MediaType = DriveCopy.mimeOf(file.extension).toMediaType()

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) = file.source().use { source ->
            var sent = 0L
            while (true) {
                val read = source.read(sink.buffer, PIECE)
                if (read < 0L) break
                if (stopped()) throw IOException("Stopped")
                sink.emitCompleteSegments()
                sent += read
                progress(sent.toFloat() / length)
            }
        }

        private companion object {
            const val PIECE = 64L * 1024L
        }
    }
}

/**
 * A song that is to be sent: [name] says where its audio came from, [quality] what the source called
 * its quality and [waited] how long the listener once waited for it. The listener asked for a [chosen]
 * one by hand. [askedAt] is when the song was asked for, before its audio was fetched.
 */
internal class DriveOrder(
    val name: PlaybackCache.CopyName,
    val song: SongsModel,
    val quality: String,
    val waited: Long = 0L,
    val chosen: Boolean = false,
    val askedAt: Long = System.currentTimeMillis(),
) {
    val worth: Double get() = if (chosen) DriveCopy.CHOSEN_WORTH else DriveCopy.worth(name.trackId, waited)
}

/** The songs that the listener removed from Drive. Each stays out until it is played again. */
internal object DriveLeftOut {
    fun add(context: Context, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        val edit = prefs(context).edit()
        val now = System.currentTimeMillis()
        for (id in trackIds) edit.putLong(id, now)
        edit.apply()
    }

    fun contains(context: Context, trackId: String): Boolean {
        val removedAt = prefs(context).getLong(trackId, 0L)
        return removedAt > 0L && ListeningSignals.lastPlayed(trackId) <= removedAt
    }

    /** Whether the listener removed the song at the time [since] or later. */
    fun contains(context: Context, trackId: String, since: Long): Boolean = prefs(context).getLong(trackId, 0L) >= since

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    private fun prefs(context: Context) = context.getSharedPreferences("spotishit_drive_left_out", Context.MODE_PRIVATE)
}
