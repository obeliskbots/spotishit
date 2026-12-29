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

package com.music.spotui.di

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.library.ServerLibrary
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.net.DataMode
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.DirectDeviceVerdict
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.TvSyncStreamBridge
import com.music.spotui.ui.components.openAppSettings
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.update.NoticeTranslator

/** How long the notice for a failed source the listener chose stays on screen. */
private const val PINNED_FAILURE_NOTICE_MS = 6_500L

/** Notification channel for the "Couldn't play this track" notice shown while the app is in the background. */
private const val PLAYBACK_ERROR_CHANNEL = "spotishit_playback_errors"
private const val PLAYBACK_ERROR_NOTIFICATION_ID = 0x5350

/**
 * Tells the listener that a song could not be played and why: with a message while the app is on
 * screen, otherwise with a silent notification.
 *
 * [songOf] finds the song of a query and [pinOf] the source that is still chosen for it.
 * [playWithoutPin] plays the current song again after the listener gave up the chosen source.
 */
internal class FailureNotices(
    private val songOf: (query: String) -> SongsModel?,
    private val pinOf: (appContext: Context, query: String, song: SongsModel) -> PluginRoutes.Pin,
    private val playWithoutPin: (query: String) -> Unit,
) {
    /** The last server song that could not be resolved and the extension's reason, for [showCouldNotPlay]. */
    @Volatile
    var serverFailure: Pair<String, String>? = null

    /** The last file of the listener's own library that was no longer there. */
    var missingFile: String? = null

    /** The last failure of a source the current song is pinned to: the request and its reason. */
    var pinnedFailure: Pair<String, String>? = null

    /** The last request that only failed because its sources want a sign-in, and what to say. */
    var signInFailure: Pair<String, String>? = null

    /**
     * Tells the user that [title] could not be played. The foreground app shows an in-app message.
     * In the background, the failure is posted as a silent notification. Must run on the main thread.
     */
    fun showCouldNotPlay(appContext: Context, query: String, title: String, offline: Boolean = false) {
        if (DataMode.offlineNow() && !ServerLibrary.isServer(query) &&
            !PlaybackTransitionGuard.isLocalFile(query)
        ) {
            // Offline mode is the listener's choice: the song simply has no copy on the phone.
            if (isAppForeground()) {
                AppNotice.show(Lang.t("Not saved for offline"))
            }
            return
        }
        when {
            ServerLibrary.isServer(query) -> showServerFailure(appContext, query, title, offline)
            RadioDirectory.isRadio(query) -> showStationFailure(appContext, query, title, offline)
            PlaybackTransitionGuard.isLocalFile(query) -> showFileFailure(appContext, query, title)
            else -> showSourceFailure(appContext, query, title, offline)
        }
    }

    /** The part of [showCouldNotPlay] for a song of a server library. */
    private fun showServerFailure(appContext: Context, query: String, title: String, offline: Boolean) {
        // A server song names the extension's reason, for example a refused sign-in.
        val ownServer = ServerLibrary.onOwnServer(appContext, query)
        val reason = serverFailure?.takeIf { it.first == query }?.second?.ifBlank { null }
            ?: when {
                !ownServer -> "Not available"
                offline -> "Connect to reach your server"
                else -> "Your server didn't play this"
            }
        serverFailure = null
        if (isAppForeground()) {
            val text = Lang.t(reason)
            val kind = AppNoticeKind.WARNING
            val shownMs = AppNotice.LONG_MS
            // A text of the extension can be in another language. One about the listener's own
            // server can name its address, so it is not sent to the translator.
            if (ownServer || text != reason) {
                AppNotice.show(text, kind, shownMs)
            } else {
                NoticeTranslator.show(appContext, text, kind, shownMs)
            }
        } else {
            postCouldNotPlay(appContext, title)
        }
    }

    /** The part of [showCouldNotPlay] for a file of the listener's own library. */
    private fun showFileFailure(appContext: Context, query: String, title: String) {
        if (!isAppForeground()) return postCouldNotPlay(appContext, title)
        if (query.startsWith("content://media/") && !LocalLibraryStore.hasAudioPermission(appContext)) {
            AppNotice.show(Lang.t("Allow access to music files"), AppNoticeKind.WARNING, AppNotice.LONG_MS, Lang.t("Allow access")) {
                openAppSettings(appContext)
            }
            return
        }
        AppNotice.show(Lang.t(if (missingFile == query) "No longer available" else "Couldn't play this track"), AppNoticeKind.WARNING, AppNotice.LONG_MS)
    }

    /** The part of [showCouldNotPlay] for a radio station. */
    private fun showStationFailure(appContext: Context, query: String, title: String, offline: Boolean) {
        // A station that did not start leaves the recently played list and names the cause.
        RadioDirectory.forget(appContext, query)
        if (isAppForeground()) {
            AppNotice.show(
                Lang.t(
                    if (offline) "Radio needs internet" else "This station isn't available",
                ),
                AppNoticeKind.WARNING,
                AppNotice.LONG_MS,
            )
        } else {
            postCouldNotPlay(appContext, title)
        }
    }

    /** The part of [showCouldNotPlay] for a song that sources can play. */
    private fun showSourceFailure(appContext: Context, query: String, title: String, offline: Boolean) {
        // Optional providers decline independently. Offer sign-in only for the source pinned to this track.
        val pinnedSong = songOf(query)
        // A chosen source that already gave way to the automatic order is not offered again.
        val pin = pinnedSong?.let { pinOf(appContext, query, it) } ?: PluginRoutes.Pin.None
        val pinnedProvider = pin as? PluginRoutes.Pin.Host
        val signIn = ExtensionEvents.lastSignInNeeded.value
            ?.takeIf { !offline && it.trackKey == query && it.extensionId == pinnedProvider?.providerId }
            ?.takeIf { !SpotishitPlugins.signInWouldNotHelp(appContext, it.extensionId) }
        val directRateLimited = !offline && PlaybackStart.isHttpRateLimited()
        // A pinned source's own reason, for example "Lossless FLAC has no stream for this song".
        val pinnedReason = pinnedFailure?.takeIf { it.first == query && pinnedProvider != null }?.second
        if (pinnedFailure?.first == query) pinnedFailure = null
        val signInReason = signInFailure?.takeIf { it.first == query && !offline }?.second
        if (signInFailure?.first == query) signInFailure = null
        if (isAppForeground()) {
            if (signIn == null && pin !is PluginRoutes.Pin.None && pinnedSong != null && !directRateLimited && !offline) {
                // The song has a source chosen under This song and that source did not play it.
                // The button removes the choice and starts the song with the automatic order.
                // The reason can be the source's own text, so it is shown in the app's language.
                NoticeTranslator.show(
                    appContext,
                    pinnedReason ?: Lang.t("The chosen source didn't play it"),
                    AppNoticeKind.WARNING,
                    // Longer than other warnings, so there is time to reach the button.
                    PINNED_FAILURE_NOTICE_MS,
                    Lang.t("Use automatic"),
                ) {
                    PluginRoutes.clearPin(appContext, pinnedSong)
                    playWithoutPin(query)
                }
                return
            }
            if (signIn == null && signInReason != null && !directRateLimited) {
                // The source's own words, for example that it requires sign-in.
                NoticeTranslator.show(appContext, signInReason, AppNoticeKind.WARNING, AppNotice.LONG_MS)
            } else if (signIn != null) {
                ExtensionEvents.emit(
                    ExtensionEvent.PlaybackSignInPrompt(
                        extensionId = signIn.extensionId,
                        extensionName = signIn.extensionName,
                    ),
                )
            } else if (directRateLimited) {
                PlaybackStart.notifyDirectRateLimited(false, false, true)
            } else if (!offline && DirectDeviceVerdict.unavailable(appContext) &&
                !PluginRoutes.streamRouted(query)
            ) {
                // Direct is declined on this device and nothing else can stream, so every song
                // would fail the same way. The message says so and points to the extensions.
                ExtensionEvents.emit(ExtensionEvent.NoSourceOnDevice)
            } else if (!offline && !signedIn(appContext) && !PluginRoutes.streamRouted(query)) {
                ExtensionEvents.emit(ExtensionEvent.NoSource)
            } else {
                ExtensionEvents.emit(ExtensionEvent.PlaybackUnavailable)
            }
        } else if (directRateLimited) {
            postRateLimit(appContext, title, PlaybackStart.backoffRemainingSeconds(), waitingToRetry = false)
        } else {
            postCouldNotPlay(appContext, title)
        }
    }

    /** Whether the listener was told about the outage that lasts, see [showOutage]. */
    private var outageShown = false

    /**
     * Says once, while the app is on screen, that servers do not answer: one message for the whole
     * outage, however many songs and tries it takes. Must run on the main thread.
     */
    fun showOutage() {
        if (outageShown || !isAppForeground()) return
        outageShown = true
        AppNotice.show(Lang.t("The server did not answer"))
    }

    /** Songs play again, so the next outage is a new one. */
    fun outageOver() {
        outageShown = false
    }

    /** Whether there is an account that Direct can play with. */
    private fun signedIn(appContext: Context): Boolean =
        SpotifySession.spDc(appContext).isNotEmpty() || TvSyncStreamBridge.hasPlaybackAccount(appContext)

    /** Returns true when the app has a visible activity. A playing foreground service alone does not count. */
    fun isAppForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    /**
     * Posts a silent notification informing the user that Direct playback failed or is waiting
     * because the provider returned an HTTP 429 rate-limit response.
     */
    fun postRateLimit(
        appContext: Context,
        title: String,
        retryAfterSeconds: Int,
        waitingToRetry: Boolean,
    ) {
        val waitText = when {
            retryAfterSeconds <= 0 -> null
            retryAfterSeconds < 60 -> "${retryAfterSeconds}s"
            retryAfterSeconds % 60 == 0 -> "${retryAfterSeconds / 60}m"
            else -> "${retryAfterSeconds / 60}m ${retryAfterSeconds % 60}s"
        }
        val detail = when {
            waitingToRetry && waitText != null -> Lang.format("Retrying in {}", waitText)
            waitingToRetry -> "Waiting to retry"
            waitText != null -> Lang.format("Try again in {} or switch to another extension", waitText)
            else -> "Try again shortly or switch to another extension"
        }
        val content = if (title.isNotBlank()) "$title — ${Lang.view(detail)}" else Lang.view(detail)
        post(appContext, Lang.view("Direct playback rate-limited"), content)
    }

    private fun postCouldNotPlay(appContext: Context, title: String) {
        post(appContext, Lang.view("Couldn't play this track"), title.ifBlank { "Spotishit" })
    }

    /**
     * Posts a silent notification. It uses a fixed id, so a later failure replaces an earlier one
     * instead of stacking. Without the notification permission the system drops it.
     */
    private fun post(appContext: Context, title: String, text: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(PLAYBACK_ERROR_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    PLAYBACK_ERROR_CHANNEL,
                    Lang.view("Playback problems"),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification = NotificationCompat.Builder(appContext, PLAYBACK_ERROR_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        manager.notify(PLAYBACK_ERROR_NOTIFICATION_ID, notification)
    }
}
