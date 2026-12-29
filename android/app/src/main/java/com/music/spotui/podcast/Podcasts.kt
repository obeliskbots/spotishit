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
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyShowDetails
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackRecoveryPolicy
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A podcast show for the show page and the Library. An audiobook from the catalog has
 * [audiobook] set, with its [authors] and [narrators] when the catalog names them.
 */
data class ShowInfo(
    val id: String,
    val name: String,
    val publisher: String,
    val description: String,
    val cover: String,
    val followed: Boolean,
    val rating: Double? = null,
    val topics: List<String> = emptyList(),
    val audiobook: Boolean = false,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
)

/** A podcast episode for the show page, with the queue entry used to play it. */
data class EpisodeInfo(
    val id: String,
    val title: String,
    val description: String,
    val durationMs: Long,
    /** ISO 8601 release date, or "" when unknown. */
    val releaseDate: String,
    val cover: String,
    val showId: String,
    val showName: String,
    val explicit: Boolean,
    val playable: Boolean,
    val song: SongsModel,
)

/**
 * Podcast shows and episodes from the catalog, the shows the listener follows, and the address
 * of each episode's audio.
 *
 * Episodes play from the publisher's own audio file when the catalog names one (see
 * [audioUrl]). Followed shows are read from the listener's library and kept in [followed]; the
 * last list is stored on the device so the Library shows it at once on the next start.
 */
object Podcasts {
    private const val TAG = "Podcasts"
    private const val PREFS = "spotishit_podcasts"
    /**
     * The stored followed shows of one account are kept under this prefix plus its owner id. A
     * copy an earlier build stored without an owner (`followed_shows`) is left unread.
     */
    private const val KEY_FOLLOWED_OWNER = "followed_shows:"
    /** The owners whose followed shows are stored, used least recently first, one per line. */
    private const val KEY_FOLLOWED_ORDER = "followed_owners"
    /** Accounts whose followed shows are kept on the device; the copy used least recently goes first. */
    internal const val MAX_FOLLOWED_OWNERS = 3
    /** Episode audio addresses kept in memory at most; older answers are asked again. */
    private const val AUDIO_KEPT = 64
    private const val AUDIO_TTL_MS = 30L * 60_000L
    private const val DETAILS_TTL_MS = 10_000L
    private const val FOLLOWED_REFRESH_MS = 5L * 60_000L

    private val _followed = MutableStateFlow<List<ShowInfo>?>(null)

    /** The followed shows, or null until they were read once (from the device or the account). */
    val followed: StateFlow<List<ShowInfo>?> = _followed

    /**
     * One episode's audio answer. [generation] is the account data generation
     * ([HomeCache.generation]) read when the lookup started; an answer of an earlier
     * generation was issued to another session and is not used.
     */
    private class Audio(val url: String?, val format: String, val at: Long, val fromFeed: Boolean = false, val generation: Long = -1L)

    /** The episode audio request; tests replace it. */
    @Volatile
    internal var audioSource: suspend (String) -> Result<com.metrolist.spotify.models.SpotifyEpisodeAudio> = { Spotify.episodeAudio(it) }

    /** The episode details request; tests replace it. */
    @Volatile
    internal var detailsSource: suspend (String) -> Result<com.metrolist.spotify.models.SpotifyEpisodeDetails> = { Spotify.episodeDetails(it) }

    /** A request for the catalog entry of episode [id], under way or answered. */
    private class DetailsAsk(val id: String, val generation: Long, val at: Long, val answer: Deferred<Result<SpotifyEpisodeDetails>>)

    private val detailsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var lastDetails: DetailsAsk? = null

    /**
     * The catalog entry of [episodeId]. The parts of an episode's page ask for it at the same
     * moment, and its playback soon after; they share one request for [DETAILS_TTL_MS].
     */
    internal suspend fun details(episodeId: String): Result<SpotifyEpisodeDetails> {
        val generation = HomeCache.generation()
        val ask = synchronized(detailsScope) {
            val now = System.currentTimeMillis()
            lastDetails?.takeIf { it.id == episodeId && it.generation == generation && now - it.at < DETAILS_TTL_MS }
                ?: DetailsAsk(episodeId, generation, now, detailsScope.async { detailsSource(episodeId) }).also { lastDetails = it }
        }
        return ask.answer.await().onFailure {
            synchronized(detailsScope) { if (lastDetails === ask) lastDetails = null }
        }
    }

    private val audio = ConcurrentHashMap<String, Audio>()

