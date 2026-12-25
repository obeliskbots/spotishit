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
package com.music.spotui.downloads

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.lossless.AlacReader
import com.music.spotui.lossless.LosslessCheck
import com.music.spotui.lossless.LosslessVerdict
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.threads.Workers
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Remembers which source saved each download and in what format: the extension or built-in
 * source, the codec, and for lossless files the bit depth and sample rate. Track rows, the
 * download panel and the Downloaded page use it to show, for example, "SpotiFLAC · FLAC 24-bit".
 *
 * Records are keyed by the song's address and kept in `files/downloads/sources.json`. Files saved
 * before this record existed have none; for them the format is read from the file name only.
 */
object DownloadSources {

    /** How one download was saved. */
    data class Source(
        val providerId: String,
        val name: String,
        val codec: String,
        val container: String,
        val bitDepth: Int,
        val sampleRateHz: Int,
        val kbps: Int,
        val lossless: Boolean,
        val savedAt: Long,
        /**
         * The result of the spectrum check on the saved file ([LosslessVerdict.Kind] name), or
         * empty when the file was not checked (lossy formats, or the check has not run yet).
         */
        val verdict: String = "",
        /**
         * The codec the source delivered when the saved file was converted from it, for example
         * "alac" for an ALAC download stored as FLAC; empty when the file was saved as delivered.
         */
        val convertedFrom: String = "",
    ) {
        /** The check's word for the file, for example "Verified" or "Lossy source", or null. */
        val checkLabel: String?
            get() = when (verdict) {
                LosslessVerdict.Kind.VERIFIED.name -> "Verified"
                LosslessVerdict.Kind.HIRES_VERIFIED.name -> "Hi-Res verified"
                LosslessVerdict.Kind.LOSSY_SOURCE.name -> "Lossy source"
                LosslessVerdict.Kind.UPSAMPLED.name -> "Upsampled"
                LosslessVerdict.Kind.PADDED.name -> "16-bit audio"
                else -> null
            }

        /** True when the check found the file is not what its format suggests. */
        val checkWarning: Boolean
            get() = verdict == LosslessVerdict.Kind.LOSSY_SOURCE.name ||
                verdict == LosslessVerdict.Kind.UPSAMPLED.name ||
                verdict == LosslessVerdict.Kind.PADDED.name

        /**
         * Lossless by its source, and the check of the saved file found no traces of a lossy encoder. A file
         * with less detail than its format allows, such as CD audio stored at 96 kHz, is lossless as well.
         */
        val trueLossless: Boolean get() = lossless && verdict != LosslessVerdict.Kind.LOSSY_SOURCE.name

        /**
         * The format, for example "FLAC 24-bit · 96 kHz", "FLAC 16-bit" or "AAC 256 kbps". A
         * lossless container holding audio decoded from a lossy stream says so ("FLAC · lossy source").
         */
        val format: String
            get() = when {
                fromLossyStream -> "${codecLabel(codec, container)} · lossy source"
                lossless && bitDepth > 0 -> {
                    val rate = if (sampleRateHz > 0 && sampleRateHz != 44_100) " · ${khz(sampleRateHz)}" else ""
                    "${codecLabel(codec, container)} $bitDepth-bit$rate"
                }
                kbps > 0 -> "${codecLabel(codec, container)} $kbps kbps"
                else -> codecLabel(codec, container)
            }

        /** True when a lossless container holds audio decoded from a lossy stream. */
        val fromLossyStream: Boolean get() = !lossless && isLosslessCodec(codec, container)

        /** [format] without the lossy-stream note, for lines that show the note as a mark. */
        val formatName: String get() = if (fromLossyStream) codecLabel(codec, container) else format

        /** "SpotiFLAC · FLAC 16-bit", with the check's word when there is one. */
        val label: String get() = "$name · $format" + (checkLabel?.let { " · $it" } ?: "")
    }

    private const val TAG = "SpotishitDownloads"
    private const val FILE = "downloads/sources.json"

    /**
     * Version of the stored records. Version 1 verdicts of "verified" came from a check that could
     * verify a file made from a lossy one; they are cleared when read and the files are checked again.
     */
    private const val VERSION = 2
    private val writer = Workers.single("Spotishit-download-sources")
    /** Runs the spectrum check on saved FLAC files one at a time, at low priority. */
    private val checker = Workers.background("Spotishit-download-check")
    private val lock = Any()
    @Volatile private var loaded: MutableMap<String, Source>? = null

