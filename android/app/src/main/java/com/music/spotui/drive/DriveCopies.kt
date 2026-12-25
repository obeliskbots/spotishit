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
import com.music.spotui.cache.ListeningSignals
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.AtomicFiles
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.DownloadSources.Source
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * One song in Google Drive. [name] says which source it came from and for which quality it was
 * asked; [file] is its file in Drive, [container] the kind of file and [quality] what its source
 * called the quality. [waitedMs] is how long the listener once waited for the source. A copy that
 * the listener put there by hand is [chosen]: it is never removed to make room and usually plays
 * before every source (see [playsFirst]).
 */
internal class DriveCopy(
    val file: String,
    val name: PlaybackCache.CopyName,
    val song: SongsModel,
    val bytes: Long,
    val container: String,
    val quality: String,
    val waitedMs: Long,
    val sentAt: Long,
    val chosen: Boolean = false,
) {
    val mime: String get() = mimeOf(container)
    val kbps: Long get() = kbpsOf(bytes, song.durationMs)
    val lossless: Boolean get() = losslessOf(container, kbps)

    /** Whether the copy is as good as the quality [tier] asks for. */
    fun meets(tier: String): Boolean = meets(tier, container, kbps)

    /**
     * Whether the copy plays before every source when the quality [tier] is wanted: one that is as good,
     * and one that the listener put there. Only when that was meant to be lossless and no source for
     * Drive had it so, the sources that may have the song lossless are asked first.
     */
    fun playsFirst(tier: String): Boolean {
        val fellShort = ProviderDefaults.isLosslessTier(name.tier) && !lossless
        return meets(tier) || (chosen && !(fellShort && ProviderDefaults.isLosslessTier(tier)))
    }

    /**
     * Whether the copy still holds the right recording. Copies are left out when the rules by which
     * their source finds songs were improved since; one that the listener chose stays.
     */
    val usable: Boolean get() = chosen || PlaybackCache.isCurrent(name.provider, name.rules)

    /** The source the copy came from. */
    val source: String get() = DownloadSources.nameOf(name.provider)

    /** What the audio is, in the form in which a download is described. */
    val audio: Source get() = formatOf(container, quality, kbps)

    /** What the copy is worth to the listener: how often the song is played and how slow its source is. */
    fun worth(): Double = if (chosen) CHOSEN_WORTH else worth(name.trackId, waitedMs)

    companion object {
        private val LOSSLESS = setOf("flac", "wav")
        private const val LOSSLESS_KBPS = 450L
        private const val USUAL_LOSSLESS_KBPS = 900

        /** What a copy that the listener chose is worth: more than any other. */
        const val CHOSEN_WORTH = 1e9

        fun worth(trackId: String, waitedMs: Long): Double =
            ListeningSignals.affinityFast(trackId) + minOf(waitedMs / 2_000.0, 3.0)

        private val KBPS = Regex("(\\d+) ?kbps", RegexOption.IGNORE_CASE)
        private val BITS = Regex("(\\d+)[ -]?bit", RegexOption.IGNORE_CASE)
        private val KHZ = Regex("(\\d+(?:\\.\\d+)?) ?kHz", RegexOption.IGNORE_CASE)

        /** About how large a song of [durationMs] is in the quality [tier]. */
        fun usualBytes(tier: String, durationMs: Int): Long =
            durationMs / 8L * if (ProviderDefaults.isLosslessTier(tier)) USUAL_LOSSLESS_KBPS else tier.toIntOrNull() ?: 0

        fun kbpsOf(bytes: Long, durationMs: Int): Long = if (durationMs > 0) bytes * 8L / durationMs else 0L

        /** Whether a file with [kbps] on average, or 0 when that is not known, is as good as [tier] asks for. */
        fun meets(tier: String, container: String, kbps: Long): Boolean {
            if (ProviderDefaults.isLosslessTier(tier)) return losslessOf(container, kbps)
            val wanted = tier.toIntOrNull() ?: return true
            return kbps == 0L || kbps >= wanted * 3 / 4
        }

        /** Whether the audio of a file is lossless; the files in MP4 are told by their size. */
        private fun losslessOf(container: String, kbps: Long) = container in LOSSLESS || kbps >= LOSSLESS_KBPS

        /**
         * The format of a file with [kbps] on average whose source called its quality [quality], as
         * the Downloaded page writes it, for example "FLAC 24-bit · 48 kHz".
         */
        fun formatOf(container: String, quality: String, kbps: Long): Source {
            val lossless = losslessOf(container, kbps)
            return Source(
                providerId = "",
                name = "",
                codec = if (lossless && container == "m4a") "alac" else container,
                container = container,
                bitDepth = (BITS.numberIn(quality) ?: 0).toInt(),
                sampleRateHz = ((KHZ.numberIn(quality) ?: 0.0) * 1_000).toInt(),
                kbps = if (lossless) 0 else (KBPS.numberIn(quality) ?: kbps).toInt(),
                lossless = lossless,
                savedAt = 0L,
            )
        }

        /** What a source would say of a file of [bytes] with [kbps] on average, whose quality is called [quality]. */
        fun metadataOf(container: String, quality: String, bytes: Long, kbps: Long): AudioMetadata {
            val audio = formatOf(container, quality, kbps)
            return AudioMetadata(
                mimeType = mimeOf(container),
                container = container,
                codec = audio.codec,
                bitrateKbps = audio.kbps,
                bitDepth = audio.bitDepth,
                sampleRateHz = audio.sampleRateHz,
                qualityLabel = quality.ifEmpty { "Cached" },
                lossless = audio.lossless,
                contentLengthBytes = bytes,
            )
        }

        private fun Regex.numberIn(text: String): Double? = find(text)?.groupValues?.get(1)?.toDoubleOrNull()

        fun mimeOf(container: String): String = when (container.lowercase()) {
            "flac" -> "audio/flac"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            "webm" -> "audio/webm"
            else -> "audio/mp4"
        }
    }
}

