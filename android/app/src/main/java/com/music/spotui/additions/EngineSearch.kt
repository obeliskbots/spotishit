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

package com.music.spotui.additions

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The engines the Add to this playlist page searches and what they answered while the page is
 * open. The page opens with Spotify's catalog; when it looks for [gone], a song Spotify no longer
 * plays, it opens with [ALL] engines together, the same recording first.
 */
@Stable
internal class EngineSearch(
    private val gone: SongsModel?,
    private val available: (Context) -> List<SongEngine> = SongEngines::available,
) {
    /** The engines with a chip; until they are read there is only Spotify. */
    var engines by mutableStateOf(listOf(SongEngines.spotify))
        private set

    /** The id of the engine whose chip is chosen, or [ALL]. */
    var chosen by mutableStateOf(if (gone != null) ALL else SongEngines.SPOTIFY)

    /** The engines with a tile under "Extensions": all but Spotify, and the music on this phone. */
    var extensions by mutableStateOf(emptyList<SongEngine>())
        private set

    /** Whether "Extensions" is open. Its [extension] is then asked alone, whatever chip is [chosen]. */
    var extensionsOpen by mutableStateOf(false)

    private var tile by mutableStateOf("")

    /** The engine whose tile is chosen, at first the first one; null while "Extensions" is closed. */
    val extension: SongEngine?
        get() = if (extensionsOpen) extensions.firstOrNull { it.id == tile } ?: extensions.firstOrNull() else null

    /** True once the engines have been read, so they can be asked. */
    var ready by mutableStateOf(false)
        private set

    private val answers = mutableStateMapOf<Pair<String, String>, Result<List<AddCandidate>>>()

    /** True when the page's own search of the catalog answers, which also completes words while typing. */
    val inCatalog: Boolean get() = !extensionsOpen && chosen == SongEngines.SPOTIFY

    /** The chips by id and name, or none when there is only one engine to search. */
    val chips: List<Pair<String, String>>
        get() = when {
            engines.size < 2 -> emptyList()
            gone != null -> listOf(ALL to "All") + engines.map { it.id to it.name }
            else -> engines.map { it.id to it.name }
        }

    suspend fun open(context: Context) {
        engines = withContext(Dispatchers.IO) { available(context.applicationContext) }
        extensions = engines.filter { it.id != SongEngines.SPOTIFY } + PhoneMusic.engine(context.applicationContext)
        ready = true
    }

    /** Chooses the tile of [engine]. */
    fun choose(engine: SongEngine) {
        tile = engine.id
    }

    /** Asks the chosen engines for [text] unless they have answered it. */
    suspend fun read(text: String) = coroutineScope {
        if (!ready) return@coroutineScope
        val together = !extensionsOpen && chosen == ALL
        for (engine in asked()) {
            val key = engine.id to text
            if (answers[key]?.isSuccess == true) continue
            answers.remove(key)
            launch { answers[key] = if (together) engine.search(text, TOGETHER_MS) else engine.search(text) }
        }
    }

    /** What is found for [text]: null while the chosen engines are asked, a failure when none could answer. */
    fun found(text: String): Result<List<AddCandidate>>? {
        if (!ready) return null
        val lists = asked().map { answers[it.id to text] ?: return null }
        val songs = lists.mapNotNull { it.getOrNull() }
        return when {
            songs.isEmpty() -> lists.first()
            gone != null -> Result.success(Replacements.ranked(gone, songs))
            else -> Result.success(songs.first())
        }
    }

    private fun asked(): List<SongEngine> = when {
        extensionsOpen -> listOfNotNull(extension)
        chosen == ALL -> engines
        else -> engines.filter { it.id == chosen }
    }

    companion object {
        /** Stands for all engines together. */
        const val ALL = "all"

        /** How long the engines may take when they are asked together, so a slow one holds up no other. */
        private const val TOGETHER_MS = 5_000L
    }
}
