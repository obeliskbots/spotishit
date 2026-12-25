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
package com.music.spotui.plugin.host

import android.content.ComponentName
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.IConnectPlugin
import com.music.spotui.plugin.api.v1.IDownloadProvider
import com.music.spotui.plugin.api.v1.IHostCallback
import com.music.spotui.plugin.api.v1.ILyricsProvider
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.PrefetchHint
import com.music.spotui.plugin.api.v1.SettingItem
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.binding.PluginServiceConnector
import com.music.spotui.plugin.host.binding.ServiceBindingHandle
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginDiscoverySource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

internal object TestPluginFixtures {
    const val CERT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    const val CERT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

    fun exampleToneDiscovered(
        certSha256: String = CERT_A,
        capabilities: Int = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_SETTINGS_SCHEMA,
    ): DiscoveredPlugin = DiscoveredPlugin(
        pluginId = "com.music.spotui.plugin.example.tone",
        packageName = "com.music.spotui.plugin.example",
        serviceClassName = "com.music.spotui.plugin.example.ExampleTonePluginService",
        displayName = "Example Sine Tone",
        description = "Serves a synthesized royalty-free sine wave tone for any requested track.",
        author = "Spotishit Contributors",
        versionName = "1.0.0",
        versionCode = 1L,
        apiVersion = 1,
        minHostApiVersion = 1,
        capabilities = capabilities,
        dangerousModeRequested = false,
        signingCertSha256 = certSha256,
        signingCertDigests = setOf(certSha256),
        compatibility = CompatibilityResult.Compatible,
        validationErrors = emptyList(),
    )

    fun discoveredPlugin(
        pluginId: String,
        packageName: String = "org.example.$pluginId",
        displayName: String = pluginId,
        certSha256: String = CERT_A,
        capabilities: Int = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM,
        apiVersion: Int = 1,
        minHostApiVersion: Int = 1,
        dangerous: Boolean = false,
        dangerousEntry: String? = null,
        dangerousReason: String? = null,
        authAction: String? = null,
    ): DiscoveredPlugin = DiscoveredPlugin(
        pluginId = pluginId,
        packageName = packageName,
        serviceClassName = "$packageName.PluginService",
        displayName = displayName,
        versionName = "1.0.0",
        versionCode = 1L,
        apiVersion = apiVersion,
        minHostApiVersion = minHostApiVersion,
        capabilities = capabilities,
        dangerousModeRequested = dangerous,
        dangerousEntryClass = dangerousEntry,
        dangerousReason = dangerousReason,
        authActivityAction = authAction,
        signingCertSha256 = certSha256,
        signingCertDigests = setOf(certSha256),
        compatibility = CompatibilityResult.Compatible,
        validationErrors = emptyList(),
    )

    /** Builds a valid 44-byte RIFF/WAVE header + PCM 16-bit stereo samples matching SineWaveGenerator. */
    fun buildWavToneBytes(frequencyHz: Int = 440, durationMs: Long = 100L): ByteArray {
        val sampleRate = 44_100
        val channels = 2
        val totalFrames = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val dataSize = totalFrames * channels * 2
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeAscii(text: String) = out.write(text.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeShortLE(v: Short) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v).array())

        writeAscii("RIFF")
        writeIntLE(36 + dataSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(channels.toShort())
        writeIntLE(sampleRate)
        writeIntLE(sampleRate * channels * 2)
        writeShortLE((channels * 2).toShort())
        writeShortLE(16)
        writeAscii("data")
        writeIntLE(dataSize)

        val buf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until totalFrames) {
            val angle = 2.0 * PI * frequencyHz * frame / sampleRate
            val sample = (sin(angle) * 0.25 * Short.MAX_VALUE).toInt().toShort()
            buf.putShort(sample)
            buf.putShort(sample)
        }
        out.write(buf.array())
        return out.toByteArray()
    }
}

internal class FakeDeviceConditionsProvider(
    initial: DeviceConditions = DeviceConditions(),
) : DeviceConditionsProvider {
    private val _conditions = MutableStateFlow(initial)
    override val conditions: StateFlow<DeviceConditions> = _conditions.asStateFlow()
    override fun current(): DeviceConditions = _conditions.value
    fun update(next: DeviceConditions) {
        _conditions.value = next
    }
}

