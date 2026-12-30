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
package com.music.spotui.podcast.npv

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.Podcasts
import com.music.spotui.podcast.ShowInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What Now Playing shows for the playing podcast episode besides the player: its description
 * and release date, the show (with its follow state), the read-along transcript, the chapters
 * and the listener comments. Each part is loaded on its own and stays null or empty when the
 * service has none or the request fails, so its section is simply left out.
 *
 * The parts of the last few episodes are kept in memory, so returning to Now Playing or going
 * back to an earlier episode shows them at once.
 */
object EpisodeNow {
    private const val TAG = "SpotishitEpisodeNow"
    private const val KEPT = 6

    /** The extras of one episode. */
    data class Extras(
        val episodeId: String,
        val title: String = "",
        val description: String = "",
        /** The description with its links, as [EpisodeText] reads it. */
        val html: String = "",
        val releaseIso: String = "",
        val durationMs: Long = 0L,
        val show: ShowInfo? = null,
        val transcript: Transcript? = null,
        val chapters: List<Chapter> = emptyList(),
        /** True when the chapters were read from timestamps in the description. */
        val chaptersFromDescription: Boolean = false,
        val comments: CommentPage? = null,
        val commentsLoaded: Boolean = false,
        val loaded: Boolean = false,
    )

    /** The extras of the playing episode, or null while no episode is shown. */
    var current by mutableStateOf<Extras?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val kept = LinkedHashMap<String, Extras>()
    private var job: Job? = null
    private val loadingMore = HashSet<String>()

    /** The id of the episode in [request] (`episode:<id>`), or null for any other item. */
    fun episodeId(request: String?): String? =
        request?.takeIf { it.startsWith("episode:") }?.removePrefix("episode:")?.substringBefore('?')?.takeIf { it.isNotBlank() }

    /** Shows the extras of [episodeId], loading what is not yet known. */
    fun show(context: Context, episodeId: String) {
        if (current?.episodeId == episodeId && (current?.commentsLoaded == true || job?.isActive == true)) return
        val known = synchronized(kept) { kept[episodeId] }
        current = known ?: Extras(episodeId)
        if (known?.loaded == true && known.commentsLoaded) return
        job?.cancel()
        val app = context.applicationContext
        job = scope.launch {
            try {
                // The episode's own page may have read everything but the comments already.
                if (known?.loaded != true) load(app, episodeId)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                android.util.Log.w("Spotishit", "episode page not loaded", error)
            }
            loadComments(app, episodeId)
        }
    }

    /**
     * The extras of [episodeId] for its own page, without changing what Now Playing shows: the
     * kept ones, or first the description and the show and then the chapters and the transcript
     * as well. Now Playing uses the same copy when the episode plays later.
     */
    fun page(context: Context, episodeId: String): Flow<Extras> = flow {
        // The same episode may be loading for Now Playing at this moment.
        if (current?.episodeId == episodeId) job?.takeIf { it.isActive && current?.loaded != true }?.join()
        val known = synchronized(kept) { kept[episodeId] }
        if (known?.loaded != true) load(context.applicationContext, episodeId) { emit(it) }
        synchronized(kept) { kept[episodeId] }?.let { emit(it) }
    }.flowOn(Dispatchers.Main.immediate)

    private fun publish(next: Extras) {
        synchronized(kept) {
            kept.remove(next.episodeId)
            kept[next.episodeId] = next
            while (kept.size > KEPT) kept.remove(kept.keys.first())
        }
        if (current?.episodeId == next.episodeId) current = next
    }

    private fun update(episodeId: String, change: (Extras) -> Extras) {
        val base = synchronized(kept) { kept[episodeId] } ?: current?.takeIf { it.episodeId == episodeId } ?: Extras(episodeId)
        publish(change(base))
    }

