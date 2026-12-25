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
package com.music.spotui.extensions

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runtime events emitted by the extension host and observed by the application shell.
 */
sealed interface ExtensionEvent {
    /**
     * Emitted when an extension that requires sign-in is skipped because the user is signed out.
     */
    data class SignInNeeded(
        val extensionId: String,
        val extensionName: String,
        val trackKey: String? = null,
    ) : ExtensionEvent

    /**
     * Emitted when playback could not find any playable source because one or more extensions
     * require sign-in.
     */
    data class PlaybackSignInPrompt(
        val extensionId: String,
        val extensionName: String,
    ) : ExtensionEvent

    /** Emitted when playback stops after exhausting the available sources. */
    data object PlaybackUnavailable : ExtensionEvent

    /**
     * Emitted instead of [PlaybackUnavailable] when the license service has declined Direct on
     * this device (see DirectDeviceVerdict) and no installed extension can stream, so no source
     * is left that could play any song.
     */
    data object NoSourceOnDevice : ExtensionEvent

    /**
     * Emitted instead of [PlaybackUnavailable] when no account is signed in and no extension can
     * stream, so an extension is what the listener needs.
     */
    data object NoSource : ExtensionEvent

    /**
     * Emitted when Direct playback fails or is deferred because requests are temporarily
     * rate-limited.
     */
    /**
     * Emitted when an extension that uses the Spotify session was rate limited and no other
     * account was free to take over. The shell suggests adding more accounts.
     */
    data class MoreAccountsSuggested(
        val extensionName: String,
        val retryAfterSeconds: Int,
    ) : ExtensionEvent

    data class DirectRateLimited(
        val retryAfterSeconds: Int = 0,
        val waitingToRetry: Boolean = false,
        val fellBackToAnotherSource: Boolean = false,
    ) : ExtensionEvent
}

/**
 * Process-wide bus for extension lifecycle events that surface in the main shell.
 */
object ExtensionEvents {
    private val _events = MutableSharedFlow<ExtensionEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ExtensionEvent> = _events.asSharedFlow()

    private val _lastSignInNeeded = MutableStateFlow<ExtensionEvent.SignInNeeded?>(null)
    val lastSignInNeeded: StateFlow<ExtensionEvent.SignInNeeded?> = _lastSignInNeeded.asStateFlow()

    fun emit(event: ExtensionEvent) {
        if (event is ExtensionEvent.SignInNeeded) {
            _lastSignInNeeded.value = event
        }
        _events.tryEmit(event)
    }
}
