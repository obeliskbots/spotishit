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

package com.music.spotui.plugin.host.binding

import com.music.spotui.plugin.api.v1.LyricsResult
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.debug.ExtensionDebug

/** Closes the files of a stream that nothing will read. */
internal fun StreamResult.closeDescriptors() {
    runCatching { streamFd?.close() }
    runCatching { introPrefixFd?.close() }
}

/**
 * Runs when a call returns whose result no caller received, because the caller's deadline
 * passed or the caller was cancelled. File descriptors in the result are closed here.
 */
internal fun closeUnclaimed(pluginId: String, operationName: String, value: Any?) {
    closeFiles(value)
    CallJournal.call(
        pluginId, ExtensionDebug.Level.INFO,
        "$operationName returned after its caller stopped waiting; the result was closed",
    )
}

private fun closeFiles(value: Any?) {
    when (value) {
        is PluginHostResult.Success<*> -> closeFiles(value.value)
        is StreamResult -> value.closeDescriptors()
        is LyricsResult -> value.contentFd?.let { runCatching { it.close() } }
        is AutoCloseable -> runCatching { value.close() }
    }
}
