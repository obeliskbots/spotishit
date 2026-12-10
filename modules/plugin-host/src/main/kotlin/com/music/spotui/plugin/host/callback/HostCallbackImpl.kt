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
package com.music.spotui.plugin.host.callback

import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.PluginContract.Capability
import com.music.spotui.plugin.api.PluginContract.CommandType
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.api.v1.ServiceAccessToken
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.api.v1.IHostCallback
import com.music.spotui.plugin.api.v1.IPlaybackHostControl
import com.music.spotui.plugin.api.v1.IPlaybackObserver
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.api.v1.RemoteCommand

/**
 * Per-plugin [IHostCallback.Stub] implementation enforcing approved capability boundaries
 * for `CAP_PLAYBACK_OBSERVER` and `CAP_REMOTE_CONTROL`.
 */
class HostCallbackImpl(
    private val pluginId: String,
    private val approvedCapabilities: Int,
    private val observerFanOut: PlaybackObserverFanOut,
    private val playbackControlDelegate: PlaybackControlDelegate? = null,
    private val listener: PluginCallbackListener = object : PluginCallbackListener {},
    private val toastMinIntervalMs: Long = DEFAULT_TOAST_MIN_INTERVAL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val plugin: DiscoveredPlugin? = null,
    private val tokenBroker: ServiceAccessTokenBroker? = null,
    private val cacheWarmer: MediaCacheWarmer? = null,
    private val authorized: () -> Boolean = { true },
    private val onPriorityChanged: (Int) -> Unit = {},
    private val currentCapabilities: () -> Int = { approvedCapabilities },
) : IHostCallback.Stub() {

    private var lastToastAtMs: Long = 0L
    private val toastLock = Any()

    private val playbackControlBinder: IPlaybackHostControl.Stub? by lazy {
        val delegate = playbackControlDelegate ?: return@lazy null
        object : IPlaybackHostControl.Stub() {
            override fun executeRemoteCommand(command: RemoteCommand?): PluginError {
                if (!hasCapability(Capability.CAP_REMOTE_CONTROL)) return PluginError(code = PluginContract.ErrorCode.ERROR_HOST_REJECTED)
                if (command == null) {
                    return PluginError(
                        code = PluginContract.ErrorCode.ERROR_INVALID_ARGUMENT,
                        message = "RemoteCommand must not be null",
                    )
                }
                return delegate.executeRemoteCommand(pluginId, command)
            }

            override fun getCurrentSnapshot(): PlaybackSnapshot =
                if (hasCapability(Capability.CAP_REMOTE_CONTROL)) delegate.getCurrentSnapshot() else PlaybackSnapshot()

            override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean) =
                executeRemoteCommand(RemoteCommand(CommandType.PLAY, trackUri = trackUri, queueIndex = trackIndex,
                    positionMs = positionMs, boolValue = startPaused, contextUri = contextUri))

            override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) =
                executeRemoteCommand(RemoteCommand(CommandType.TRANSFER, trackUri = trackUri, positionMs = positionMs,
                    targetDeviceId = targetDeviceId, boolValue = startPaused))

            override fun setShuffle(enabled: Boolean) =
                executeRemoteCommand(RemoteCommand(CommandType.SET_SHUFFLE, boolValue = enabled))

            override fun setRepeatMode(repeatMode: Int) =
                executeRemoteCommand(RemoteCommand(CommandType.SET_REPEAT, intValue = repeatMode))

            override fun alignQueue(queueTrackUris: List<String>?, currentIndex: Int) =
                executeRemoteCommand(RemoteCommand(CommandType.ALIGN_QUEUE, queueTrackUris = queueTrackUris.orEmpty(),
                    queueIndex = currentIndex))
        }
    }

    override fun getHostApiVersion(): Int = PluginContract.API_VERSION

    override fun notifyStatusChanged(status: PluginStatus?) {
        if (status != null && authorized()) {
            listener.onStatusChanged(pluginId, status)
        }
    }

    override fun notifySettingsChanged() {
        if (authorized()) listener.onSettingsChanged(pluginId)
    }

    override fun reportError(error: PluginError?) {
        if (error != null && authorized()) {
            listener.onErrorReported(pluginId, error)
        }
    }

    override fun requestToast(message: String?) {
        if (!authorized()) return
        val clean = message?.trim()?.take(MAX_TOAST_LENGTH) ?: return
        if (clean.isEmpty()) return
        val allowed = synchronized(toastLock) {
            val now = clockMs()
            if (now - lastToastAtMs >= toastMinIntervalMs) {
                lastToastAtMs = now
                true
            } else {
                false
            }
        }
        if (allowed) {
            listener.onToastRequested(pluginId, clean)
        }
    }

    override fun registerPlaybackObserver(observer: IPlaybackObserver?) {
        if (observer == null || !hasCapability(Capability.CAP_PLAYBACK_OBSERVER)) return
        observerFanOut.register(pluginId, observer)
    }

    override fun unregisterPlaybackObserver(observer: IPlaybackObserver?) {
        if (authorized()) observerFanOut.unregister(pluginId, observer)
    }

    override fun getPlaybackControl(): IPlaybackHostControl? {
        return if (hasCapability(Capability.CAP_REMOTE_CONTROL)) playbackControlBinder else null
    }

    override fun requestServiceAccessToken(serviceId: String?, forceRefresh: Boolean): ServiceAccessToken? {
        val caller = plugin ?: return null
        val requested = serviceId?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        val allowedByAccountManifest = authorized() &&
            caller.hostAccounts.any { it.equals(requested, ignoreCase = true) }
        if (!hasCapability(Capability.CAP_CONNECT_DEVICES) && !allowedByAccountManifest) return null
        val token = tokenBroker?.request(caller, requested, forceRefresh) ?: return null
        return when {
            token.signedOut -> ServiceAccessToken(signedOut = true)
            token.error != null -> ServiceAccessToken(error = token.error)
            token.expiresAtEpochMs <= clockMs() -> null
            else -> token
        }
    }

    override fun notifyDefaultPriorityChanged(defaultPriority: Int) {
        if (authorized()) onPriorityChanged(defaultPriority)
    }

    override fun notifyTrackOverrideChanged(track: TrackDescriptor?) {
        if (track != null && hasCapability(Capability.CAP_PICKER_ACTIVITY)) {
            listener.onTrackOverrideChanged(pluginId, track)
        }
    }

    override fun openMediaCacheWriteFd(cacheKey: String?, qualityTier: String?, expectedBytes: Long): ParcelFileDescriptor? {
        if (!hasCapability(Capability.CAP_PREFETCH)) return null
        val caller = plugin ?: return null
        if (cacheKey.isNullOrBlank() || cacheKey.length > 256 || qualityTier.isNullOrBlank() ||
            qualityTier.length > 32 || expectedBytes !in 1..MAX_CACHE_PREFIX_BYTES
        ) return null
        return cacheWarmer?.openPrefix(caller, cacheKey, qualityTier, expectedBytes)
    }

    private fun hasCapability(flag: Int): Boolean =
        authorized() && approvedCapabilities and currentCapabilities() and flag != 0

    companion object {
        private const val MAX_CACHE_PREFIX_BYTES = 4L * 1024 * 1024
        const val DEFAULT_TOAST_MIN_INTERVAL_MS: Long = 2_000L
        private const val MAX_TOAST_LENGTH: Int = 200
    }
}
