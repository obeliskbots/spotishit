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
package com.music.spotui.nerd

import com.music.spotui.lossless.LosslessVerdict
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import java.util.Locale
import java.util.WeakHashMap

/**
 * "Stats for nerds": technical details of what is playing, for the panel on Now Playing.
 *
 * [attach] adds a listener to each player as it is built, which records what the player reports
 * once per track (decoder, audio output setup, underruns, measured bandwidth). [rows] combines
 * those with the player's live values (format, buffer, speed) and the current output device.
 */
object NerdStats {

    /** One labelled value of the panel. */
    data class Row(val label: String, val value: String)

    private class Record {
        @Volatile var decoder: String = ""
        @Volatile var decoderInitMs: Long = -1L
        @Volatile var track: AudioSink.AudioTrackConfig? = null
        @Volatile var input: Format? = null
        @Volatile var underruns: Int = 0
        @Volatile var bandwidth: Long = 0L
        @Volatile var bytesLoaded: Long = 0L
    }

    private val records = WeakHashMap<ExoPlayer, Record>()

    /** Starts recording for [player]. Called once for every player the app builds. */
    @OptIn(UnstableApi::class)
    @JvmStatic
    fun attach(player: ExoPlayer) {
        val record = Record()
        synchronized(records) { records[player] = record }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                record.decoder = decoderName
                record.decoderInitMs = initializationDurationMs
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                record.input = format
                record.underruns = 0
            }

            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                record.track = audioTrackConfig
            }

            override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                record.underruns++
            }

            override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
                record.bandwidth = bitrateEstimate
                record.bytesLoaded += totalBytesLoaded
            }
        })
    }

    /** The rows for the panel: what plays, how it is decoded, where it goes and how much is buffered. */
    @OptIn(UnstableApi::class)
    fun rows(
        context: Context,
        player: ExoPlayer?,
        source: String,
        remoteOutput: String?,
        saved: com.music.spotui.downloads.DownloadSources.Source? = null,
        playingSaved: Boolean = false,
    ): List<Row> {
        val out = ArrayList<Row>()
        if (source.isNotBlank()) out += Row("Source", source)
        // The extension that saved the downloaded copy of this song, from the record kept when
        // the file was saved (see DownloadSources).
        if (saved != null) {
            out += Row("Downloaded by", savedBy(saved))
            out += Row("Saved file", savedFile(saved))
        } else if (playingSaved) {
            out += Row("Downloaded by", "Not recorded (saved before sources were recorded)")
        }
        if (remoteOutput != null) {
            out += Row("Output", remoteOutput)
            out += Row("Audio", "Decoded and played by the receiving device")
            return out
        }
        if (player == null) {
            out += Row("Player", "Nothing is playing on this phone")
            return out
        }
        val record = synchronized(records) { records[player] }
        val format = player.audioFormat ?: record?.input
        if (format != null) {
            out += Row("Codec", codecName(format.sampleMimeType, format.codecs))
            val container = format.containerMimeType?.substringAfter('/')?.uppercase(Locale.ROOT)
            if (!container.isNullOrBlank()) out += Row("Container", container)
            val rate = format.sampleRate
            val depth = bitDepth(format.pcmEncoding)
            out += Row(
                "Format",
                listOfNotNull(
                    sampleRate(rate).takeIf { rate > 0 },
                    depth?.let { "$it-bit" },
                    channels(format.channelCount).takeIf { format.channelCount > 0 },
                ).joinToString(" · ").ifEmpty { "Unknown" },
            )
            val bitrate = if (format.averageBitrate > 0) format.averageBitrate else format.bitrate
            if (bitrate > 0) out += Row("Bitrate", bitrate(bitrate.toLong()))
        }
        if (format?.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_FLAC ||
            format?.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_ALAC
        ) {
            val verdict = com.music.spotui.lossless.LosslessCheck.current.value
            out += Row(
                "Lossless check",
                when {
                    verdict != null -> listOf(verdict.label, verdict.detail).filter { it.isNotBlank() }.joinToString(". ")
                    com.music.spotui.lossless.LosslessCheck.checking.value -> "Checking"
                    else -> "Not checked yet (runs a few seconds into the song, on files in the playback cache, kept from the stream or on this phone)"
                },
            )
            val tally = com.music.spotui.lossless.LosslessCheck.tally(source.substringBefore(" · "))
            if (tally.isNotEmpty()) out += Row("Source record", tallyText(tally))
        }
        record?.decoder?.takeIf { it.isNotBlank() }?.let { name ->
            val init = record.decoderInitMs.takeIf { it >= 0 }?.let { " · started in $it ms" }.orEmpty()
            out += Row("Decoder", name + init)
        }
        record?.track?.let { track ->
            out += Row(
                "Audio track",
                listOf(encodingName(track.encoding), sampleRate(track.sampleRate), channelMask(track.channelConfig))
                    .filter { it.isNotBlank() }.joinToString(" · "),
            )
            out += Row("Offload", if (track.offload) "On, decoded by the audio hardware" else "Off")
            out += Row("Track buffer", bufferSize(track.bufferSize))
        }
        out += Row("Output", outputDevice(context))
        val ahead = player.totalBufferedDuration
        out += Row("Buffered ahead", seconds(ahead))
        val params = player.playbackParameters
        if (params.speed != 1f || params.pitch != 1f) {
            out += Row("Speed and pitch", String.format(Locale.ROOT, "%.2fx · pitch %.2fx", params.speed, params.pitch))
        }
        record?.let { r ->
            if (r.bandwidth > 0) out += Row("Network estimate", bitrate(r.bandwidth))
            out += Row("Underruns", if (r.underruns == 0) "None" else r.underruns.toString())
        }
        out += Row("Audio session", player.audioSessionId.toString())
        return out
    }

    /** "SpotiFLAC (com.example.id) · 15 Dec 2026, 20:07": the extension that saved a file and when. */
    internal fun savedBy(saved: com.music.spotui.downloads.DownloadSources.Source): String {
        val who = if (saved.providerId.isNotBlank() && saved.providerId != saved.name) {
            "${saved.name} (${saved.providerId})"
        } else {
            saved.name
        }
        val time = saved.savedAt.takeIf { it > 0L }?.let {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it))
        }
        return listOfNotNull(who, time).joinToString(" · ")
    }

    /** The saved file's format, the result of its lossless check, and whether it is lossless. */
    internal fun savedFile(saved: com.music.spotui.downloads.DownloadSources.Source): String {
        val kind = when {
            saved.trueLossless -> "lossless"
            saved.lossless -> "lossless format, check found a problem"
            else -> "lossy"
        }
        val converted = saved.convertedFrom.takeIf { it.isNotBlank() }?.let { "converted from ${it.uppercase(java.util.Locale.ROOT)}" }
        return listOfNotNull(saved.format, converted, saved.checkLabel, kind).joinToString(" · ")
    }

    /** Counts of earlier lossless-check results for one source, most serious first. */
    internal fun tallyText(tally: Map<LosslessVerdict.Kind, Int>): String {
        val names = linkedMapOf(
            LosslessVerdict.Kind.LOSSY_SOURCE to "likely from lossy files",
            LosslessVerdict.Kind.UPSAMPLED to "upsampled",
            LosslessVerdict.Kind.PADDED to "16-bit in 24-bit files",
            LosslessVerdict.Kind.VERIFIED to "verified",
            LosslessVerdict.Kind.HIRES_VERIFIED to "Hi-Res verified",
            LosslessVerdict.Kind.UNSURE to "not confirmed",
        )
        val total = tally.filterKeys { it in names }.values.sum()
        val parts = names.mapNotNull { (kind, name) -> tally[kind]?.takeIf { it > 0 }?.let { "$it $name" } }
        return "$total checked: " + parts.joinToString(", ")
    }

    /** The device media plays on: the routed device on Android 13 and later, otherwise the likeliest output. */
    private fun outputDevice(context: Context): String = runCatching {
        val manager = context.getSystemService(AudioManager::class.java) ?: return@runCatching "Unknown"
        val device: AudioDeviceInfo? = if (Build.VERSION.SDK_INT >= 33) {
            val attributes = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            manager.getAudioDevicesForAttributes(attributes).firstOrNull()?.let { routed ->
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == routed.type && it.address == routed.address }
                    ?: manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == routed.type }
            }
        } else {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).maxByOrNull { devicePriority(it.type) }
        }
        device?.let { describeDevice(it.type, it.productName?.toString().orEmpty(), it.sampleRates, it.encodings) } ?: "Phone speaker"
    }.getOrDefault("Unknown")

    private fun devicePriority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> 4
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 3
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> 2
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 1
        else -> 0
    }

    /** "Bluetooth · Pixel Buds" plus the highest sample rate the device lists, when it lists any. */
    internal fun describeDevice(type: Int, product: String, rates: IntArray, encodings: IntArray): String {
        val kind = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE Audio"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            else -> "Audio output"
        }
        val name = product.trim().takeIf { it.isNotEmpty() && kind != "Phone speaker" && !it.equals(Build.MODEL, ignoreCase = true) }
        val best = rates.maxOrNull()?.takeIf { it > 0 }?.let { "up to " + sampleRate(it) }
        val float = if (encodings.contains(AudioFormat.ENCODING_PCM_FLOAT)) "float" else null
        return listOfNotNull(kind, name, best, float).joinToString(" · ")
    }

    /** A readable codec name for a MIME type, with the profile for AAC. */
    internal fun codecName(mime: String?, codecs: String?): String {
        val base = when (mime?.lowercase(Locale.ROOT)) {
            "audio/mp4a-latm" -> "AAC"
            "audio/flac" -> "FLAC"
            "audio/mpeg" -> "MP3"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/raw" -> "PCM"
            "audio/alac" -> "ALAC"
            "audio/ac3" -> "Dolby Digital"
            "audio/eac3" -> "Dolby Digital Plus"
            "audio/eac3-joc" -> "Dolby Atmos (E-AC-3 JOC)"
            "audio/ac4" -> "Dolby AC-4"
            null, "" -> return "Unknown"
            else -> mime.substringAfter('/').uppercase(Locale.ROOT)
        }
        val profile = when (codecs?.lowercase(Locale.ROOT)) {
            "mp4a.40.2" -> "LC"
            "mp4a.40.5" -> "HE"
            "mp4a.40.29" -> "HE v2"
            else -> null
        }
        return if (profile != null && base == "AAC") "$base-$profile" else base
    }

    /** "44.1 kHz", "48 kHz", "96 kHz". */
    internal fun sampleRate(hz: Int): String {
        if (hz <= 0) return ""
        val khz = hz / 1000.0
        return if (hz % 1000 == 0) "${hz / 1000} kHz" else String.format(Locale.ROOT, "%.1f kHz", khz)
    }

    /** The bit depth of a PCM encoding, or null when the format does not state one. */
    internal fun bitDepth(encoding: Int): Int? = when (encoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /** The name of the encoding the audio track was opened with. */
    internal fun encodingName(encoding: Int): String = when (encoding) {
        C.ENCODING_PCM_16BIT -> "16-bit PCM"
        C.ENCODING_PCM_24BIT -> "24-bit PCM"
        C.ENCODING_PCM_32BIT -> "32-bit PCM"
        C.ENCODING_PCM_FLOAT -> "32-bit float PCM"
        C.ENCODING_PCM_8BIT -> "8-bit PCM"
        C.ENCODING_AAC_LC -> "AAC (passed through)"
        C.ENCODING_MP3 -> "MP3 (passed through)"
        C.ENCODING_OPUS -> "Opus (passed through)"
        C.ENCODING_AC3 -> "Dolby Digital (passed through)"
        C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC -> "Dolby Digital Plus (passed through)"
        C.ENCODING_INVALID -> ""
        else -> "Encoding $encoding"
    }

    internal fun channels(count: Int): String = when (count) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "$count channels"
    }

    private fun channelMask(mask: Int): String = when (mask) {
        AudioFormat.CHANNEL_OUT_MONO -> "Mono"
        AudioFormat.CHANNEL_OUT_STEREO -> "Stereo"
        AudioFormat.CHANNEL_OUT_5POINT1 -> "5.1"
        AudioFormat.CHANNEL_OUT_7POINT1_SURROUND -> "7.1"
        else -> ""
    }

    /** "320 kbps", "1.4 Mbps". */
    internal fun bitrate(bitsPerSecond: Long): String = when {
        bitsPerSecond >= 1_000_000 -> String.format(Locale.ROOT, "%.1f Mbps", bitsPerSecond / 1_000_000.0)
        else -> "${(bitsPerSecond + 500) / 1000} kbps"
    }

    internal fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f s", ms.coerceAtLeast(0L) / 1000.0)

    /** An audio track buffer size in KB below 1 MB, otherwise in MB with one decimal. */
    internal fun bufferSize(bytes: Int): String =
        if (bytes < 1024 * 1024) "${bytes.coerceAtLeast(0) / 1024} KB"
        else String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
}
