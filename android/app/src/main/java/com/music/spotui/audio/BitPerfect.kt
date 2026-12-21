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
package com.music.spotui.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Bit-perfect output to a USB audio interface (DAC) on Android 14 and later.
 *
 * Android normally mixes every app's sound at one fixed rate (often 48 kHz), so a 44.1 kHz song
 * is resampled on the way to the DAC. When the listener turns this on and a USB DAC offers the
 * platform's bit-perfect mixer behaviour ([AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT]),
 * Spotishit asks for a mixer that matches each song's sample rate and channel count right before
 * the player opens its audio output. The platform then passes the samples to the DAC unchanged
 * and mutes other sounds while the song plays; the DAC's own volume control is used.
 *
 * The player writes 16-bit PCM. When the DAC offers a 16-bit bit-perfect mode at the song's rate it
 * is used; otherwise a 24-bit, 32-bit or floating-point mode is used and [BitPerfectWidener] widens
 * each sample to it without changing its value. 16-bit music therefore reaches the DAC bit for
 * bit; music with more bits per sample is sent as 16-bit at its own sample rate. Spotishit's sound
 * effects (equalizer, volume levelling, speed and others) still change the samples while they are
 * on; the setting page names the ones that are.
 */
object BitPerfect {
    private const val TAG = "SpotishitBitPerfect"
    private const val PREFS = "spotishit_sound"
    private const val KEY = "bit_perfect_usb"

    /** What the output is doing now, for the setting page. */
    data class Status(
        val enabled: Boolean,
        val available: Boolean,
        val deviceName: String = "",
        val sampleRate: Int = 0,
        val channels: Int = 0,
        val active: Boolean = false,
        val note: String = "",
        /** The bit-perfect formats Android reports for the DAC, for example "16/24-bit · 44.1–192 kHz". */
        val offered: String = "",
        /** The sample format the DAC receives while [active], for example "24-bit". */
        val bits: String = "",
    )

    private val _status = MutableStateFlow(Status(enabled = false, available = Build.VERSION.SDK_INT >= 34))
    val status: StateFlow<Status> = _status

    @Volatile
    private var appContext: Context? = null

    /** One line for the setting row: what reaches the DAC now, or why nothing does. */
    @JvmStatic
    fun describe(context: Context): String {
        refreshStatus(context)
        val now = _status.value
        return when {
            now.active && now.sampleRate > 0 ->
                "${now.deviceName} · ${now.sampleRate / 1000.0} kHz · " + (if (now.bits.isEmpty() || now.bits == "16-bit") "16-bit" else "16-bit in ${now.bits}")
            now.note.isNotEmpty() && now.offered.isNotEmpty() -> "${now.note} · offers ${now.offered}"
            now.note.isNotEmpty() -> now.note
            now.deviceName.isNotEmpty() -> now.deviceName
            else -> "Off"
        }
    }

    /** The device and format last asked for, so the same request is not repeated for every song. */
    @Volatile
    private var applied: Pair<Int, String>? = null

    /**
     * The sample format the player's output must use for the song being configured on this
     * playback thread: 16-bit, or the 24-bit, 32-bit or floating-point format of the bit-perfect
     * mixer that was set for it. Each player configures its output on its own thread, right after
     * [Sink.configure] asked for the mixer, so the value is kept per thread.
     */
    private val outputEncoding = ThreadLocal.withInitial { C.ENCODING_PCM_16BIT }

    /** Read by [BitPerfectWidener] while the output of the current thread's player is configured. */
    @JvmStatic
    fun outputEncodingForThisThread(): Int = outputEncoding.get() ?: C.ENCODING_PCM_16BIT

    /** Sets the value [outputEncodingForThisThread] returns, for tests of [BitPerfectWidener]. */
    internal fun setOutputEncodingForThisThread(encoding: Int) = outputEncoding.set(encoding)

    private var watching = false