    /** Changes each time a record is added, so screens that show sources can read them again. */
    val revision = mutableIntStateOf(0)

    /** The record for the song with address [url], or null when none was kept. */
    fun get(context: Context, url: String): Source? = map(context)[url]

    /**
     * The format of the download [url], for example "FLAC 16-bit" or "AAC 256 kbps", or null when the
     * phone has no such file. Blocking.
     */
    fun formatOf(context: Context, url: String): String? {
        val path = downloadedPathForQuery(context, url) ?: return null
        val source = get(context, url)
        if (source != null && (source.lossless || source.fromLossyStream || source.kbps > 0)) return source.format
        val (name, lossless) = formatOfFile(context, path) ?: return source?.format
        val ms = getIndexedDownloadEntries(context).firstOrNull { it.first.url == url }?.first?.durationMs ?: 0
        val kbps = if (lossless || ms <= 0) 0L else (DownloadFolder.find(context, path)?.bytes ?: File(path).length()) * 8L / ms
        return if (kbps > 0L) "$name $kbps kbps" else name
    }

    /** All records, keyed by song address. */
    fun all(context: Context): Map<String, Source> = synchronized(lock) { HashMap(map(context)) }

    /** Drops the record of the song with address [url], after its download was removed. */
    fun remove(context: Context, url: String) {
        if (url.isBlank()) return
        val app = context.applicationContext
        val removed = synchronized(lock) { map(app).remove(url) } ?: return
        bumpRevision()
        writer.execute { save(app) }
        Log.i(TAG, "download source removed ${removed.name}")
    }

    /**
     * Records that [providerId] saved the song with address [url] with the stream properties in
     * [audio]. [convertedFrom] names the codec the file was converted from, if it was.
     */
    fun record(context: Context, url: String, providerId: String, audio: AudioMetadata?, convertedFrom: String = "") {
        if (url.isBlank() || providerId.isBlank()) return
        val source = Source(
            providerId = providerId,
            name = nameOf(providerId),
            codec = audio?.codec.orEmpty().lowercase(Locale.ROOT),
            container = audio?.container.orEmpty().lowercase(Locale.ROOT),
            bitDepth = audio?.bitDepth ?: 0,
            sampleRateHz = audio?.sampleRateHz ?: 0,
            kbps = audio?.bitrateKbps ?: 0,
            lossless = audio?.lossless == true || isLosslessCodec(audio?.codec, audio?.container),
            savedAt = System.currentTimeMillis(),
            convertedFrom = convertedFrom.lowercase(Locale.ROOT),
        )
        record(context, url, source)
    }

    /**
     * Records that [providerId] saved the song with address [url] as the file at [path], with the
     * format read from the file name. [lossless] states whether the source audio was lossless;
     * a decoded copy of a lossy stream is not, whatever its container.
     */
    fun recordFile(context: Context, url: String, providerId: String, path: String?, lossless: Boolean) {
        val ext = path?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        val codec = when (ext) {
            "flac" -> "flac"
            "wav" -> "pcm"
            "ogg", "oga" -> "vorbis"
            "opus" -> "opus"
            "mp3" -> "mp3"
            "m4a", "mp4" -> if (looksLikeAlac(context, path)) "alac" else "aac"
            "aac" -> "aac"
            else -> ext
        }
        record(
            context,
            url,
            Source(providerId, nameOf(providerId), codec, ext, 0, 0, 0, lossless, System.currentTimeMillis()),
        )
    }

    /**
     * Wraps a download [callback] (a `(Boolean) -> Unit`) so that a successful save is recorded as
     * saved by [providerId], with the format read from the saved file. Used for the built-in
     * sources, whose saves do not report stream properties.
     */
    @JvmStatic
    fun recordingCallback(context: Context, url: String, providerId: String, lossless: Boolean, callback: Any): Function1<Boolean, Unit> {
        val app = context.applicationContext
        @Suppress("UNCHECKED_CAST")
        val inner = callback as (Boolean) -> Unit
        return { saved ->
            if (saved) {
                writer.execute {
                    val path = runCatching {
                        com.music.spotui.data.preferences.downloadedPathForQuery(app, url)
                    }.getOrNull()
                    if (!path.isNullOrBlank()) recordFile(app, url, providerId, path, lossless)
                }
            }
            inner(saved)
        }
    }