/**
 * The list of the songs in Google Drive as the phone keeps it (`files/drive-songs.tsv`), so whether
 * a song is there is known without a request, also offline.
 */
internal object DriveCopies {
    private const val FILE = "drive-songs.tsv"
    private const val FIELDS = 18

    /**
     * The copies by the Spotify id of their song; null until the list was read. Changed under the
     * lock of this object, read by [hasNone] without it.
     */
    @Volatile
    private var copies: ConcurrentHashMap<String, List<DriveCopy>>? = null

    /** Every copy, the newest first. */
    @Synchronized
    fun all(context: Context): List<DriveCopy> = held(context).values.flatten().sortedByDescending(DriveCopy::sentAt)

    /** True when Drive is known to hold no copy of the song [trackId]. Never waits for a file. */
    fun hasNone(context: Context, trackId: String): Boolean =
        !DriveStore.now(context).connected || copies?.containsKey(trackId) == false

    /** The usable copies of the song [trackId] in any quality, when Drive is connected. */
    @Synchronized
    fun of(context: Context, trackId: String): List<DriveCopy> =
        if (!DriveStore.now(context).connected) emptyList() else held(context)[trackId].orEmpty().filter(DriveCopy::usable)

    /**
     * The copies of the song [trackId] for the quality [tier], when Drive is connected, those that
     * were asked for in that quality first. A lossless file serves Lossless whatever was asked for.
     */
    @Synchronized
    fun of(context: Context, trackId: String, tier: String): List<DriveCopy> =
        if (!DriveStore.now(context).connected) emptyList()
        else held(context)[trackId].orEmpty()
            .filter { it.name.tier == tier || tier == PluginContract.Quality.LOSSLESS && it.lossless }
            .sortedByDescending { it.name.tier == tier }

    /** The copy whose bytes the playback cache stores under [key], when Drive is connected. */
    fun under(context: Context, key: String): DriveCopy? {
        val name = PlaybackCache.nameOf(key) ?: return null
        return of(context, name.trackId, name.tier).firstOrNull { it.name.key == key }
    }

