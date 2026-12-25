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

import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.plugin.host.dispatch.tellsNoFile

/**
 * What the sources said about one song whose search was stopped and begins again. One that has no file
 * of the song is not asked a second time, which would start its extension again for the same answer.
 */
internal class EarlierAnswers {
    private val without = LinkedHashMap<String, PluginHostError>()
    private var last: String? = null

    /** The sources that have no file of the song. */
    @Synchronized
    fun without(): Set<String> = without.keys.toSet()

    /** Takes note of what the sources answer during a search. */
    @Synchronized
    fun note(step: DownloadStep) {
        when (step) {
            is DownloadStep.Refused -> {
                last = step.providerId
                if (step.error.tellsNoFile) without[step.providerId] = step.error
            }
            // The last answer came without a connection, which tells nothing about the song.
            is DownloadStep.Offline -> last?.let(without::remove)
            else -> Unit
        }
    }

    /** The [error] that ended the search, with the answers of the sources that were left out of it. */
    @Synchronized
    fun completed(error: PluginHostError): PluginHostError {
        if (error !is PluginHostError.AllProvidersFailed) return error
        val asked = error.attempts.mapTo(HashSet()) { it.providerId }
        return error.copy(attempts = without.filterKeys { it !in asked }.map { (id, why) -> ProviderAttemptError(id, why) } + error.attempts)
    }
}
