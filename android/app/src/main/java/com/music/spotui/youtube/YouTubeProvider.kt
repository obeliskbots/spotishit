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
package com.music.spotui.youtube

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.music.utils.YTPlayerUtils.SongPlaybackData
import com.music.spotui.additions.EngineSongs
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.PluginContract.ExtraKeys
import com.music.spotui.plugin.api.PluginContract.Quality
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.HeaderEntry
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.plugin.host.media.RangedReadDataSource
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * YouTube as a source of the app itself. [BuiltInYouTube] decides when it takes part.
 *
 * It carries the ID of the YouTube extension, so the listener's order, the source switches and the
 * cached copies mean the same source whichever of the two serves it. A track is found with
 * [YouTubeTrackMatch]: its song upload, or a video of the track's length when there is none. The sound comes from the address that [YTPlayerUtils.songPlayback]
 * returns; nothing of it runs in a web page or in a process of its own.
 */
internal class YouTubeProvider(context: Context) : BuiltInProvider {

    /** Why this source has nothing for a request, in the terms the host reports. */
    private class NotServed(val code: Int, message: String) : Exception(message)

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = ConcurrentHashMap<String, Job>()

    /** Recent streams by cache key, so that a song prepared ahead needs no second lookup. */
    private val recentStreams = LruCache<String, StreamResult>(MAX_RECENT_STREAMS)

    init {
        PluginStreamBridge.rangedCalls = { YTPlayerUtils.mediaCalls }
    }

    override val providerId: String = ProviderDefaults.YOUTUBE_ID
    override val displayName: String = "YouTube"

    @Volatile
    override var pinnedOnly: Boolean = false
        internal set

    override val capabilities: Set<ProviderCapability> =
        setOf(ProviderCapability.MATCH, ProviderCapability.STREAM, ProviderCapability.DOWNLOAD)

    override suspend fun matchTrack(track: TrackDescriptor): PluginHostResult<MatchResult> = reported {
        EngineSongs.youTubeId(track.uri)?.let { named ->
            return@reported MatchResult(matched = true, providerTrackId = named, displayLabel = displayName)
        }
        val upload = uploadOf(track)
        MatchResult(
            matched = true,
            providerTrackId = upload.videoId,
            matchedTitle = upload.title,
            matchedArtists = upload.artists,
            matchedDurationMs = upload.durationMs,
            displayLabel = displayName,
        )
    }