internal class FakePluginDiscoverySource(
    var plugins: List<DiscoveredPlugin> = emptyList(),
) : PluginDiscoverySource {
    override fun discoverInstalled(): List<DiscoveredPlugin> = plugins
}

internal class FakeServiceBindingHandle(
    override val rootBinder: ISpotishitPlugin,
) : ServiceBindingHandle {
    var unbindCount: Int = 0
        private set

    @Volatile
    var restCount: Int = 0
        private set
    private val recipients = mutableListOf<IBinder.DeathRecipient>()

    override fun linkToDeath(recipient: IBinder.DeathRecipient) {
        recipients += recipient
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient) {
        recipients.remove(recipient)
    }

    override fun unbind() {
        unbindCount += 1
    }

    override fun rest() {
        restCount += 1
    }

    fun simulateDeath() {
        recipients.toList().forEach { it.binderDied() }
    }
}

internal class FakePluginServiceConnector : PluginServiceConnector {
    private val factories = linkedMapOf<ComponentName, () -> ServiceBindingHandle>()
    val bindCalls = mutableMapOf<ComponentName, Int>()

    fun register(componentName: ComponentName, factory: () -> ServiceBindingHandle) {
        factories[componentName] = factory
    }

    override suspend fun bind(componentName: ComponentName): ServiceBindingHandle {
        bindCalls[componentName] = (bindCalls[componentName] ?: 0) + 1
        val factory = factories[componentName]
            ?: throw IllegalStateException("No fake plugin registered for $componentName")
        return factory()
    }
}

/**
 * In-process fixture reproducing `ExampleTonePluginService` behavior (matching any track and
 * streaming synthesized WAV bytes over `ParcelFileDescriptor.createReliablePipe()`).
 */