    /** Reads everything but the comments. [onText] receives the description and the show before the slower parts. */
    private suspend fun load(app: Context, episodeId: String, onText: suspend (Extras) -> Unit = {}) {
        val signedIn = withContext(Dispatchers.IO) { SpotifyTokenProvider.ensureToken(app) }
        if (!signedIn) withContext(Dispatchers.IO) { SpotifyTokenProvider.ensurePublicCatalogToken(app) }
        val details = scope.async(Dispatchers.IO) { Podcasts.details(episodeId).getOrNull() }
        val npv = scope.async(Dispatchers.IO) { Spotify.episodeNowPlaying(episodeId).getOrNull() }
        val transcript = scope.async(Dispatchers.IO) {
            if (!signedIn || !PodcastExtras.showCaptions(app)) null
            // Read here as well: the transcript of a long episode keeps a slow phone busy for some time.
            else EpisodeParsers.transcript(Spotify.episodeTranscript(episodeId).onFailure { Log.d(TAG, "transcript: ${it.message}") }.getOrNull())
        }
        val listed = scope.async(Dispatchers.IO) {
            if (!signedIn) null else Spotify.episodeChapters(episodeId).onFailure { Log.d(TAG, "chapters: ${it.message}") }.getOrNull()
        }
        val episode = details.await()
        val npvShow = EpisodeParsers.npvShow(npv.await())
        val showId = episode?.showId?.ifBlank { null } ?: npvShow?.id
        val show = showId?.let { id ->
            withContext(Dispatchers.IO) { Podcasts.show(app, id).getOrNull() }
                ?: npvShow?.let { ShowInfo(it.id, it.name, it.publisher, it.description, it.cover, Podcasts.followed.value?.any { s -> s.id == it.id } == true) }
        }
        val durationMs = episode?.durationMs ?: 0L
        val description = npvShow?.episodeDescription?.ifBlank { null } ?: EpisodeParsers.plain(episode?.description.orEmpty())
        val text = Extras(
            episodeId = episodeId,
            title = episode?.name.orEmpty(),
            description = description,
            html = episode?.htmlDescription?.ifBlank { null } ?: npvShow?.episodeHtml?.ifBlank { null } ?: episode?.description.orEmpty(),
            releaseIso = episode?.releaseDate.orEmpty(),
            durationMs = durationMs,
            show = show,
        )
        onText(text)
        val fromList = EpisodeParsers.chaptersFromList(listed.await(), durationMs)
        val captions = transcript.await()
        val fromText = if (fromList.isEmpty()) EpisodeParsers.chaptersFromDescription(episode?.description.orEmpty().ifBlank { description }, durationMs) else emptyList()
        update(episodeId) {
            it.copy(
                title = text.title,
                description = text.description,
                html = text.html,
                releaseIso = text.releaseIso,
                durationMs = durationMs,
                show = show,
                transcript = captions,
                chapters = fromList.ifEmpty { fromText },
                chaptersFromDescription = fromList.isEmpty() && fromText.isNotEmpty(),
                // Without an answer (no connection) the next page or Now Playing asks again.
                loaded = episode != null || npvShow != null,
            )
        }
    }