    /** True when the listener turned bit-perfect output on. */
    @JvmStatic
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** Turns bit-perfect output on or off. Off gives the output back to the platform's normal mixer. */
    @JvmStatic
    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
        init(app)
        if (!enabled) release(app) else refreshStatus(app)
    }

    /** Remembers the application context and follows USB devices being plugged in and out. */
    @JvmStatic
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (watching || Build.VERSION.SDK_INT < 34) {
            refreshStatus(app)
            return
        }
        watching = true
        val manager = app.getSystemService(AudioManager::class.java) ?: return
        manager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (addedDevices.any(::isUsbOutput)) refreshStatus(app)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any(::isUsbOutput)) {
                    applied = null
                    refreshStatus(app)
                }
            }
        }, Handler(Looper.getMainLooper()))
        refreshStatus(app)
    }

    /**
     * Wraps the player's audio output so that each new format asks for a matching bit-perfect
     * mixer before the output opens.
     */
    @JvmStatic
    fun wrap(context: Context, sink: AudioSink): AudioSink {
        appContext = context.applicationContext
        return Sink(sink)
    }

    /** The player's audio output with the mixer request in front of each new format; [delegate] does the rest. */
    class Sink(@JvmField val delegate: AudioSink) : ForwardingAudioSink(delegate) {
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            runCatching { prepare(inputFormat) }.onFailure { Log.w(TAG, "mixer request failed", it) }
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
    }

    /** Asks for a mixer that matches [format] when bit-perfect output is on and a USB DAC offers it. */
    private fun prepare(format: Format) {
        outputEncoding.set(C.ENCODING_PCM_16BIT)
        val context = appContext ?: return
        if (Build.VERSION.SDK_INT < 34 || !isEnabled(context)) return
        if (format.sampleMimeType != androidx.media3.common.MimeTypes.AUDIO_RAW) return
        if (!watching) init(context)
        Api34.prepare(context, format.sampleRate, format.channelCount, format.pcmEncoding)
    }

    /** Gives the USB output back to the normal mixer. */
    private fun release(context: Context) {
        if (Build.VERSION.SDK_INT >= 34) Api34.release(context)
        applied = null
        refreshStatus(context)
    }

    private fun refreshStatus(context: Context) {
        val enabled = isEnabled(context)
        if (Build.VERSION.SDK_INT < 34) {
            _status.value = Status(enabled, available = false, note = "Needs Android 14 or later")
            return
        }
        _status.value = Api34.status(context, enabled, _status.value)
    }

    private fun isUsbOutput(device: AudioDeviceInfo): Boolean =
        device.isSink && (device.type == AudioDeviceInfo.TYPE_USB_DEVICE || device.type == AudioDeviceInfo.TYPE_USB_HEADSET)

    private fun mediaAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @RequiresApi(34)
    private object Api34 {
        fun usbOutput(manager: AudioManager): AudioDeviceInfo? =
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull(::isUsbOutput)

        fun bitPerfect(manager: AudioManager, device: AudioDeviceInfo): List<AudioMixerAttributes> =
            runCatching { manager.getSupportedMixerAttributes(device) }.getOrDefault(emptyList())
                .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }

        @SuppressLint("WrongConstant")
        fun prepare(context: Context, sampleRate: Int, channels: Int, encoding: Int) {
            val manager = context.getSystemService(AudioManager::class.java) ?: return
            val device = usbOutput(manager) ?: return
            val offered = bitPerfect(manager, device)
            if (offered.isEmpty()) return
            // The player's output is 16-bit PCM whatever the source has (Media3 converts other
            // integer formats before the effects). A 16-bit mode is preferred; a DAC that offers
            // only wider modes gets the same samples widened without change (BitPerfectWidener).
            if (encoding != C.ENCODING_PCM_16BIT) Log.i(TAG, "source encoding $encoding is sent as 16-bit")
            val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val choice = pickMixer(offered.map { MixerFormat(it.format.sampleRate, it.format.encoding, it.format.channelMask) }, sampleRate, mask)
                ?.let { picked -> offered.first { it.format.sampleRate == picked.sampleRate && it.format.encoding == picked.encoding && it.format.channelMask == picked.channelMask } }
            val wanted = choice?.format?.encoding ?: AudioFormat.ENCODING_PCM_16BIT
            val key = sampleRate to "${device.id}/$wanted/$mask"
            if (choice == null) {
                // The DAC offers no bit-perfect mixer for this format; the normal mixer plays it.
                if (applied != null) {
                    runCatching { manager.clearPreferredMixerAttributes(mediaAttributes(), device) }
                    applied = null
                }
                publish(context, device, sampleRate, channels, active = false, note = "Your DAC has no bit-perfect mode for ${khz(sampleRate)}", offered = describeOffered(offered))
                return
            }
            if (applied == key) {
                outputEncoding.set(wanted)
                return
            }
            val ok = runCatching { manager.setPreferredMixerAttributes(mediaAttributes(), device, choice) }
                .onFailure { Log.w(TAG, "bit-perfect mixer request failed: ${it.javaClass.simpleName} ${it.message}") }
                .getOrDefault(false)
            applied = if (ok) key else null
            if (ok) outputEncoding.set(wanted)
            Log.i(TAG, "bit-perfect mixer ${if (ok) "set" else "refused"}: $sampleRate Hz, $channels ch, encoding $wanted, ${device.productName}; offered ${describeOffered(offered)}")
            publish(
                context, device, sampleRate, channels, active = ok,
                note = if (ok) "" else "Android refused the bit-perfect mixer",
                offered = describeOffered(offered), bits = bitsName(wanted),
            )
        }

        fun release(context: Context) {
            val manager = context.getSystemService(AudioManager::class.java) ?: return
            val device = usbOutput(manager) ?: return
            runCatching { manager.clearPreferredMixerAttributes(mediaAttributes(), device) }
        }

        fun status(context: Context, enabled: Boolean, previous: Status): Status {
            val manager = context.getSystemService(AudioManager::class.java)
                ?: return Status(enabled, available = false, note = "No audio service")
            val device = usbOutput(manager)
                ?: return Status(enabled, available = true, note = "Connect a USB DAC to use it")
            val modes = bitPerfect(manager, device)
            if (modes.isEmpty()) {
                // Whether a DAC gets a bit-perfect mode is decided by the phone's audio software;
                // Android reports none for this pair.
                return Status(enabled, available = true, deviceName = device.productName.toString(), note = "Android reports no bit-perfect mode for this DAC on this phone")
            }
            val name = device.productName.toString()
            val offered = describeOffered(modes)
            return if (previous.deviceName == name && previous.sampleRate > 0) {
                previous.copy(enabled = enabled, available = true, active = enabled && previous.active, offered = offered)
            } else {
                Status(enabled, available = true, deviceName = name, note = if (enabled) "Applies from the next song" else "", offered = offered)
            }
        }

        private fun describeOffered(modes: List<AudioMixerAttributes>): String =
            describeModes(modes.map { MixerFormat(it.format.sampleRate, it.format.encoding, it.format.channelMask) })

        private fun publish(
            context: Context,
            device: AudioDeviceInfo,
            sampleRate: Int,
            channels: Int,
            active: Boolean,
            note: String,
            offered: String = "",
            bits: String = "",
        ) {
            _status.value = Status(
                enabled = isEnabled(context),
                available = true,
                deviceName = device.productName.toString(),
                sampleRate = sampleRate,
                channels = channels,
                active = active,
                note = note,
                offered = offered,
                bits = bits,
            )
        }
    }

    /** One bit-perfect mode a DAC offers: sample rate, sample format and speaker layout. */
    data class MixerFormat(val sampleRate: Int, val encoding: Int, val channelMask: Int)

    /** Sample formats in the order they are preferred: 16-bit needs no widening. */
    private val PREFERRED_ENCODINGS = listOf(
        AudioFormat.ENCODING_PCM_16BIT,
        AudioFormat.ENCODING_PCM_24BIT_PACKED,
        AudioFormat.ENCODING_PCM_32BIT,
        AudioFormat.ENCODING_PCM_FLOAT,
    )

    /**
     * The mode to use for a song at [sampleRate] with speaker layout [channelMask]: the same rate
     * and layout, in the first format of [PREFERRED_ENCODINGS] the DAC offers. Null when none fits.
     */
    @JvmStatic
    fun pickMixer(offered: List<MixerFormat>, sampleRate: Int, channelMask: Int): MixerFormat? {
        val fitting = offered.filter { it.sampleRate == sampleRate && it.channelMask == channelMask }
        for (encoding in PREFERRED_ENCODINGS) fitting.firstOrNull { it.encoding == encoding }?.let { return it }
        return null
    }

    /** A short description of [modes], such as "16/24-bit · 44.1–192 kHz". */
    @JvmStatic
    fun describeModes(modes: List<MixerFormat>): String {
        if (modes.isEmpty()) return ""
        val bits = modes.map { bitsName(it.encoding) }.distinct()
            .sortedBy { PREFERRED_ENCODINGS.indexOf(encodingOfName(it)).let { i -> if (i < 0) 99 else i } }
        val rates = modes.map { it.sampleRate }.filter { it > 0 }.distinct().sorted()
        val bitText = bits.joinToString("/") { it.removeSuffix("-bit") }.let { if (bits.all { b -> b.endsWith("-bit") }) "$it-bit" else it }
        val rateText = when {
            rates.isEmpty() -> ""
            rates.size == 1 -> khz(rates[0])
            else -> khz(rates.first()).removeSuffix(" kHz") + "\u2013" + khz(rates.last())
        }
        return listOf(bitText, rateText).filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
    }

    internal fun bitsName(encoding: Int): String = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        AudioFormat.ENCODING_PCM_8BIT -> "8-bit"
        else -> "format $encoding"
    }

    private fun encodingOfName(name: String): Int = when (name) {
        "16-bit" -> AudioFormat.ENCODING_PCM_16BIT
        "24-bit" -> AudioFormat.ENCODING_PCM_24BIT_PACKED
        "32-bit" -> AudioFormat.ENCODING_PCM_32BIT
        "float" -> AudioFormat.ENCODING_PCM_FLOAT
        else -> -1
    }

    internal fun khz(rate: Int): String =
        String.format(java.util.Locale.ROOT, "%.1f", rate / 1000.0).removeSuffix(".0") + " kHz"
}
