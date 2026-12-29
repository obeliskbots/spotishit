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

package com.music.spotui.plugin.host.dispatch

import android.os.ParcelFileDescriptor
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.LyricsQuery
import com.music.spotui.plugin.api.v1.LyricsResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.binding.SESSION_NOT_RUNNING
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Asks the lyrics providers in order until one has the lyrics of a song. [completeIdentity] fills
 * in the ISRC and the length of a track.
 */
internal class LyricsSearch(
    private val registry: ProviderRegistry,
    private val bindingManager: PluginBindingManager,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig,
    private val ioDispatcher: CoroutineDispatcher,
    private val effects: FailureEffects,
    private val completeIdentity: suspend (TrackDescriptor) -> TrackDescriptor,
) {
    /**
     * Fetches lyrics for [query] with a budget of 4,000 ms for each provider. With [startStopped]
     * false an extension is asked only while its process is already running: the running session is
     * held for the length of the call (see [PluginBindingManager.holdLeaseIfBound]), and an
     * extension that is not running is added to [omitted] instead of being started. Built-in
     * providers are always asked. The track identity is completed only when a candidate is actually
     * asked. When [usable] is given, an answer it rejects (for example content the caller cannot
     * read) counts as not found and the next provider is asked.
     */
    suspend fun fetch(
        query: LyricsQuery,
        startStopped: Boolean,
        omitted: MutableList<String>?,
        usable: ((ResolvedLyrics) -> Boolean)?,
    ): PluginHostResult<ResolvedLyrics> {
        val conditions = deviceConditionsProvider.current()
        var completed: LyricsQuery? = null
        suspend fun enrichedQuery(): LyricsQuery = completed
            ?: query.copy(track = conditions.applyHintsTo(completeIdentity(query.track))).also { completed = it }
        val candidates = registry.getOrderedProviders(
            capability = ProviderCapability.LYRICS,
            networkType = conditions.networkType,
        )
        val attempts = mutableListOf<ProviderAttemptError>()
        for (candidate in candidates) {
            val hold = if (candidate is ProviderCandidate.External && !startStopped) {
                bindingManager.holdLeaseIfBound(candidate.id) ?: run {
                    omitted?.add(candidate.id)
                    null
                } ?: continue
            } else {
                null
            }
            val answer = try {
                ask(candidate, enrichedQuery(), onlyIfBound = hold != null)
            } finally {
                hold?.close()
            }
            val lyrics = when (answer) {
                is PluginHostResult.Success -> read(candidate.id, answer.value, usable)
                is PluginHostResult.Failure -> answer
            }
            when (lyrics) {
                is PluginHostResult.Success -> return lyrics
                is PluginHostResult.Failure -> {
                    if (hold != null && (lyrics.error as? PluginHostError.BindingFailed)?.message == SESSION_NOT_RUNNING) {
                        omitted?.add(candidate.id)
                        continue
                    }
                    attempts += ProviderAttemptError(candidate.id, lyrics.error)
                    if (answer is PluginHostResult.Failure) effects.handle(candidate, lyrics.error)
                }
            }
        }
        return PluginHostResult.Failure(PluginHostError.AllProvidersFailed("lyrics", attempts))
    }

    /**
     * Asks [candidate]. A held session is used as it is ([onlyIfBound]): if it was unbound while
     * the track identity was completed, the call fails instead of binding the extension again.
     */
    private suspend fun ask(
        candidate: ProviderCandidate,
        query: LyricsQuery,
        onlyIfBound: Boolean,
    ): PluginHostResult<LyricsResult> = when (candidate) {
        is ProviderCandidate.BuiltIn -> candidate.provider.fetchLyrics(query)
        is ProviderCandidate.External -> bindingManager.execute(
            plugin = candidate.plugin,
            operationName = "fetchLyrics",
            timeoutMs = timeoutConfig.fetchLyricsTimeoutMs,
            onlyIfBound = onlyIfBound,
        ) { session ->
            withPart(candidate.id, PluginContract.Capability.CAP_LYRICS, session.lyricsProvider) { lyrics ->
                val response = lyrics.fetchLyrics(query)
                if (response == null) {
                    PluginHostResult.Failure(
                        PluginHostError.BindingFailed(candidate.id, "fetchLyrics returned null"),
                    )
                } else if (!response.found) {
                    // A negative answer is turned into a failure here, so a descriptor it
                    // carries reaches no other code and is closed now.
                    response.contentFd?.let { runCatching { it.close() } }
                    notFound(candidate.id, response)
                } else {
                    PluginHostResult.Success(response)
                }
            }
        }
    }

    /** The lyrics in [result] as text, or a failure when there are none that [usable] accepts. */
    private suspend fun read(
        providerId: String,
        result: LyricsResult,
        usable: ((ResolvedLyrics) -> Boolean)?,
    ): PluginHostResult<ResolvedLyrics> {
        if (!result.found) return notFound(providerId, result)
        val resolved = ResolvedLyrics(
            providerId = providerId,
            result = result,
            resolvedContent = readLyricsContent(result),
        )
        if (usable != null && !usable(resolved)) {
            return PluginHostResult.Failure(
                reported(providerId, PluginContract.ErrorCode.ERROR_NOT_FOUND, "Lyrics could not be read"),
            )
        }
        return PluginHostResult.Success(resolved)
    }

    private fun notFound(providerId: String, result: LyricsResult): PluginHostResult.Failure =
        PluginHostResult.Failure(
            result.error?.let { PluginHostError.PluginReported(providerId, it) }
                ?: reported(providerId, PluginContract.ErrorCode.ERROR_NOT_FOUND, "Lyrics not found"),
        )

    private suspend fun readLyricsContent(result: LyricsResult): String? {
        if (result.content != null) {
            try {
                result.contentFd?.close()
            } catch (_: IOException) {
            }
            return result.content
        }
        val fd = result.contentFd ?: return null
        return withContext(ioDispatcher) {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                try {
                    while (total < MAX_LYRICS_FD_BYTES) {
                        val read = input.read(buf, 0, minOf(buf.size, MAX_LYRICS_FD_BYTES - total))
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        total += read
                    }
                } catch (err: IOException) {
                    // No readable lyrics from this extension; the caller asks the next one.
                    return@withContext null
                }
                out.toString(StandardCharsets.UTF_8.name())
            }
        }
    }

    private companion object {
        const val MAX_LYRICS_FD_BYTES: Int = 4 * 1024 * 1024
    }
}