    /**
     * Records [source] for the song with address [url]. A lossless file is then checked in the
     * background (see [verifyLater]).
     */
    fun record(context: Context, url: String, source: Source) {
        val app = context.applicationContext
        synchronized(lock) { map(app)[url] = source }
        bumpRevision()
        writer.execute { save(app) }
        Log.i(TAG, "download source recorded ${source.label}")
        if (source.verdict.isEmpty() &&
            (source.codec == "flac" || source.container == "flac" || source.codec == "alac")
        ) verifyLater(app, url)
    }

    /**
     * Reads a stretch of the saved lossless file for [url] and runs the spectrum check that Now
     * Playing uses ([LosslessCheck.checkSavedFile]). The verdict is kept with the record, so the
     * Downloaded page can tell a verified lossless file from one made from a lossy source. Nothing
     * is sent over the network.
     */
    fun verifyLater(context: Context, url: String) {
        val app = context.applicationContext
        checker.execute {
            val path = runCatching { com.music.spotui.data.preferences.downloadedPathForQuery(app, url) }.getOrNull()
            if (path.isNullOrBlank()) return@execute
            val verdict = LosslessCheck.checkSavedFile(app, path) ?: return@execute
            val updated = synchronized(lock) {
                val current = map(app)[url] ?: return@execute
                current.copy(verdict = verdict.kind.name).also { map(app)[url] = it }
            }
            bumpRevision()
            writer.execute { save(app) }
            Log.i(TAG, "download check ${updated.name}: ${verdict.kind} (${verdict.label})")
        }
    }