    private suspend fun loadComments(app: Context, episodeId: String) {
        try {
            val signedIn = withContext(Dispatchers.IO) { SpotifyTokenProvider.ensureToken(app) }
            if (signedIn && PodcastExtras.showComments(app)) {
                val page = withContext(Dispatchers.IO) {
                    Spotify.episodeComments(episodeId).onFailure { Log.d(TAG, "comments: ${it.message}") }.getOrNull()
                }
                update(episodeId) { it.copy(comments = EpisodeParsers.comments(page), commentsLoaded = true) }
            } else {
                update(episodeId) { it.copy(commentsLoaded = true) }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("Spotishit", "episode comments not loaded", error)
            update(episodeId) { it.copy(commentsLoaded = true) }
        }
    }

    /** Loads the next page of comments of the shown episode, if there is one. */
    fun moreComments() {
        val shown = current ?: return
        val token = shown.comments?.nextToken ?: return
        if (!loadingMore.add(shown.episodeId)) return
        scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { EpisodeParsers.comments(Spotify.episodeComments(shown.episodeId, token).getOrNull()) } ?: return@launch
                update(shown.episodeId) { now ->
                    val before = now.comments ?: return@update now
                    now.copy(comments = before.copy(comments = (before.comments + page.comments).distinctBy { it.uri }, nextToken = page.nextToken))
                }
            } finally {
                loadingMore.remove(shown.episodeId)
            }
        }
    }

    /** Loads every reply to [comment] and puts them in its place. */
    fun loadReplies(comment: EpisodeComment) {
        val shown = current ?: return
        scope.launch {
            val all = mutableListOf<CommentReply>()
            var token: String? = null
            do {
                val page = withContext(Dispatchers.IO) { EpisodeParsers.replies(Spotify.commentReplies(comment.uri, token).getOrNull()) } ?: break
                all += page.replies
                token = page.nextToken
            } while (token != null && all.size < 200)
            if (all.isEmpty()) return@launch
            replaceComment(shown.episodeId, comment.uri) { it.copy(replies = all.distinctBy { r -> r.uri }, replyCount = maxOf(it.replyCount, all.size)) }
        }
    }

    private fun replaceComment(episodeId: String, uri: String, change: (EpisodeComment) -> EpisodeComment) {
        update(episodeId) { now ->
            val page = now.comments ?: return@update now
            now.copy(comments = page.copy(comments = page.comments.map { if (it.uri == uri) change(it) else it }))
        }
    }

    /** The reaction Now Playing sets with the heart button. */
    const val HEART = "❤️"

    /**
     * Adds or removes the account's heart on [comment]. The count changes at once and is put back
     * when the service refuses the change.
     */
    fun toggleHeart(comment: EpisodeComment) {
        val shown = current ?: return
        val on = comment.myReaction == null
        replaceComment(shown.episodeId, comment.uri) {
            it.copy(myReaction = if (on) HEART else null, reactions = (it.reactions + if (on) 1 else -1).coerceAtLeast(0))
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Spotify.setCommentReaction(comment.uri, if (on) HEART else null).getOrNull() } == true
            if (!ok) {
                replaceComment(shown.episodeId, comment.uri) { it.copy(myReaction = comment.myReaction, reactions = comment.reactions) }
                com.music.spotui.update.AppNotice.error(com.music.spotui.stream.Lang.t("Couldn't update the reaction"))
            }
        }
    }

    /**
     * Publishes [text] as a comment on the shown episode, or as a reply to [replyTo], under the
     * signed-in account, then reloads the comments so the new one appears. [done] receives
     * whether it was published. Only called when the listener sends what they wrote.
     */
    fun send(context: Context, text: String, replyTo: EpisodeComment?, done: (Boolean) -> Unit) {
        val shown = current ?: return
        val body = text.trim()
        if (body.isEmpty()) return
        val app = context.applicationContext
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                SpotifyTokenProvider.ensureToken(app) && (
                    if (replyTo != null) Spotify.addCommentReply(replyTo.uri, body).getOrNull() == true
                    else Spotify.addEpisodeComment(shown.episodeId, body).getOrNull() == true
                    )
            }
            done(ok)
            if (!ok) {
                com.music.spotui.update.AppNotice.error(com.music.spotui.stream.Lang.t("Couldn't post your comment"))
                return@launch
            }
            if (replyTo != null) {
                loadReplies(replyTo)
            } else {
                val page = withContext(Dispatchers.IO) { EpisodeParsers.comments(Spotify.episodeComments(shown.episodeId).getOrNull()) }
                if (page != null) update(shown.episodeId) { it.copy(comments = page) }
            }
        }
    }

    /** Follows or unfollows the show of the shown episode. */
    fun follow(context: Context, on: Boolean) {
        val shown = current ?: return
        val show = shown.show ?: return
        update(shown.episodeId) { it.copy(show = show.copy(followed = on)) }
        scope.launch {
            val ok = Podcasts.setFollowed(context.applicationContext, show, on)
            if (!ok) update(shown.episodeId) { it.copy(show = show) }
        }
    }

    /** Forgets every kept episode, for example after the account changes. */
    fun clear() {
        job?.cancel()
        synchronized(kept) { kept.clear() }
        current = null
    }
}
