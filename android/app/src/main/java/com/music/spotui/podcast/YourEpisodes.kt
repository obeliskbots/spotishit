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
package com.music.spotui.podcast

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The account's "Your Episodes" list: whether an episode is saved there, and saving it or taking
 * it out. The state of the episodes asked for in this session is kept in memory, for the account
 * that was signed in then.
 */
object YourEpisodes {
    private const val TAG = "YourEpisodes"

    private class State(val generation: Long, val saved: Boolean)

    private val states = ConcurrentHashMap<String, State>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _revision = MutableStateFlow(0)

    /** Changes whenever the state of an episode does. */
    val revision: StateFlow<Int> = _revision

    /** The request that reads whether an episode is saved; tests replace it. */
    @Volatile
    internal var reader: suspend (uri: String) -> Result<Boolean> = { uri -> Spotify.inLibrary(listOf(uri)).map { it.single() } }

    /** The request that saves an episode or takes it out; tests replace it. */
    @Volatile
    internal var sender: suspend (uri: String, saved: Boolean) -> Result<Unit> = { uri, saved ->
        if (saved) Spotify.addToLibrary(listOf(uri)) else Spotify.removeFromLibrary(listOf(uri))
    }

    /** Makes the account's session ready for a request; tests replace it. */
    @Volatile
    internal var session: suspend (Context) -> Boolean = { SpotifyTokenProvider.ensureToken(it.applicationContext) }

    /** Whether [episodeId] is saved as far as this session knows, or null. */
    fun known(episodeId: String): Boolean? =
        states[episodeId]?.takeIf { it.generation == HomeCache.generation() }?.saved

    /** Asks the account whether [episodeId] is saved, unless it is known; [known] has the answer then. */
    suspend fun lookUp(context: Context, episodeId: String) {
        if (known(episodeId) != null) return
        val generation = HomeCache.generation()
        val saved = withContext(Dispatchers.IO) {
            if (!session(context)) return@withContext null
            reader(uri(episodeId)).onFailure { Log.w(TAG, "episode state not read: ${it.message}") }.getOrNull()
        } ?: return
        // A change made since the question counts more than its answer.
        if (known(episodeId) == null) keep(episodeId, generation, saved)
    }

    /** Saves [episodeId] or takes it out, and returns whether the account confirmed it. The state follows at once. */
    suspend fun set(context: Context, episodeId: String, save: Boolean): Boolean {
        val generation = HomeCache.generation()
        val before = known(episodeId)
        keep(episodeId, generation, save)
        val ok = withContext(Dispatchers.IO) {
            session(context) && sender(uri(episodeId), save).onFailure { Log.w(TAG, "episode not saved: ${it.message}") }.isSuccess
        }
        // A newer tap or an account change wins over the rollback of an older failed request.
        if (!ok && HomeCache.generation() == generation && known(episodeId) == save) {
            keep(episodeId, generation, before ?: !save)
        }
        return ok
    }

    /** Saves [episodeId] or takes it out for a button or menu row, and says so when that failed. */
    fun change(context: Context, episodeId: String, save: Boolean) {
        val app = context.applicationContext
        scope.launch {
            if (!set(app, episodeId, save)) AppNotice.error(Lang.t("Couldn't update your library"))
        }
    }

    private fun keep(episodeId: String, generation: Long, saved: Boolean) {
        states[episodeId] = State(generation, saved)
        _revision.update { it + 1 }
    }

    private fun uri(episodeId: String) = "spotify:episode:$episodeId"
}

/** Whether [episodeId] is in "Your Episodes"; the account is asked once, and changes are followed. */
@Composable
fun rememberEpisodeSaved(episodeId: String): Boolean {
    val context = LocalContext.current
    val revision by YourEpisodes.revision.collectAsState()
    LaunchedEffect(episodeId) { YourEpisodes.lookUp(context, episodeId) }
    return remember(episodeId, revision) { YourEpisodes.known(episodeId) == true }
}