    override suspend fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): PluginHostResult<StreamResult> =
        reported {
            val videoId = EngineSongs.youTubeId(track.uri) ?: previousMatch?.providerTrackId ?: uploadOf(track).videoId
            val lowData = track.preferredQuality == Quality.DATA_SAVER
            val key = "yt:$videoId:${if (lowData) "LOW" else "HIGH"}"
            recentStreams[key]
                ?.takeIf { it.expiresAtEpochMs - System.currentTimeMillis() > EXPIRY_MARGIN_MS && !RangedReadDataSource.wasRefused(it.streamUrl.orEmpty()) }
                ?: streamOf(soundOf(videoId, lowData, aacOnly = false), key).also { recentStreams.put(key, it) }
        }

    override suspend fun canDownload(track: TrackDescriptor): Boolean = track.title.isNotBlank()

    override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> = reported {
        val target = request.targetFd ?: throw NotServed(ErrorCode.ERROR_INVALID_ARGUMENT, "The host opened no download target")
        // Started after it is stored, so that a cancellation always finds it.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            when (val result = reported { save(request, target, callback) }) {
                is PluginHostResult.Success -> callback.onCompleted(request.requestId, result.value)
                is PluginHostResult.Failure ->
                    callback.onFailed(request.requestId, (result.error as PluginHostError.PluginReported).pluginError)
            }
        }
        downloads[request.requestId] = job
        job.invokeOnCompletion { downloads.remove(request.requestId, job) }
        job.start()
    }

    override suspend fun cancelDownload(requestId: String) {
        downloads.remove(requestId)?.cancel()
    }

    /** The upload of [track] to read: its song upload, or a video of the same length. */
    private suspend fun uploadOf(track: TrackDescriptor): YouTubeTrackMatch.Candidate {
        val target = YouTubeTrackMatch.Target(
            trackId = track.spotifyTrackId ?: track.spotishitTrackId,
            title = track.title,
            artist = track.artists.joinToString(", "),
            durationMs = track.durationMs,
        )
        YouTubeTrackMatch.recording(appContext, target)?.let { return it }
        // A search that was answered is remembered as a miss; one that failed is not.
        if (YouTubeTrackMatch.knownRecording(target) == null) {
            throw NotServed(ErrorCode.ERROR_NETWORK, "The YouTube search failed")
        }
        throw NotServed(ErrorCode.ERROR_NOT_FOUND, "YouTube has no upload of this song")
    }

    private suspend fun soundOf(videoId: String, lowData: Boolean, aacOnly: Boolean): SongPlaybackData =
        withContext(Dispatchers.IO) { YTPlayerUtils.songPlayback(videoId, lowData, aacOnly) }.getOrElse { error ->
            currentCoroutineContext().ensureActive()
            val code = if (error is IOException) ErrorCode.ERROR_NETWORK else ErrorCode.ERROR_NOT_FOUND
            throw NotServed(code, error.message ?: "YouTube gave no sound for $videoId")
        }

    private fun streamOf(sound: SongPlaybackData, cacheKey: String): StreamResult {
        val audio = audioOf(sound)
        return StreamResult(
            streamUrl = sound.url,
            headers = sound.headers.map { (name, value) -> HeaderEntry(name, value) },
            expiresAtEpochMs = System.currentTimeMillis() + sound.expiresInSeconds * 1000L,
            audio = audio,
            nowPlayingLabel = "$displayName (${audio.qualityLabel})",
            extras = Bundle().apply {
                putString(ExtraKeys.MEDIA_CACHE_KEY, cacheKey)
                putLong(PluginStreamBridge.EXTRA_RANGE_BYTES, sound.rangeBytes)
            },
        )
    }

    /** Writes the song of [request] into [target], which stays the host's to close, and describes the file. */
    @OptIn(UnstableApi::class)
    private suspend fun save(request: DownloadRequest, target: ParcelFileDescriptor, callback: IDownloadCallback): AudioMetadata {
        val videoId = EngineSongs.youTubeId(request.track.uri) ?: uploadOf(request.track).videoId
        val sound = soundOf(videoId, lowData = request.preferredQuality == Quality.DATA_SAVER, aacOnly = true)
        val source = RangedReadDataSource.youTubeFactory(sound.headers, sound.rangeBytes, YTPlayerUtils.mediaCalls).createDataSource()
        val output = FileOutputStream(target.fileDescriptor)
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var written = 0L
        var reportedAt = 0L
        try {
            val total = source.open(DataSpec(Uri.parse(sound.url)))
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, read)
                written += read
                val now = SystemClock.elapsedRealtime()
                if (now - reportedAt >= PROGRESS_STEP_MS) {
                    reportedAt = now
                    callback.onProgress(request.requestId, written, total)
                }
            }
            if (written < total) throw NotServed(ErrorCode.ERROR_NETWORK, "The file ended after $written of $total bytes")
        } finally {
            source.close()
        }
        return audioOf(sound).copy(contentLengthBytes = written)
    }

    /** Runs [block] and turns a failure of it into the error the host records for this source. */
    private inline fun <T> reported(block: () -> T): PluginHostResult<T> = try {
        PluginHostResult.Success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val code = (e as? NotServed)?.code ?: ErrorCode.ERROR_NETWORK
        Log.i(TAG, "not served: ${e.message ?: e.javaClass.simpleName}")
        PluginHostResult.Failure(
            PluginHostError.PluginReported(providerId, PluginError(code = code, message = e.message ?: e.javaClass.simpleName)),
        )
    }

    companion object {
        private const val TAG = "SpotishitYouTube"
        private const val MAX_RECENT_STREAMS = 32

        /** An address this close to its end is not used again, so a song started with it can finish. */
        private const val EXPIRY_MARGIN_MS = 30L * 60_000L
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP_MS = 250L

        /** Describes the file behind [sound] for the player, the cache and the quality label. */
        internal fun audioOf(sound: SongPlaybackData): AudioMetadata {
            val format = sound.format
            val mimeType = format.mimeType.substringBefore(';').trim()
            val opus = "opus" in format.mimeType
            val codec = if (opus) "opus" else "aac"
            val kbps = (format.averageBitrate?.takeIf { it > 0 } ?: format.bitrate) / 1000
            return AudioMetadata(
                mimeType = mimeType,
                container = if (mimeType.endsWith("webm")) "webm" else "m4a",
                codec = codec,
                bitrateKbps = kbps,
                sampleRateHz = format.audioSampleRate ?: 0,
                channels = format.audioChannels ?: 2,
                qualityLabel = "${codec.uppercase()} $kbps kbps",
                contentLengthBytes = YTPlayerUtils.streamLength(sound.url, format) ?: -1L,
            )
        }
    }
}