    private fun bumpRevision() {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) revision.intValue++
        else main.post { revision.intValue++ }
    }

    /**
     * The format of a saved file read from its name, for files without a record:
     * "FLAC", "WAV", "Ogg", "MP3", "AAC" or "Opus", and whether it is lossless. An MP4 file is opened,
     * because its name does not tell ALAC from AAC.
     */
    fun formatOfFile(context: Context, path: String?): Pair<String, Boolean>? {
        val ext = path?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
        return when (ext) {
            "flac" -> "FLAC" to true
            "wav" -> "WAV" to true
            "alac" -> "ALAC" to true
            "ogg", "oga" -> "Ogg" to false
            "opus" -> "Opus" to false
            "mp3" -> "MP3" to false
            "m4a", "mp4" -> if (looksLikeAlac(context, path)) "ALAC" to true else "AAC" to false
            "aac" -> "AAC" to false
            "webm" -> "WebM" to false
            else -> null
        }
    }

    /** The display name of a source: the extension's name, or a name for the built-in sources. */
    fun nameOf(providerId: String): String {
        val fromHost = runCatching { PluginRoutes.host()?.catalog?.findById(providerId)?.displayName }.getOrNull()
        if (!fromHost.isNullOrBlank()) return fromHost
        // Built-in providers such as Orpheon extensions are not in the extension catalog.
        val builtIn = runCatching {
            PluginRoutes.host()?.registry?.listBuiltInProviders()?.firstOrNull { it.providerId == providerId }?.displayName
        }.getOrNull()
        if (!builtIn.isNullOrBlank()) return builtIn
        return when (providerId) {
            ProviderDefaults.DIRECT_ID -> "Direct"
            ProviderDefaults.NOTEBURNER_ID -> "NoteBurner"
            ProviderDefaults.YOUTUBE_ID -> "YouTube"
            ProviderDefaults.JIOSAAVN_ID -> "JioSaavn"
            ProviderDefaults.MONOCHROME_ID -> "Monochrome"
            ProviderDefaults.AK1RA_ID -> "Ak1ra"
            SPOTIFLAC_ID -> "SpotiFLAC"
            else -> providerId.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.ROOT) }
        }
    }

    /** Package identifier of the SpotiFLAC extension. */
    const val SPOTIFLAC_ID: String = "com.music.spotui.plugin.spotiflac"

    /** True when the MP4 file at [path], a document of the chosen folder included, starts with an ALAC track. */
    private fun looksLikeAlac(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val input = if (DownloadFolder.isDocument(path)) context.contentResolver.openInputStream(Uri.parse(path))!! else File(path).inputStream()
            input.use {
                val head = ByteArray(64 * 1024)
                var read = 0
                while (read < head.size) {
                    val more = it.read(head, read, head.size - read)
                    if (more <= 0) break
                    read += more
                }
                read >= 8 && AlacReader.config(head, read) != null
            }
        }.getOrDefault(false)
    }

    private fun isLosslessCodec(codec: String?, container: String?): Boolean {
        val c = codec.orEmpty().lowercase(Locale.ROOT)
        val k = container.orEmpty().lowercase(Locale.ROOT)
        return c == "flac" || c == "alac" || c.startsWith("pcm") || k == "flac" || k == "wav"
    }

    private fun codecLabel(codec: String, container: String): String = when {
        codec == "flac" || container == "flac" -> "FLAC"
        codec == "alac" -> "ALAC"
        codec.startsWith("pcm") || container == "wav" -> "WAV"
        codec == "vorbis" || container == "ogg" -> "Ogg Vorbis"
        codec == "opus" -> "Opus"
        codec == "mp3" || container == "mp3" -> "MP3"
        codec.startsWith("aac") || codec.startsWith("mp4a") || container == "m4a" -> "AAC"
        codec.isNotBlank() -> codec.uppercase(Locale.ROOT)
        container.isNotBlank() -> container.uppercase(Locale.ROOT)
        else -> "Audio"
    }

    private fun khz(rate: Int): String =
        String.format(Locale.US, "%.1f", rate / 1000.0).removeSuffix(".0") + " kHz"

    private fun map(context: Context): MutableMap<String, Source> {
        loaded?.let { return it }
        val read: MutableMap<String, Source>
        synchronized(lock) {
            loaded?.let { return it }
            read = runCatching { read(context.applicationContext) }.getOrElse {
                Log.w(TAG, "download sources unreadable: ${it.javaClass.simpleName}")
                HashMap()
            }
            loaded = read
        }
        recheckUnverified(context.applicationContext, read)
        return read
    }

    /**
     * Queues the check for saved lossless files whose record has no verdict: files saved while
     * the app stopped before their check ran, and files whose version 1 verdict was cleared.
     * The checks run one at a time at low priority (see [verifyLater]).
     */
    private fun recheckUnverified(app: Context, records: MutableMap<String, Source>) {
        val urls = synchronized(lock) {
            records.filter { (_, s) -> s.verdict.isEmpty() && (s.codec == "flac" || s.container == "flac" || s.codec == "alac") }.keys.toList()
        }
        if (urls.isEmpty()) return
        Log.i(TAG, "checking ${urls.size} saved lossless files without a verdict")
        urls.forEach { verifyLater(app, it) }
    }

    private fun file(context: Context) = AtomicFile(File(context.filesDir, FILE))

    private fun read(context: Context): MutableMap<String, Source> {
        val out = HashMap<String, Source>()
        val target = File(context.filesDir, FILE)
        if (!target.isFile) return out
        val root = JSONObject(String(file(context).readFully(), Charsets.UTF_8))
        val items = root.optJSONObject("sources") ?: return out
        val older = root.optInt("version", 1) < VERSION
        for (url in items.keys()) {
            val o = items.optJSONObject(url) ?: continue
            out[url] = Source(
                providerId = o.optString("provider"),
                name = o.optString("name"),
                codec = o.optString("codec"),
                container = o.optString("container"),
                bitDepth = o.optInt("bits"),
                sampleRateHz = o.optInt("rate"),
                kbps = o.optInt("kbps"),
                lossless = o.optBoolean("lossless"),
                savedAt = o.optLong("at"),
                verdict = o.optString("check").let { check ->
                    val verified = check == LosslessVerdict.Kind.VERIFIED.name || check == LosslessVerdict.Kind.HIRES_VERIFIED.name
                    if (older && verified) "" else check
                },
                convertedFrom = o.optString("from"),
            )
        }
        return out
    }

    private fun save(context: Context) {
        val snapshot = synchronized(lock) { HashMap(loaded ?: return) }
        val items = JSONObject()
        for ((url, s) in snapshot) {
            items.put(
                url,
                JSONObject()
                    .put("provider", s.providerId)
                    .put("name", s.name)
                    .put("codec", s.codec)
                    .put("container", s.container)
                    .put("bits", s.bitDepth)
                    .put("rate", s.sampleRateHz)
                    .put("kbps", s.kbps)
                    .put("lossless", s.lossless)
                    .put("at", s.savedAt)
                    .put("check", s.verdict)
                    .apply { if (s.convertedFrom.isNotEmpty()) put("from", s.convertedFrom) },
            )
        }
        val target = file(context)
        File(context.filesDir, "downloads").mkdirs()
        val out = runCatching { target.startWrite() }.getOrNull() ?: return
        try {
            out.write(JSONObject().put("version", VERSION).put("sources", items).toString().toByteArray(Charsets.UTF_8))
            target.finishWrite(out)
        } catch (error: Exception) {
            target.failWrite(out)
            Log.w(TAG, "download sources not saved: ${error.javaClass.simpleName}")
        }
    }
}