internal class ExampleTonePluginFixtureBinder(
    private val pluginId: String = "com.music.spotui.plugin.example.tone",
    private val defaultPriority: Int = 10,
    private val matchDelayMs: Long = 0L,
    private val matchResultOverride: ((TrackDescriptor) -> MatchResult)? = null,
    private val streamResultOverride: ((TrackDescriptor, MatchResult?) -> StreamResult)? = null,
    private val downloadProviderOverride: IDownloadProvider? = null,
    private val lyricsProviderOverride: ILyricsProvider? = null,
    private val extraCapabilities: Int = 0,
    private val libraryProviderOverride: com.music.spotui.plugin.api.v1.IMusicLibraryProvider? = null,
) : ISpotishitPlugin.Stub() {

    var lastHostCallback: IHostCallback? = null
    var lastHostConfig: Bundle? = null
    var shutdownCalled: Boolean = false
    val receivedPrefetchHints = mutableListOf<PrefetchHint>()
    val cancelledEpochs = mutableListOf<Long>()

    override fun getPluginInfo(hostApiVersion: Int): PluginInfo = PluginInfo(
        pluginId = pluginId,
        displayName = "Example Sine Tone",
        versionName = "1.0.0",
        versionCode = 1L,
        author = "Spotishit Contributors",
        description = "Fixture mirror of ExampleTonePluginService",
        apiVersion = PluginContract.API_VERSION,
        minHostApiVersion = PluginContract.MIN_SUPPORTED_HOST_API_VERSION,
        capabilities = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_SETTINGS_SCHEMA or
            (if (downloadProviderOverride != null) PluginContract.Capability.CAP_DOWNLOAD else 0) or
            (if (lyricsProviderOverride != null) PluginContract.Capability.CAP_LYRICS else 0) or extraCapabilities,
        defaultPriority = defaultPriority,
    )

    val receivedConditions = java.util.concurrent.CopyOnWriteArrayList<Bundle>()
    override fun onDeviceConditionsChanged(deviceConditions: Bundle?) {
        if (deviceConditions != null) receivedConditions += deviceConditions
    }
    var lastAuthChange: Pair<String?, Bundle?>? = null
    override fun onHostAuthChanged(serviceId: String?, authState: Bundle?) {
        lastAuthChange = serviceId to authState
    }

    override fun getStatus(): PluginStatus = PluginStatus(ready = true, authenticated = true)

    override fun initialize(hostConfig: Bundle?, hostCallback: IHostCallback?) {
        lastHostConfig = hostConfig
        lastHostCallback = hostCallback
    }

    override fun shutdown() {
        shutdownCalled = true
    }

    override fun getMediaSource(): IMediaSourcePlugin = object : IMediaSourcePlugin.Stub() {
        override fun prefetchWithConditions(hint: PrefetchHint?, conditions: Bundle?) {
            prefetchHints(hint?.copy(extras = conditions ?: Bundle()))
        }

        override fun matchTrack(track: TrackDescriptor): MatchResult {
            if (matchDelayMs > 0L) {
                Thread.sleep(matchDelayMs)
            }
            matchResultOverride?.let { return it(track) }
            return MatchResult(
                matched = true,
                providerTrackId = "sine:${track.spotishitTrackId}:440",
                matchedTitle = track.title.ifBlank { "Sine Tone (440 Hz)" },
                matchedArtists = track.artists.ifEmpty { listOf("Example Tone Plugin") },
                matchedDurationMs = 100L,
                matchedIsrc = track.isrc,
                confidence = 100,
                qualityTier = PluginContract.Quality.LOSSLESS,
                displayLabel = "Example Sine Tone · 440 Hz",
            )
        }

        override fun resolveStream(track: TrackDescriptor, previousMatch: MatchResult?): StreamResult {
            streamResultOverride?.let { return it(track, previousMatch) }
            val pipe = ParcelFileDescriptor.createReliablePipe()
            val readEnd = pipe[0]
            val writeEnd = pipe[1]
            val wavBytes = TestPluginFixtures.buildWavToneBytes(frequencyHz = 440, durationMs = 50L)
            // The tone is smaller than a pipe's buffer, so it is written before the reader starts.
            // Host tests back a pipe with a file, where a reader ahead of the writer finds the end.
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(wavBytes) }
            return StreamResult(
                status = PluginContract.StreamStatus.OK,
                transportType = PluginContract.TransportType.PIPE_FD,
                streamFd = readEnd,
                seekable = false,
                audio = AudioMetadata(
                    mimeType = "audio/wav",
                    container = "wav",
                    codec = "pcm_s16le",
                    bitrateKbps = 1411,
                    bitDepth = 16,
                    sampleRateHz = 44_100,
                    channels = 2,
                    qualityLabel = "16-bit/44.1 kHz WAV",
                    lossless = true,
                    contentLengthBytes = wavBytes.size.toLong(),
                ),
                nowPlayingLabel = "Example Sine Tone · 440 Hz WAV",
            )
        }

        override fun prefetchHints(hint: PrefetchHint?) {
            if (hint != null) receivedPrefetchHints += hint
        }

        override fun cancelPrefetch(epoch: Long) {
            cancelledEpochs += epoch
        }

        override fun notifyNowPlayingSelected(spotishitTrackId: String?, active: Boolean) {}
    }

    override fun getDownloadProvider(): IDownloadProvider? = downloadProviderOverride
    override fun getLyricsProvider(): ILyricsProvider? = lyricsProviderOverride
    override fun getConnectPlugin(): IConnectPlugin? = null
    override fun getRadioProvider(): com.music.spotui.plugin.api.v1.IRadioProvider? = null
    override fun getLibraryProvider(): com.music.spotui.plugin.api.v1.IMusicLibraryProvider? = libraryProviderOverride

    override fun getSettingsProvider(): IPluginSettingsProvider = object : IPluginSettingsProvider.Stub() {
        override fun getSettingsSchema(): List<SettingItem> = listOf(
            SettingItem(key = "tone_frequency_hz", type = PluginContract.SettingType.SLIDER, intValue = 440),
        )

        override fun updateSettingBool(key: String, value: Boolean): PluginError = PluginError.ok()
        override fun updateSettingString(key: String, value: String?): PluginError = PluginError.ok()
        override fun updateSettingInt(key: String, value: Int): PluginError = PluginError.ok()
        override fun invokeSettingAction(key: String): PluginError = PluginError.ok()
    }
}
