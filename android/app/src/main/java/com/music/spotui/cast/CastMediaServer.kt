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
package com.music.spotui.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import com.music.spotui.audiobook.FreeAudiobooks
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.PlaylistFiles
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.queue.QueueTools
import com.music.spotui.tvsync.PhoneCacheCatalog
import com.music.spotui.tvsync.PhoneStreamRelay
import com.music.spotui.tvsync.TvLanDiscovery
import com.music.spotui.tvsync.TvLanHttp
import com.music.spotui.tvsync.TvSyncSnapshotBuilder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/**
 * Serves the songs that a Cast receiver plays over the local network.
 *
 * Each cast session gets a random token, and only paths that start with it are answered, so the
 * address of a song is known only to the receiver it was sent to. A song is served from the first
 * of these that has it: a file on the phone, a saved download, a complete copy in the playback
 * cache (Direct plays only from such a copy), and the stream sources in the Playback order through
 * [PhoneStreamRelay], which keeps a copy in the playback cache as it reads. Range requests are
 * answered, so the receiver can seek. A podcast episode or a chapter of a free audiobook that is not
 * on the phone is read by the receiver from its publisher's public address.
 */
object CastMediaServer {

    private const val TAG = "CastMediaServer"

    /** The reason a song cannot be cast, as [describe] reports it. */
    enum class Refusal { NO_NETWORK, NOT_AVAILABLE, DIRECT_ONLY }

    /** The result of [describe]: either the media to load or why there is none. */
    data class Description(val media: CastMediaInfo?, val refusal: Refusal?)

    private val songs = ConcurrentHashMap<String, SongsModel>()
    private val random = SecureRandom()

    @Volatile private var server: ServerSocket? = null
    @Volatile private var token: String = ""
    @Volatile private var appContext: Context? = null
    @Volatile private var receiverName: String = "speaker"
    private var pool: ThreadPoolExecutor? = null

    /** Starts the server for a cast to [name] with a new token. Blocks briefly; call off the main thread. */
    @Synchronized
    fun start(context: Context, name: String) {
        appContext = context.applicationContext
        receiverName = name
        if (server != null) return
        token = newToken()
        songs.clear()
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(0))
        server = socket
        val executor = ThreadPoolExecutor(0, 6, 30, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()) { r ->
            Thread(r, "Spotishit-cast-serve").apply { isDaemon = true }
        }
        pool = executor
        Thread({ acceptLoop(socket) }, "Spotishit-cast-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "serving on port ${socket.localPort}")
    }