    /**
     * The service's own copy of an episode: a Widevine-protected MP4 file at [url] with the
     * file id [fileId]. Its length is the catalog length of the episode, so it holds no
     * advertisements that a publisher's host adds to its own file on request, and the episode's
     * transcript and chapters line up with it. [durationMs] is the episode's catalog length, or 0
     * when it could not be read.
     */
    data class ServiceCopy(val url: String, val fileId: String, val durationMs: Long = 0L)

    private class CopyAnswer(val copy: ServiceCopy?, val at: Long, val generation: Long)

    private val copies = ConcurrentHashMap<String, CopyAnswer>()

    /**
     * The service's own copy of [episodeId], or null when the catalog names none or the request
     * fails. Answers are kept for [COPY_TTL_MS], shorter than the lifetime of the signed addresses.
     */
    suspend fun serviceCopy(context: Context, episodeId: String): ServiceCopy? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val generation = HomeCache.generation()
        copies[episodeId]?.takeIf { now - it.at < COPY_TTL_MS && it.generation == generation }?.let { return@withContext it.copy }
        ready(context)
        val result = audioSource(episodeId)
            .onFailure { Log.w(TAG, "episode copy lookup failed for $episodeId: ${it.message}") }
            .getOrNull() ?: return@withContext null
        val address = result.copyUrls.firstOrNull { it.contains(".spotifycdn.com/") } ?: result.copyUrls.firstOrNull()
        val copy = if (address != null && result.fileId.isNotEmpty()) {
            // The Direct route clamps seeks to the length it expects, so the catalog length is read.
            val length = details(episodeId).getOrNull()?.durationMs ?: 0L
            ServiceCopy(address, result.fileId, length)
        } else {
            null
        }
        if (copies.size >= AUDIO_KEPT) copies.entries.removeIf { now - it.value.at >= COPY_TTL_MS }
        if (HomeCache.generation() == generation) copies[episodeId] = CopyAnswer(copy, now, generation)
        copy
    }

    /** The catalog length of [episodeId] read with its service copy, or 0 when not known. */
    fun knownLengthMs(episodeId: String): Long = copies[episodeId]?.copy?.durationMs ?: 0L

    /** Whether episodes play from the service's own copy when it can be played (setting, on by default). */
    @JvmStatic
    fun serviceCopyEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_PLAYBACK, Context.MODE_PRIVATE).getBoolean(KEY_SERVICE_COPY, true)

    /** Saves [serviceCopyEnabled]. */
    @JvmStatic
    fun setServiceCopyEnabled(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_PLAYBACK, Context.MODE_PRIVATE).edit().putBoolean(KEY_SERVICE_COPY, on).apply()
    }

    private const val PREFS_PLAYBACK = "spotishit_podcast_playback"
    private const val KEY_SERVICE_COPY = "service_copy"
    private const val COPY_TTL_MS = 20L * 60_000L

    @Volatile
    private var followedReadAt = 0L

    /** The queue entry for an episode. The id matches the one Search and the show page use. */
    fun songOf(episode: SpotifyEpisodeDetails, fallbackShow: String = "", fallbackCover: String = ""): SongsModel {
        val show = episode.showName.ifBlank { fallbackShow }.ifBlank { "Podcast" }
        return SongsModel(
            id = "episode:${episode.id}".hashCode() and 0x7fffffff,
            title = episode.name,
            album = show,
            singer = show,
            coverUri = cover(episode.images).ifBlank { cover(episode.showImages) }.ifBlank { fallbackCover },
            url = "episode:${episode.id}",
            explicit = episode.explicit,
            durationMs = episode.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /** The queue entry for an episode listed in a playlist, or null when [row] is a song. */
    fun songOf(row: com.metrolist.spotify.models.SpotifyTrack): SongsModel? {
        val id = row.episodeId ?: return null
        val song = songOf(
            SpotifyEpisodeDetails(
                id = id,
                name = row.name,
                durationMs = row.durationMs.toLong(),
                images = row.album?.images.orEmpty(),
                showName = row.album?.name.orEmpty(),
                explicit = row.explicit,
            ),
        )
        // An episode that was taken down has an address and nothing else, like a song without a name.
        return if (row.name.isBlank()) song.copy(album = "", singer = "") else song
    }

    private fun cover(images: List<SpotifyImage>): String =
        com.metrolist.spotify.SpotifyImages.largest(images).orEmpty()

    private fun SpotifyShowDetails.toInfo(followedOverride: Boolean? = null) = ShowInfo(
        id = id,
        name = name,
        publisher = publisher,
        description = description,
        cover = cover(images),
        followed = followedOverride ?: saved,
        rating = rating,
        topics = topics,
        audiobook = audiobook,
        authors = authors,
        narrators = narrators,
    )

    private fun SpotifyEpisodeDetails.toInfo(context: Context, show: ShowInfo?): EpisodeInfo {
        PodcastProgress.seed(context, id, playedPositionMs, durationMs, played)
        return EpisodeInfo(
            id = id,
            title = name,
            description = description,
            durationMs = durationMs,
            releaseDate = releaseDate,
            cover = cover(images).ifBlank { show?.cover.orEmpty() },
            showId = showId.ifBlank { show?.id.orEmpty() },
            showName = showName.ifBlank { show?.name.orEmpty() },
            explicit = explicit,
            playable = playable,
            song = songOf(this, show?.name.orEmpty(), show?.cover.orEmpty()),
        )
    }

    private suspend fun ready(context: Context): Boolean =
        SpotifyTokenProvider.ensurePublicCatalogToken(context.applicationContext)

    /** The show's details. Its follow state comes from the account when signed in. */
    suspend fun show(context: Context, showId: String): Result<ShowInfo> = withContext(Dispatchers.IO) {
        if (!ready(context)) return@withContext Result.failure(IllegalStateException("Spotify catalog unavailable"))
        Spotify.showDetails(showId).map { details ->
            val known = _followed.value?.any { it.id == showId }
            details.toInfo(if (details.saved) true else known)
        }
    }

    /** One page of [show]'s episodes, newest first, with the offset of the next page. */
    suspend fun episodes(context: Context, show: ShowInfo?, showId: String, offset: Int): Result<Pair<List<EpisodeInfo>, Int?>> =
        withContext(Dispatchers.IO) {
            if (!ready(context)) return@withContext Result.failure(IllegalStateException("Spotify catalog unavailable"))
            Spotify.showEpisodePage(showId, offset, 50).map { page ->
                page.items.map { it.toInfo(context, show) } to page.nextOffset
            }.onSuccess { (items, _) -> if (offset == 0) ShowDates.note(context, showId, items) }
        }

    /** One episode with its show. */
    suspend fun episode(context: Context, episodeId: String): Result<EpisodeInfo> = withContext(Dispatchers.IO) {
        if (!ready(context)) return@withContext Result.failure(IllegalStateException("Spotify catalog unavailable"))
        details(episodeId).map { it.toInfo(context, null) }
    }

    /**
     * The address of the publisher's audio file for [episodeId] and its format name, or null when
     * none is known. The catalog's own answer is used first; when it names no publisher file (the
     * show's audio is hosted by the service), the show's public RSS feed is searched for the same
     * episode ([PodcastFeeds]). Answers are kept for half an hour; [refresh] asks again. An
     * answer is kept only for the account data generation in which it was asked for: one that
     * arrives after a sign-in, sign-out or switch is neither kept nor returned, and the entry the
     * account signed in since stored for the episode stays (M46).
     */
    suspend fun audioUrl(context: Context, episodeId: String, refresh: Boolean = false): Pair<String, String>? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val generation = HomeCache.generation()
            if (!refresh) audio[episodeId]?.takeIf { now - it.at < AUDIO_TTL_MS && it.generation == generation }?.let { cached ->
                return@withContext cached.url?.let { it to cached.format }
            }
            ready(context)
            val lookup = audioSource(episodeId)
                .onFailure { Log.w(TAG, "episode audio lookup failed for $episodeId: ${it.message}") }
            val result = lookup.getOrNull()
            result?.url?.let { url ->
                if (!rememberIfCurrent(episodeId, Audio(url, result.format, now, generation = generation))) return@withContext null
                return@withContext url to result.format
            }
            // A lookup without an answer, such as a lost connection, is not remembered, so the next
            // play asks again.
            var answered = result != null
            val feed = details(episodeId).mapCatching { PodcastFeeds.find(context, it) }
                .onFailure {
                    answered = false
                    Log.w(TAG, "no answer about the feed of $episodeId: ${it.message}")
                }
            noteLookup(episodeId, listOfNotNull(lookup.exceptionOrNull(), feed.exceptionOrNull()))
            val fromFeed = feed.getOrNull()
            if (answered || fromFeed != null) {
                if (!rememberIfCurrent(episodeId, Audio(fromFeed?.first, fromFeed?.second.orEmpty(), now, fromFeed != null, generation))) {
                    return@withContext null
                }
            } else if (HomeCache.generation() != generation) {
                return@withContext null
            }
            fromFeed
        }

    /** The episodes whose last [audioUrl] failed because of a server or the connection. */
    private val failedLookups: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether a server gave no answer about the audio of [episodeId], so that it may play later. */
    fun lookupFailed(episodeId: String): Boolean = episodeId in failedLookups

    private fun noteLookup(episodeId: String, errors: List<Throwable>) {
        if (failedLookups.size >= AUDIO_KEPT) failedLookups.clear()
        if (errors.any { PlaybackRecoveryPolicy.isServerFailure(it) || PlaybackRecoveryPolicy.isNetworkThrowable(it) }) {
            failedLookups += episodeId
        } else {
            failedLookups -= episodeId
        }
    }

    /**
     * Keeps [entry] for [episodeId] when its account data generation is still current, under the
     * lock that an account change takes, and returns whether it was kept.
     */
    private fun rememberIfCurrent(episodeId: String, entry: Audio): Boolean =
        HomeCache.underAccountLock {
            (HomeCache.generation() == entry.generation).also { if (it) remember(episodeId, entry) }
        }

    /**
     * Keeps an episode's audio answer. Expired answers are dropped first and, past
     * [AUDIO_KEPT], the oldest ones, so the map stays small however many episodes are played.
     */
    private fun remember(episodeId: String, entry: Audio) {
        audio[episodeId] = entry
        if (audio.size <= AUDIO_KEPT) return
        audio.entries.removeIf { entry.at - it.value.at >= AUDIO_TTL_MS }
        if (audio.size <= AUDIO_KEPT) return
        audio.entries.sortedBy { it.value.at }.take(audio.size - AUDIO_KEPT).forEach { audio.remove(it.key, it.value) }
    }

    /** Whether the catalog and the show's feed answered lately that [episodeId] has no file of its publisher. */
    internal fun withoutFile(episodeId: String): Boolean = audio[episodeId]?.let {
        it.url == null && it.generation == HomeCache.generation() && System.currentTimeMillis() - it.at < AUDIO_TTL_MS
    } ?: false

    /**
     * Whether the last audio address found for [episodeId] came from the show's public RSS feed
     * rather than the catalog. Such a file may be a different recording, so [SponsorSkip] uses
     * only segments whose marked length matches it.
     */
    fun audioFromFeed(episodeId: String): Boolean =
        audio[episodeId]?.let { it.fromFeed && it.url != null && it.generation == HomeCache.generation() } ?: false

    /** A short label for a catalog format name such as "MP3_128" ("MP3 · 128 kbps"). */
    fun formatLabel(format: String): String {
        val parts = format.uppercase().split('_')
        val codec = parts.firstOrNull().orEmpty().ifBlank { return "" }
        val kbps = parts.getOrNull(1)?.toIntOrNull()
        return if (kbps != null) "$codec · $kbps kbps" else codec
    }

    /**
     * Reads the followed shows from the account, falling back to the last stored list. Without
     * [force], the account is asked at most once every five minutes.
     */
    suspend fun refreshFollowed(context: Context, force: Boolean = false) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        // The stored list and the answer are kept only while the account that asked is still
        // signed in. They are decoded and encoded outside the account data lock, which then
        // covers only the change of the shown list.
        val scope = HomeCache.scope(app)
        val owner = scope.owner
        loadStored(app, scope, owner)
        val now = System.currentTimeMillis()
        if (!force && now - followedReadAt < FOLLOWED_REFRESH_MS) return@withContext
        // The wait is set only for the account that asks, so a request that started before an
        // account change does not hold back the first request of the account signed in since.
        if (!HomeCache.publish(app, scope.key, scope.generation) { followedReadAt = now }) return@withContext
        if (!SpotifyTokenProvider.ensureToken(app)) return@withContext
        val shown = _followed.value
        followedSource()
            .onSuccess { shows ->
                val list = shows.map { it.toInfo(true) }
                var kept = false
                HomeCache.publish(app, scope.key, scope.generation) {
                    // A show followed or unfollowed since the question is not in this answer yet.
                    if (_followed.value === shown) {
                        _followed.value = list
                        kept = true
                    } else {
                        followedReadAt = 0L
                    }
                }
                if (kept) store(app, owner, list)
            }
            .onFailure { Log.w(TAG, "followed shows not read: ${it.message}") }
    }

    /** The request that follows ([follow] true) or unfollows the show [showId]; tests replace it. */
    @Volatile
    internal var followSender: suspend (showId: String, follow: Boolean) -> Boolean = { showId, follow ->
        val uris = listOf("spotify:show:$showId")
        (if (follow) Spotify.addToLibrary(uris) else Spotify.removeFromLibrary(uris)).isSuccess
    }

    /** The request that reads the followed shows; tests replace it. */
    @Volatile
    internal var followedSource: suspend () -> Result<List<com.metrolist.spotify.models.SpotifyShowDetails>> = { Spotify.followedShows() }

    /**
     * Forgets what belongs to the account that was signed in: the followed shows in memory and
     * the episode audio addresses, which the catalog issued to that session. The stored copy is
     * kept under that account's own id (see [store]) and is not read for another account, so it
     * is left in place. Called only by [HomeCache.retireAccount], under the account data
     * lock, so it does no disk work.
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun forgetAccount(context: Context?) {
        _followed.value = null
        followedReadAt = 0L
        audio.clear()
    }

    /** Loads the stored followed shows of the signed-in account once, without a network request. */
    fun loadStored(context: Context) {
        val app = context.applicationContext
        val scope = HomeCache.scope(app)
        loadStored(app, scope, scope.owner)
    }

    /** Shows the stored list of [owner] when nothing is shown yet and [scope] is still current. */
    private fun loadStored(app: Context, scope: HomeCache.Scope, owner: String) {
        if (_followed.value != null) return
        val saved = stored(app, owner)
        HomeCache.publish(app, scope.key, scope.generation) {
            if (_followed.value == null) _followed.value = saved
        }
    }

    /**
     * Follows or unfollows [show] on the listener's account. The local list changes at once and
     * is restored when the account does not accept the change. Every step belongs to the account
     * signed in when the change was asked for: after another account signs in, the request is
     * not sent, the shown list of the new account is not changed and nothing is stored. The change
     * is made to its end, also when the page it was asked for on closes before the answer.
     */
    suspend fun setFollowed(context: Context, show: ShowInfo, follow: Boolean): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        val app = context.applicationContext
        val scope = HomeCache.scope(app)
        val owner = scope.owner
        fun current() = HomeCache.isCurrent(app, scope.key, scope.generation)
        val before = _followed.value ?: stored(app, owner)
        val after = if (follow) listOf(show.copy(followed = true)) + before.filter { it.id != show.id }
        else before.filter { it.id != show.id }
        if (!HomeCache.publish(app, scope.key, scope.generation) { _followed.value = after }) return@withContext false
        val ok = SpotifyTokenProvider.ensureToken(app) && current() && followSender(show.id, follow)
        if (ok) {
            if (current()) store(app, owner, after)
        } else {
            // Restored only while the optimistic list is still the one shown for this account.
            HomeCache.publish(app, scope.key, scope.generation) {
                if (_followed.value === after) _followed.value = before
            }
        }
        ok
    }

    private fun stored(context: Context, owner: String): List<ShowInfo> = runCatching {
        if (owner.isBlank()) return emptyList()
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FOLLOWED_OWNER + owner, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ShowInfo(
                o.getString("id"),
                o.optString("name"),
                o.optString("publisher"),
                "",
                com.metrolist.spotify.SpotifyImages.fullSize(o.optString("cover")),
                true,
            )
        }
    }.getOrDefault(emptyList())

    /**
     * Stores the followed shows of [owner] (`HomeCache.accountOwner`) under that account's
     * own key. The copies of the other accounts stored most recently are left as they are, up to
     * [MAX_FOLLOWED_OWNERS] accounts in all; older copies are removed. The copy an earlier build
     * stored without an owner is left as it is. Callers store only while [owner] is signed in.
     */
    private fun store(context: Context, owner: String, shows: List<ShowInfo>) {
        if (owner.isBlank()) return
        val array = JSONArray()
        shows.forEach { s ->
            array.put(JSONObject().put("id", s.id).put("name", s.name).put("publisher", s.publisher).put("cover", s.cover))
        }
        synchronized(storeLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val order = prefs.getString(KEY_FOLLOWED_ORDER, null).orEmpty().lines().filter { it.isNotBlank() && it != owner } + owner
            val kept = order.takeLast(MAX_FOLLOWED_OWNERS)
            val editor = prefs.edit()
                .putString(KEY_FOLLOWED_OWNER + owner, array.toString())
                .putString(KEY_FOLLOWED_ORDER, kept.joinToString("\n"))
            for (key in prefs.all.keys) {
                if (key.startsWith(KEY_FOLLOWED_OWNER) && key.removePrefix(KEY_FOLLOWED_OWNER) !in kept) editor.remove(key)
            }
            editor.apply()
        }
    }

    private val storeLock = Any()
}