    @Synchronized
    fun add(context: Context, copy: DriveCopy) {
        val all = held(context)
        all[copy.name.trackId] = listOf(copy) + all[copy.name.trackId].orEmpty()
        store(context)
    }

    @Synchronized
    fun remove(context: Context, gone: List<DriveCopy>) {
        if (gone.isEmpty()) return
        val all = held(context)
        val files = gone.mapTo(HashSet(), DriveCopy::file)
        for (trackId in gone.mapTo(HashSet()) { it.name.trackId }) {
            val rest = all[trackId].orEmpty().filter { it.file !in files }
            if (rest.isEmpty()) all.remove(trackId) else all[trackId] = rest
        }
        store(context)
    }

    /** Puts [new] in the place of [old]. The song is in Drive all the time for whoever asks meanwhile. */
    @Synchronized
    fun exchange(context: Context, old: DriveCopy, new: DriveCopy) {
        val all = held(context)
        all[new.name.trackId] = all[new.name.trackId].orEmpty().filter { it.file != old.file } + new
        store(context)
    }

    @Synchronized
    fun replace(context: Context, listed: List<DriveCopy>) {
        copies = listed.sortedByDescending(DriveCopy::sentAt).groupBy { it.name.trackId }.toMap(ConcurrentHashMap())
        store(context)
    }

    /** Forgets the list on this phone; the songs stay in Drive. */
    @Synchronized
    fun forget(context: Context) {
        copies = ConcurrentHashMap()
        file(context).delete()
    }

    private fun held(context: Context): ConcurrentHashMap<String, List<DriveCopy>> = copies ?: runCatching {
        file(context).useLines { lines -> lines.mapNotNull(::parse).groupBy { it.name.trackId } }
            .toMap(ConcurrentHashMap())
    }.getOrDefault(ConcurrentHashMap()).also { copies = it }

    private fun store(context: Context) {
        val all = held(context).values.flatten()
        AtomicFiles.writeText(file(context), all.joinToString("\n", transform = ::line))
        val bytes = all.sumOf(DriveCopy::bytes)
        DriveStore.update(context) {
            it.copy(songs = all.size, songBytes = bytes, used = (it.used + bytes - it.songBytes).coerceAtLeast(0L))
        }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    internal fun line(copy: DriveCopy): String = with(copy) {
        listOf(
            file, name.trackId, name.provider, name.tier, name.rules, name.asset, bytes, container, quality, waitedMs, sentAt,
            song.title, song.singer, song.album, song.coverUri, song.durationMs, song.explicit, chosen,
        ).joinToString("\t") { it.toString().replace('\t', ' ').replace('\n', ' ') }
    }

    internal fun parse(line: String): DriveCopy? {
        val p = line.split('\t')
        // Versions before 2.3 did not write the last field.
        if (p.size !in FIELDS - 1..FIELDS) return null
        return DriveCopy(
            file = p[0],
            name = PlaybackCache.CopyName(provider = p[2], tier = p[3], trackId = p[1], rules = p[4], asset = p[5]),
            song = song(p[1], p[11], p[12], p[13], p[14], p[15].toIntOrNull() ?: 0, p[16].toBoolean()),
            bytes = p[6].toLongOrNull() ?: return null,
            container = p[7],
            quality = p[8],
            waitedMs = p[9].toLongOrNull() ?: 0L,
            sentAt = p[10].toLongOrNull() ?: 0L,
            chosen = p.getOrNull(17).toBoolean(),
        )
    }

    /** The song [trackId] as an entry for the queue. */
    fun song(trackId: String, title: String, artists: String, album: String, cover: String, durationMs: Int, explicit: Boolean) =
        SongsModel(
            id = "track:$trackId".hashCode() and Int.MAX_VALUE,
            title = title,
            album = album,
            singer = artists,
            coverUri = cover,
            url = SongPlayer.buildSpotifyPlayQuery(trackId, title, artists),
            spotifyTrackId = trackId,
            explicit = explicit,
            durationMs = durationMs,
        )
}
