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
package com.music.spotui.stream

import android.content.Context
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.host.PluginHostError
import java.io.File

/**
 * The reason a download failed as the listener reads it on the song's row: which source could not
 * answer, and why.
 */
internal object DownloadFailures {
    /**
     * The reason in [error], or null when it tells nothing a listener could use. Of several sources, one
     * that needs a sign-in is named first, because the listener can do something about it, then one that
     * is busy and then one that did not answer. [nameOf] gives the name of a source, and [offline] tells
     * whether the phone has no connection.
     */
    fun reason(error: PluginHostError, offline: Boolean, nameOf: (String) -> String): String? {
        if (offline) return Lang.t("You're offline")
        if (nobodyHas(error)) return DownloadRules.message(DownloadRules.Failure.UNAVAILABLE)
        val tried = if (error is PluginHostError.AllProvidersFailed) error.attempts.map { it.providerId to it.error } else emptyList()
        for ((text, applies) in REASONS) {
            val source = tried.firstOrNull { applies(it.second) } ?: continue
            return Lang.format(text, Lang.name(nameOf(source.first)))
        }
        return null
    }

    /** Whether [file], which was not saved, is still there because the phone has no room for a second copy of it. */
    fun noRoom(context: Context, file: File?): Boolean =
        file != null && file.isFile && context.filesDir.usableSpace < file.length() + SPARE_BYTES

    /** What a save needs besides the song: its tags, its cover and the entry in the download list. */
    private const val SPARE_BYTES = 4L * 1024 * 1024

    private val REASONS: List<Pair<String, (PluginHostError) -> Boolean>> = listOf(
        "{} needs you to sign in again" to { code(it) == ErrorCode.ERROR_AUTH_REQUIRED },
        "{} is receiving too many requests right now" to { code(it) == ErrorCode.ERROR_RATE_LIMITED },
        "Couldn't reach {}" to {
            code(it) == ErrorCode.ERROR_NETWORK || it is PluginHostError.BindingFailed || it is PluginHostError.RemoteDead ||
                it is PluginHostError.Timeout
        },
    )

    private fun code(error: PluginHostError): Int? = (error as? PluginHostError.PluginReported)?.pluginError?.code
}