    /** Stops the server; addresses handed out before stop answering. */
    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        pool?.shutdownNow()
        pool = null
        songs.clear()
        token = ""
    }

    /**
     * Resolves [song] for the receiver and returns its address and content type, or why it cannot
     * be cast. This reads only the start of a stream, which also warms the phone's cache for it.
     */
    fun describe(context: Context, song: SongsModel): Description {
        val app = context.applicationContext
        val socket = server ?: return Description(null, Refusal.NO_NETWORK)
        val host = TvLanDiscovery.advertisedHost() ?: return Description(null, Refusal.NO_NETWORK)
        val key = keyOf(song)
        songs[key] = song
        val head = ByteArrayOutputStream()
        runCatching { serveSong(app, song, rangeHeader = null, headOnly = true, output = head) }
            .onFailure { Log.w(TAG, "describe failed: ${it.javaClass.simpleName} ${it.message}") }
        val response = parseHead(head.toByteArray())
        if (response == null || response.first !in 200..299) {
            publicFile(app, song)?.let { (url, type) -> return Description(mediaInfo(song, url, type), null) }
            val next = response?.second?.get(PhoneStreamRelay.HEADER_NEXT.lowercase(Locale.ROOT)).orEmpty()
            val refusal = if (next.contains("direct", ignoreCase = true)) Refusal.DIRECT_ONLY else Refusal.NOT_AVAILABLE
            return Description(null, refusal)
        }
        val type = castContentType(
            response.second[TvLanHttp.HEADER_MIME.lowercase(Locale.ROOT)]
                ?: response.second["content-type"].orEmpty(),
        )
        val url = "http://$host:${socket.localPort}/cast/$token/$key"
        return Description(mediaInfo(song, url, type), null)
    }

    private fun mediaInfo(song: SongsModel, url: String, type: String) = CastMediaInfo(
        url = url,
        contentType = type,
        title = song.title,
        artist = song.singer,
        album = song.album,
        imageUrl = song.coverUri,
        durationMs = song.durationMs.toLong().coerceAtLeast(0L),
    )

    /**
     * The address and content type of audio that its publisher offers to everybody: the file of a
     * podcast episode, or a chapter of a free audiobook. The receiver reads it from there itself.
     */
    internal fun publicFile(app: Context, song: SongsModel): Pair<String, String>? = runCatching {
        val episode = EpisodeNow.episodeId(song.url)
        runBlocking {
            when {
                episode != null -> Podcasts.audioUrl(app, episode)
                FreeAudiobooks.isChapter(song.url) -> FreeAudiobooks.chapterUrl(app, song.url)?.let { it to "MP3" }
                else -> null
            }
        }?.let { (url, format) -> url to publicType(url, format) }
    }.onFailure { Log.w(TAG, "no public address: ${it.javaClass.simpleName}") }.getOrNull()

    /** The content type of a public file, from the catalog's name of its [format] or else its [url]. */
    internal fun publicType(url: String, format: String): String {
        val name = format.ifBlank { url.substringBefore('?').substringAfterLast('.', "") }.uppercase(Locale.ROOT)
        return when {
            name.startsWith("AAC") || name.startsWith("MP4") || name.startsWith("M4A") -> "audio/mp4"
            name.startsWith("OGG") || name.startsWith("OPUS") -> "audio/ogg"
            else -> "audio/mpeg"
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            val executor = pool
            if (executor == null) {
                runCatching { client.close() }
                break
            }
            try {
                executor.execute { handle(client) }
            } catch (error: java.util.concurrent.RejectedExecutionException) {
                // All workers are busy: close the connection so the receiver can retry.
                runCatching { client.close() }
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 60_000
                sock.tcpNoDelay = true
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                val request = TvLanHttp.readRequest(input) ?: return
                val app = appContext ?: return
                val song = songFor(request.path)
                if (song == null || (request.method != "GET" && request.method != "HEAD")) {
                    TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
                    return
                }
                serveSong(app, song, request.header("range"), request.method == "HEAD", output)
            }.onFailure { Log.d(TAG, "client ended: ${it.message}") }
        }
    }

    /** The song registered for [path] (`/cast/<token>/<key>`), or null for any other path. */
    internal fun songFor(path: String): SongsModel? {
        val current = token
        if (current.isEmpty()) return null
        val prefix = "/cast/$current/"
        if (!path.startsWith(prefix)) return null
        return songs[path.removePrefix(prefix)]
    }

    private fun serveSong(app: Context, song: SongsModel, rangeHeader: String?, headOnly: Boolean, output: OutputStream) {
        val url = PlaylistFiles.address(app, song.url) ?: song.url.trim()
        if (isFile(url)) {
            serveLocal(app, url, rangeHeader, headOnly, output)
            return
        }
        val trackId = QueueTools.trackIdOf(song).orEmpty()
        TvSyncSnapshotBuilder.serveDownload(app, trackId, url, song.title, song.singer, output, rangeHeader, headOnly) {
            mapOf(TvLanHttp.HEADER_MIME to it.mimeType)
        }?.let { return }
        if (trackId.isEmpty()) {
            TvLanHttp.writeResponse(output, 404, contentType = "text/plain", body = "Not available".toByteArray())
            return
        }
        PhoneCacheCatalog.find(app, trackId)?.let { copy ->
            PhoneCacheCatalog.serve(app, copy, output, rangeHeader, headOnly)
            return
        }
        val query = mapOf(
            "spotifyId" to trackId,
            "title" to song.title,
            "artist" to song.singer,
            "album" to song.album,
            "cover" to song.coverUri,
            "durationMs" to song.durationMs.toString(),
        )
        PhoneStreamRelay.serve(app, query, rangeHeader, headOnly, output, receiverName)
    }

    /** Whether [url] names a file on this phone. */
    internal fun isFile(url: String): Boolean = url.startsWith("content://") || url.startsWith("file://") || url.startsWith("/")

    /** Answers with the file on this phone that [url] names. */
    internal fun serveLocal(app: Context, url: String, rangeHeader: String?, headOnly: Boolean, output: OutputStream) {
        if (!url.startsWith("content://")) {
            val file = File(Uri.parse(url).path ?: url)
            TvLanHttp.writeFileResponse(output, file, mimeForName(file.name), rangeHeader, headOnly)
            return
        }
        val uri = Uri.parse(url)
        val resolver = app.contentResolver
        val type = resolver.getType(uri) ?: "audio/mpeg"
        val length = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        if (length == 0L) {
            TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
            return
        }
        if (length < 0L) {
            val input = resolver.openInputStream(uri)
            if (input == null) {
                TvLanHttp.writeResponse(output, 404, contentType = "text/plain")
                return
            }
            input.use { stream ->
                val head = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nConnection: close\r\n\r\n"
                output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                if (!headOnly) stream.copyTo(output)
                output.flush()
            }
            return
        }
        TvLanHttp.writeRangedResponse(output, length, type, rangeHeader, headOnly, mapOf(TvLanHttp.HEADER_MIME to type)) { start, count, sink ->
            val input = resolver.openInputStream(uri)
                ?: throw java.io.IOException("Cannot open $uri")
            input.use { TvLanHttp.copyRange(it, start, count, sink) }
        }
    }

    /** A short stable key for [song], used in its address. */
    internal fun keyOf(song: SongsModel): String {
        val basis = QueueTools.trackIdOf(song) ?: song.url.ifBlank { song.title + "\u0000" + song.singer }
        return Integer.toHexString(basis.hashCode()) + Integer.toHexString(song.id)
    }

    /** The status code and lower-case headers of a response written by [serveSong]. */
    internal fun parseHead(bytes: ByteArray): Pair<Int, Map<String, String>>? {
        val text = String(bytes, StandardCharsets.ISO_8859_1)
        val end = text.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: text.length
        val lines = text.substring(0, end).split("\r\n")
        val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
        }
        return status to headers
    }

    /**
     * The content type to announce to the receiver. Types the Default Media Receiver plays are
     * passed through; containers named only generically are mapped to their audio type.
     */
    internal fun castContentType(raw: String): String {
        val type = raw.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when {
            type.isEmpty() || type == "application/octet-stream" -> "audio/mpeg"
            type == "audio/x-flac" -> "audio/flac"
            type == "audio/x-wav" || type == "audio/wave" -> "audio/wav"
            type == "audio/x-m4a" || type == "audio/m4a" || type == "video/mp4" -> "audio/mp4"
            type == "video/webm" -> "audio/webm"
            type == "audio/mp3" -> "audio/mpeg"
            else -> type
        }
    }

    private fun mimeForName(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "webm" -> "audio/webm"
        else -> "audio/mpeg"
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
