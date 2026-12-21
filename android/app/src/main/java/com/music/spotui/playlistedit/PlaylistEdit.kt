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

package com.music.spotui.playlistedit

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.media.ExifInterface
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Playlist editing: which playlists the listener may change, the pages that change them, and the
 * requests behind those pages (adding songs, the picture, name and description, and invitation
 * links). The pages themselves are drawn by [PlaylistEditHost].
 */
object PlaylistEdit {
    private const val TAG = "SpotishitPlaylistEdit"

    /** The most songs the Reorder songs page reads and orders. */
    internal const val MAX_ORDER_ITEMS = 2_000

    /** Songs per request when the Edit page reads a playlist. */
    private const val ORDER_PAGE = 100

    /** Requests the Edit page keeps open at once while it reads a long playlist. */
    private const val ORDER_READS_AT_ONCE = 5

    /** Thrown when a playlist holds more than [MAX_ORDER_ITEMS] songs. */
    internal class TooLongToReorder : IllegalStateException("playlist too long to reorder")

    /**
     * The playlist a page works on. [trackIds] are the songs it already holds and [artwork] the
     * artwork addresses of its first songs, offered by the cover art editor.
     */
    data class Target(
        val id: String,
        val name: String,
        val description: String,
        val cover: String,
        val trackIds: List<String>,
        val artwork: List<String> = emptyList(),
    )

    /** The playlist whose Add songs page is open, or null. */
    var adding by mutableStateOf<Target?>(null)
        private set

    /** The playlist whose Edit page is open, or null. */
    var editing by mutableStateOf<Target?>(null)
        private set

    /** The playlist whose cover art editor is open on its own, without the Edit page, or null. */
    var designing by mutableStateOf<Target?>(null)
        private set

    /** The playlist whose Reorder songs page is open, or null. */
    var reordering by mutableStateOf<Target?>(null)
        private set

    private val revisions = mutableStateMapOf<String, Int>()
    private val renamed = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 8)
    private val removed = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Playlist ids with their new names, sent after a rename was saved. */
    val renames: SharedFlow<Pair<String, String>> = renamed.asSharedFlow()

    /** Ids of playlists deleted from these pages; an open playlist page closes when it sees its own. */
    val deletions: SharedFlow<String> = removed.asSharedFlow()

    private val recovered = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 8)

    /**
     * Playlist ids with the picture they show now, sent when a new picture was uploaded or the
     * automatic picture changed with the songs, so the Library shows it at once.
     */
    val coverChanges: SharedFlow<Pair<String, String>> = recovered.asSharedFlow()

    private val revealed = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 4)

    /**
     * Playlist ids with a song id, sent by the Show button of the notice after songs were added:
     * an open page of that playlist scrolls to the song.
     */
    internal val reveals: SharedFlow<Pair<String, String>> = revealed.asSharedFlow()

    /**
     * Name, description and picture saved on the Name & details sheet, by playlist id, shown on
     * the playlist page at once and until the playlist service reports them as well.
     */
    private class HeaderEdit(val name: String?, val description: String?, val cover: String?, val coverBefore: String?, val at: Long)

    private val headerEdits = mutableStateMapOf<String, HeaderEdit>()

    /** How long a saved name or description is shown over an older answer of the playlist service. */
    private const val HEADER_EDIT_WINDOW_MS = 120_000L

    /**
     * [model], the playlist header as last read, with the name, description and picture saved on
     * the Name & details sheet put over it. A saved name or description is shown for two minutes,
     * by which time the service reports it too. An uploaded picture is shown from the device
     * until the service reports a new uploaded picture for the playlist. Reads snapshot state,
     * so a page that calls it while composing updates when a change is saved.
     */
    fun withHeaderEdits(playlistId: String, model: AlbumsModel): AlbumsModel {
        val edit = headerEdits[playlistId] ?: return model
        val fresh = android.os.SystemClock.elapsedRealtime() - edit.at < HEADER_EDIT_WINDOW_MS
        val reported = model.coverUri.isNotBlank() && !PlaylistEditLogic.isAutomaticCover(model.coverUri) && model.coverUri != edit.coverBefore
        return model.copy(
            name = edit.name?.takeIf { fresh } ?: model.name,
            time = edit.description?.takeIf { fresh } ?: model.time,
            coverUri = edit.cover?.takeIf { !reported } ?: model.coverUri,
        )
    }

    /**
     * Records the picture [shown] that [playlistId] shows now in the held header and announces it
     * to the Library. Used when the automatic picture follows a change to the songs.
     */
    fun coverShown(context: Context, playlistId: String, shown: String) {
        // Held headers and Library rows take a plain picture address; a cover the app draws is
        // given as the service's address for the same four pictures.
        val cover = PlaylistEditLogic.serviceCover(shown)
        if (cover.isBlank()) return
        Api.HomeCache.playlists[playlistId]?.let { held ->
            // Written back only while the map still holds the same header, so a header of
            // another account stored meanwhile is never replaced.
            if (held.coverUri != cover && Api.HomeCache.playlists[playlistId] === held) {
                Api.HomeCache.playlists[playlistId] = held.copy(coverUri = cover)
            }
        }
        recovered.tryEmit(playlistId to cover)
    }

    /**
     * A change to the songs of [playlistId] made on these pages, for an open playlist page to
     * show at once: [edit] turns the rows on screen into the changed rows. With [reset] the page
     * first drops the changes it was still applying to reloaded lists (see
     * `PlaylistViewModel.applyLocalEdit`), as when a change is taken back.
     */
    internal class SongsChange(
        val playlistId: String,
        val reset: Boolean,
        val edit: (List<SongsModel>) -> List<SongsModel>,
    )

    private val songChanges = MutableSharedFlow<SongsChange>(extraBufferCapacity = 16)

    /** Changes to playlist songs made on these pages; see [SongsChange]. */
    internal val songsChanges: SharedFlow<SongsChange> = songChanges.asSharedFlow()

    /**
     * Runs saves that go on after the page that started them has closed (a new order, removed
     * songs). Each reports its result in the notice pill.
     */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Runs [block] in a scope that outlives the page that started it. */
    internal fun inBackground(block: suspend () -> Unit) {
        background.launch { block() }
    }

    /** Writes the held playlist copies one change at a time, in the order the changes were made. */
    private val heldWrites = Dispatchers.IO.limitedParallelism(1)

    /** The most songs a playlist can hold, which bounds the reading of a playlist for removals. */
    private const val MAX_PLAYLIST_ITEMS = 10_000
    private val roles = ConcurrentHashMap<String, PlaylistRole>()
    private val adders = ConcurrentHashMap<String, Map<String, AddedBy>>()
    private val visibilities = ConcurrentHashMap<String, PlaylistVisibility>()

    init {
        // Roles and adders were read with the signed-in account's token; another account can have
        // other rights on the same playlist, so both are read again after an account change.
        Api.HomeCache.addRetireListener(Runnable {
            synchronized(roles) {
                roles.clear()
                adders.clear()
                visibilities.clear()
            }
            shownVisibilities.clear()
            headerEdits.clear()
        })
    }

    /**
     * Keeps [role] for [playlistId] when no account change happened since [generation] was read
     * from `Api.HomeCache.generation()`. The check and the store share the lock the retirement
     * listener clears under, so a role read for a replaced account is never kept. Returns false
     * when it was not kept; the caller then does not use it either (M44).
     */
    internal fun rememberRole(playlistId: String, role: PlaylistRole, generation: Long): Boolean =
        synchronized(roles) {
            (Api.HomeCache.generation() == generation).also { if (it) roles[playlistId] = role }
        }

    /** Keeps [byTrack] as the adders of [playlistId] under the same rule as [rememberRole]. */
    private fun rememberAdders(playlistId: String, byTrack: Map<String, AddedBy>, generation: Long): Boolean =
        synchronized(roles) {
            (Api.HomeCache.generation() == generation).also { if (it) adders[playlistId] = byTrack }
        }

    /** The id of the [Target] that stands for Liked Songs on the Add songs page. */
    internal const val LIKED_TARGET = "liked-songs"

    /** True when [target] is Liked Songs rather than a playlist: songs added to it are liked. */
    internal fun isLiked(target: Target): Boolean = target.id == LIKED_TARGET

    /**
     * Opens the Add songs page for Liked Songs, which holds the songs [trackIds]. Each song added
     * there is liked.
     */
    fun openAddToLiked(trackIds: List<String>) {
        openAdd(Target(id = LIKED_TARGET, name = Lang.t("Liked Songs"), description = "", cover = "", trackIds = trackIds))
    }

    /** Opens the Add songs page for [target]. */
    fun openAdd(target: Target) {
        editing = null
        adding = target
    }

    /**
     * The songs the playlist page had loaded when the Edit page was opened, in playlist order. The
     * page shows them at once and attaches the item ids when [orderItems] has read them.
     */
    internal var reorderRows: List<SongsModel> = emptyList()
        private set

    /**
     * Opens the Edit playlist page for [target]. [rows] are the songs the playlist page already
     * holds, in playlist order (not in a sorted order), so the page can list them before the
     * item ids have been read.
     */
    fun openReorder(target: Target, rows: List<SongsModel> = emptyList()) {
        adding = null
        editing = null
        reorderRows = rows
        reordering = target
    }

    internal fun closeReorder() {
        reordering = null
        reorderRows = emptyList()
    }

    /**
     * One song of a playlist as the Reorder songs page shows it. [uid] is the playlist item id the
     * playlist service needs to move it; it stays unique when the same song appears twice.
     */
    data class OrderItem(
        val uid: String,
        val trackId: String,
        val title: String,
        val artist: String,
        val cover: String,
    )

    /** Row identity given to a song listed before its item id is known. */
    private const val PREVIEW_ROW = "row:"

    /**
     * The Edit page rows for [songs] as the playlist page holds them. Each row carries a stand-in
     * id until [orderItems] has read the real item ids.
     */
    internal fun previewItems(songs: List<SongsModel>): List<OrderItem> =
        songs.mapIndexed { index, song ->
            OrderItem(
                uid = PREVIEW_ROW + index,
                trackId = song.spotifyTrackId,
                title = song.title.ifBlank { Lang.t("Unknown song") },
                artist = song.singer,
                cover = song.coverUri,
            )
        }

    /** True when [shown] and [read] hold the same songs in the same order. */
    internal fun sameSongs(shown: List<OrderItem>, read: List<OrderItem>): Boolean =
        PlaylistEditLogic.sameOrder(shown.map { it.trackId }, read.map { it.trackId })

    /**
     * Reads every song of [playlistId] with its item id, in playlist order. The first page gives
     * the total; the other pages are then read a few at a time, which keeps a long playlist's
     * reading to a couple of seconds. Fails when a page cannot be read or an item has no id, since
     * a partial list cannot be reordered safely.
     */
    internal suspend fun orderItems(context: Context, playlistId: String): Result<List<OrderItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(SpotifyTokenProvider.ensureToken(context.applicationContext)) { "not signed in" }
                // Moving to the bottom of a list that was read only in part would move songs
                // past the unread ones, so very long playlists are not offered for reordering.
                readRows(playlistId, MAX_ORDER_ITEMS).map { row ->
                    val uid = row.uid ?: error("item without id")
                    val track = row.track
                    OrderItem(
                        uid = uid,
                        trackId = track?.id.orEmpty(),
                        title = track?.name.orEmpty().ifBlank { Lang.t("Unknown song") },
                        artist = track?.artists.orEmpty().joinToString(", ") { it.name },
                        cover = track?.album?.images?.minByOrNull { it.width ?: Int.MAX_VALUE }?.url.orEmpty(),
                    )
                }.distinctBy { it.uid }
            }.onFailure {
                // A page that closed while reading is not a failure; the cancellation goes on.
                if (it is CancellationException) throw it
                Log.w(TAG, "reading the order of $playlistId failed: ${it.message}")
            }
        }

    /**
     * Reads every row of [playlistId] with its item id, in playlist order. The first page gives
     * the total; the other pages are then read a few at a time, which keeps a long playlist's
     * reading to a couple of seconds. Fails with [TooLongToReorder] when the playlist holds more
     * than [limit] songs, and when a page cannot be read.
     */
    private suspend fun readRows(playlistId: String, limit: Int): List<SpotifyPlaylistTrack> {
        val first = Spotify.playlistTracks(playlistId, limit = ORDER_PAGE, offset = 0).getOrThrow()
        if (first.total > limit) throw TooLongToReorder()
        if (first.items.isEmpty() || first.items.size >= first.total) return first.items
        val gate = Semaphore(ORDER_READS_AT_ONCE)
        val rest = coroutineScope {
            (first.items.size until first.total step ORDER_PAGE).map { offset ->
                async {
                    gate.withPermit {
                        Spotify.playlistTracks(playlistId, limit = ORDER_PAGE, offset = offset).getOrThrow()
                    }
                }
            }.awaitAll()
        }
        return first.items + rest.flatMap { it.items }
    }

    /**
     * Shows [edit] at once on open pages of [playlistId] and in its held copy, before the playlist
     * service confirms the change. [scope] is the account read before the change; the held copy
     * changes only while that account is signed in.
     */
    private fun showLocally(
        context: Context,
        playlistId: String,
        scope: Api.HomeCache.Scope,
        reset: Boolean = false,
        edit: (List<SongsModel>) -> List<SongsModel>,
    ) {
        songChanges.tryEmit(SongsChange(playlistId, reset, edit))
        background.launch(heldWrites) {
            runCatching { Api.HomeCache.editPlaylistSnapshot(context, playlistId, scope, edit) }
                .onFailure { Log.w(TAG, "updating the held copy of $playlistId failed: ${it.message}") }
        }
    }

    /**
     * Records a saved change that open pages already show: the held copy is compared with the
     * playlist service on the next visit, without reloading open pages now.
     */
    private fun settled(context: Context, playlistId: String) {
        Api.HomeCache.invalidatePlaylist(context.applicationContext, playlistId)
        adders.remove(playlistId)
    }

    /** Messages of [saveOrder] after which nothing was changed on the playlist service. */
    private val NOTHING_SAVED = setOf("Sign in to change this playlist", "Couldn't remove the songs")

    /**
     * Saves the Edit playlist page once it has closed. The new order and the songs taken out show
     * at once on the playlist page ([rows] are the songs it showed when the Edit page opened). The
     * item ids are those the Edit page paired ([itemIds], from a row's id to its item id) or, when
     * the page closed before they were read, read now. When nothing could be saved the playlist
     * page goes back to how it was; when only part was saved it is read again.
     */
    internal fun saveEdit(
        context: Context,
        playlistId: String,
        rows: List<SongsModel>,
        before: List<OrderItem>,
        after: List<OrderItem>,
        itemIds: Map<String, String>?,
    ) {
        val app = context.applicationContext
        val scope = Api.HomeCache.scope(app)
        val wanted = after.map { it.trackId }
        showLocally(app, playlistId, scope) { list -> PlaylistEditLogic.applyOrder(list, wanted) { it.spotifyTrackId } }
        background.launch {
            val ids = itemIds ?: run {
                val read = orderItems(app, playlistId).getOrNull()
                if (read == null || !sameSongs(before, read)) null
                else before.zip(read).associate { (row, item) -> row.uid to item.uid }
            }
            val message = if (ids == null) {
                "Couldn't save the playlist"
            } else {
                fun paired(list: List<OrderItem>) = list.mapNotNull { row -> ids[row.uid]?.let { row.copy(uid = it) } }
                saveOrder(app, playlistId, paired(before), paired(after))
            }
            when {
                message == null -> AppNotice.success(Lang.t("Playlist updated"))
                ids == null || message in NOTHING_SAVED -> {
                    showLocally(app, playlistId, scope, reset = true) { list -> PlaylistEditLogic.restore(list, rows) { true } }
                    AppNotice.error(Lang.t(message))
                }
                else -> {
                    // Part of the change was saved: the playlist is read again to show what it holds.
                    songChanges.tryEmit(SongsChange(playlistId, reset = true) { it })
                    AppNotice.error(Lang.t(message))
                    changed(app, playlistId)
                }
            }
        }
    }

    /**
     * Saves the Edit playlist page: the songs in [original] that are missing from [wanted] are
     * removed first, in one request, and then [wanted] becomes the order of the songs that remain.
     * Only the songs that changed place are moved, one request each. Returns null on success,
     * else a message for the listener.
     */
    internal suspend fun saveOrder(
        context: Context,
        playlistId: String,
        original: List<OrderItem>,
        wanted: List<OrderItem>,
    ): String? = withContext(Dispatchers.IO) {
        val kept = wanted.mapTo(HashSet()) { it.uid }
        val dropped = original.filter { it.uid !in kept }
        val remaining = original.filter { it.uid in kept }
        val moves = PlaylistReorder.moves(remaining.map { it.uid }, wanted.map { it.uid })
        if (moves.isEmpty() && dropped.isEmpty()) return@withContext null
        if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@withContext "Sign in to change this playlist"
        if (dropped.isNotEmpty()) {
            val refs = dropped.map { Spotify.PlaylistItemRef(uri = "spotify:track:${it.trackId}", uid = it.uid) }
            val ok = Spotify.removeTracksFromPlaylist(playlistId, refs)
                .onFailure { Log.w(TAG, "removing ${refs.size} songs from $playlistId failed: ${it.message}") }
                .isSuccess
            if (!ok) return@withContext "Couldn't remove the songs"
            settled(context, playlistId)
        }
        var done = 0
        for (move in moves) {
            val ok = Spotify.moveItemsInPlaylist(playlistId, listOf(move.item), move.before)
                .onFailure { Log.w(TAG, "move failed in $playlistId: ${it.message}") }
                .isSuccess
            if (!ok) break
            done++
        }
        if (done > 0) settled(context, playlistId)
        when {
            done == moves.size -> null
            done == 0 -> "Couldn't change the order"
            else -> "Only part of the new order was saved"
        }
    }

    /**
     * Removes every copy of the songs [trackIds] from [playlistId]. The rows leave the open
     * playlist page and the held copy at once ([shown] is the list the page showed), and the
     * request goes on after the page closes. The playlist is read for the item ids the playlist
     * service needs, a few pages at a time; songs it no longer holds (removed elsewhere meanwhile)
     * already count as removed. When the request fails the rows come back and the notice says so.
     */
    internal fun removeSongs(context: Context, playlistId: String, trackIds: Set<String>, shown: List<SongsModel>) {
        val ids = trackIds.filterTo(HashSet()) { it.isNotBlank() }
        if (ids.isEmpty()) return
        val app = context.applicationContext
        val scope = Api.HomeCache.scope(app)
        showLocally(app, playlistId, scope) { list -> list.filterNot { it.spotifyTrackId in ids } }
        background.launch {
            val removed = removeOnService(app, playlistId, ids)
            when {
                removed == null -> {
                    showLocally(app, playlistId, scope, reset = true) { list ->
                        PlaylistEditLogic.restore(list, shown) { it.spotifyTrackId in ids }
                    }
                    AppNotice.error(Lang.t("Couldn't remove the songs"))
                }
                removed == 0 -> AppNotice.show(
                    Lang.t(if (ids.size == 1) "That song was already removed from this playlist" else "Those songs were already removed from this playlist"),
                )
                ids.size == 1 -> AppNotice.success(Lang.t("Removed 1 song"))
                else -> AppNotice.success(Lang.t("Removed {} songs").replace("{}", ids.size.toString()))
            }
        }
    }

    /**
     * Removes every item of [playlistId] whose song is in [ids] on the playlist service. Returns
     * how many items were removed (0 when the playlist no longer held any of them), or null when
     * the playlist could not be read or the request failed.
     */
    private suspend fun removeOnService(context: Context, playlistId: String, ids: Set<String>): Int? =
        withContext(Dispatchers.IO) {
            runCatching {
                check(SpotifyTokenProvider.ensureToken(context)) { "not signed in" }
                val refs = readRows(playlistId, MAX_PLAYLIST_ITEMS).mapNotNull { row ->
                    val id = row.track?.id
                    val uid = row.uid
                    if (id != null && uid != null && id in ids) Spotify.PlaylistItemRef(uri = "spotify:track:$id", uid = uid) else null
                }
                if (refs.isNotEmpty()) Spotify.removeTracksFromPlaylist(playlistId, refs).getOrThrow()
                // Either way the held copy listed songs the playlist no longer has.
                settled(context, playlistId)
                refs.size
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "removing songs from $playlistId failed: ${it.message}")
            }.getOrNull()
        }

    /**
     * Adds the songs [trackIds] to the end of [playlistId], a hundred per request, in order.
     * Returns how many were added; a failed request stops there. The rows of [songs] that were
     * added show at once at the end of an open page of that playlist.
     */
    internal suspend fun addSongs(
        context: Context,
        playlistId: String,
        trackIds: List<String>,
        songs: List<SongsModel> = emptyList(),
    ): Int {
        val app = context.applicationContext
        val scope = Api.HomeCache.scope(app)
        val added = withContext(Dispatchers.IO) {
            val ids = trackIds.filter { it.isNotBlank() }
            if (ids.isEmpty() || !SpotifyTokenProvider.ensureToken(app)) return@withContext 0
            var added = 0
            for (chunk in ids.chunked(100)) {
                val ok = Spotify.addTracksToPlaylist(playlistId, chunk.map { "spotify:track:$it" })
                    .onFailure { Log.w(TAG, "adding ${chunk.size} songs to $playlistId failed: ${it.message}") }
                    .isSuccess
                if (!ok) break
                added += chunk.size
            }
            added
        }
        if (added > 0) {
            val confirmed = trackIds.filter { it.isNotBlank() }.take(added).toSet()
            appendLocally(app, playlistId, scope, songs.filter { it.spotifyTrackId in confirmed })
            changed(app, playlistId)
        }
        return added
    }

    /**
     * Deletes [playlistId], which the listener owns, from the account: it leaves the listener's
     * library, the saved library list drops it, open pages for it close ([deletions]) and the
     * deletion notice is shown. Returns false, with an error notice, when the request failed.
     */
    suspend fun delete(context: Context, playlistId: String): Boolean {
        val app = context.applicationContext
        val account = Api.HomeCache.scope(app)
        val ok = withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensureToken(app) && Spotify.removePlaylist(playlistId)
                .onFailure { Log.w(TAG, "deleting $playlistId failed: ${it.message}") }
                .isSuccess
        }
        if (!ok) {
            AppNotice.error(Lang.t("Couldn't delete this playlist"))
            return false
        }
        Api.HomeCache.editLibrary(app, account) { entries -> entries.filterNot { it.isPlaylist && it.spotifyId == playlistId } }
        Api.HomeCache.libraryChanged()
        adding = null
        editing = null
        reordering = null
        designing = null
        removed.tryEmit(playlistId)
        com.music.spotui.update.showPlaylistDeletedNotice()
        return true
    }

    /**
     * Whether [playlistId] is in the listener's library, from the library list held for the
     * signed-in account, or null while that list is not loaded.
     */
    fun inLibrary(playlistId: String): Boolean? =
        Api.HomeCache.library?.any { it.isPlaylist && it.spotifyId == playlistId }

    /**
     * Adds someone else's playlist to the listener's library, or removes it, and updates the held
     * library list so the Library shows the change at once. The notice pill reports the result.
     * Returns true when the change was applied.
     */
    suspend fun setInLibrary(
        context: Context,
        playlistId: String,
        name: String,
        cover: String,
        owner: String,
        saved: Boolean,
    ): Boolean {
        val app = context.applicationContext
        val account = Api.HomeCache.scope(app)
        val ok = withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensureToken(app) && if (saved) {
                Spotify.addToLibrary(listOf("spotify:playlist:$playlistId")).isSuccess
            } else {
                Spotify.removePlaylist(playlistId).isSuccess
            }
        }
        if (!ok) {
            AppNotice.error(Lang.t("Couldn't change Your Library"))
            return false
        }
        Api.HomeCache.editLibrary(app, account) { entries ->
            val others = entries.filterNot { it.isPlaylist && it.spotifyId == playlistId }
            if (saved) {
                val subtitle = if (owner.isBlank()) "Playlist" else "Playlist • $owner"
                listOf(com.music.spotui.data.entity.LibraryEntry(playlistId, name, subtitle, cover, isPlaylist = true)) + others
            } else {
                others
            }
        }
        Api.HomeCache.libraryChanged()
        AppNotice.success(Lang.t(if (saved) "Added to Your Library" else "Removed from Your Library"))
        return true
    }

    /** Opens the Edit page for [target]. */
    fun openEdit(target: Target) {
        adding = null
        editing = target
    }

    internal fun closeAdd() {
        adding = null
    }

    internal fun closeEdit() {
        editing = null
    }

    /**
     * Opens the cover art editor for [target] on its own. Its Save uploads the cover directly;
     * used right after a playlist is created.
     */
    fun openCoverEditor(target: Target) {
        adding = null
        editing = null
        designing = target
    }

    internal fun closeCoverEditor() {
        designing = null
    }

    /**
     * A number that grows each time [playlistId] is changed from these pages. The playlist page
     * reloads when it changes.
     */
    fun revision(playlistId: String): Int = revisions[playlistId] ?: 0

    /** Records a change to [playlistId]: its saved copy is marked stale and open pages reload. */
    internal fun changed(context: Context, playlistId: String) {
        Api.HomeCache.invalidatePlaylist(context.applicationContext, playlistId)
        adders.remove(playlistId)
        revisions[playlistId] = revision(playlistId) + 1
    }

    /** The role remembered for [playlistId] in this session, or null before it was read. */
    fun knownRole(playlistId: String): PlaylistRole? = roles[playlistId]

    /**
     * Reads what the listener may change on [playlistId]. A failed lookup (no connection, signed
     * out) gives [PlaylistRole.NONE] and is not remembered, so a later visit asks again. A role
     * read for an account that was replaced during the lookup gives [PlaylistRole.NONE] too.
     */
    suspend fun role(context: Context, playlistId: String): PlaylistRole {
        roles[playlistId]?.let { return it }
        val generation = Api.HomeCache.generation()
        return withContext(Dispatchers.IO) {
            runCatching {
                if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching null
                val access = Spotify.playlistAccess(playlistId).getOrThrow()
                val me = if (access.canEditMetadata) null else Spotify.userId().getOrNull()
                PlaylistEditLogic.role(access.ownerId, me, access.canEditItems, access.canEditMetadata)
                    .takeIf { rememberRole(playlistId, it, generation) }
            }.onFailure { Log.w(TAG, "role lookup failed for $playlistId: ${it.message}") }
                .getOrNull() ?: PlaylistRole.NONE
        }
    }

    /**
     * Who added each song of [playlistId], keyed by track id. Empty when one person added every
     * song, when the lookup fails or when the account was replaced during it. The answer is kept
     * for the session until the playlist changes.
     */
    suspend fun adders(context: Context, playlistId: String): Map<String, AddedBy> {
        adders[playlistId]?.let { return it }
        val generation = Api.HomeCache.generation()
        return withContext(Dispatchers.IO) {
            runCatching {
                if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching null
                val list = Spotify.playlistAdders(playlistId).getOrThrow()
                PlaylistEditLogic.addersByTrack(list.map { it.itemUri to AddedBy(it.name, it.image, it.userUri) })
                    .takeIf { rememberAdders(playlistId, it, generation) }
            }.onFailure { Log.w(TAG, "adder lookup failed for $playlistId: ${it.message}") }
                .getOrNull().orEmpty()
        }
    }

    /** Converts a catalog track to an Add songs row, or null for a track without an id. */
    internal fun candidate(track: SpotifyTrack): AddCandidate? {
        if (track.id.isBlank()) return null
        val images = track.album?.images.orEmpty()
        val cover = images.filter { (it.width ?: 300) >= 120 }.minByOrNull { it.width ?: 300 }?.url
            ?: images.firstOrNull()?.url.orEmpty()
        return AddCandidate(
            id = track.id,
            title = track.name,
            artists = track.artists.joinToString(", ") { it.name },
            cover = cover,
            durationMs = track.durationMs,
            explicit = track.explicit,
        )
    }

    /** Searches the catalog for songs matching [query]. */
    internal suspend fun search(query: String): Result<List<AddCandidate>> = withContext(Dispatchers.IO) {
        Spotify.search(query, types = listOf("track"), limit = 30)
            // One row per song: the result list is keyed by song id, and lazy lists refuse a repeated key.
            .map { result -> result.tracks?.items.orEmpty().mapNotNull { candidate(it) }.distinctBy { it.id } }
    }

    /**
     * The listener's most recent liked songs for the Add to this playlist page: the list already
     * held for the Liked Songs page, or else the first page read from the library.
     */
    internal suspend fun likedCandidates(context: Context): Result<List<AddCandidate>> = withContext(Dispatchers.IO) {
        val held = Api.HomeCache.likedSongs
        if (!held.isNullOrEmpty()) {
            return@withContext Result.success(
                held.asSequence().filter { it.spotifyTrackId.isNotBlank() }.take(100).map { song ->
                    AddCandidate(
                        id = song.spotifyTrackId,
                        title = song.title,
                        artists = song.singer,
                        cover = song.coverUri,
                        durationMs = song.durationMs,
                        explicit = song.explicit,
                    )
                }.distinctBy { it.id }.toList(),
            )
        }
        runCatching {
            SpotifyTokenProvider.ensureToken(context.applicationContext)
            Spotify.likedSongs(limit = 50).getOrThrow().items.mapNotNull { candidate(it.track) }.distinctBy { it.id }
        }
    }

    /**
     * The songs of the Liked Songs list held in memory, as Add page songs, for matching typed text
     * on the device. Built once per held list.
     */
    internal fun heldLikedCandidates(): List<AddCandidate> {
        val held = Api.HomeCache.likedSongs ?: return emptyList()
        heldLiked?.takeIf { it.first === held }?.let { return it.second }
        val songs = held.asSequence().filter { it.spotifyTrackId.isNotBlank() }.map { song ->
            AddCandidate(
                id = song.spotifyTrackId,
                title = song.title,
                artists = song.singer,
                cover = song.coverUri,
                durationMs = song.durationMs,
                explicit = song.explicit,
            )
        }.toList()
        heldLiked = held to songs
        return songs
    }

    @Volatile
    private var heldLiked: Pair<List<SongsModel>, List<AddCandidate>>? = null

    /** Songs like [trackId] from the catalog's recommendations, or none when they cannot be read. */
    internal suspend fun related(context: Context, trackId: String): List<AddCandidate> = withContext(Dispatchers.IO) {
        runCatching {
            SpotifyTokenProvider.ensureToken(context.applicationContext)
            Spotify.recommendedTracks(trackId).getOrThrow().mapNotNull { candidate(it) }
        }.getOrDefault(emptyList())
    }

    /**
     * The songs played most recently on this device, newest first, with their artwork read from
     * the catalog. Songs the catalog does not return are left out.
     */
    internal suspend fun recentCandidates(context: Context): Result<List<AddCandidate>> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = com.music.spotui.play.PlayHistory.recentTrackIds(Spotify.TRACKS_PER_DECORATE)
            if (ids.isEmpty()) return@runCatching emptyList()
            recentAhead?.takeIf { it.key == ids.joinToString(",") }?.let { return@runCatching it.songs }
            SpotifyTokenProvider.ensureToken(context.applicationContext)
            val byId = Spotify.tracksMetadata(ids).getOrThrow().mapNotNull { candidate(it) }.associateBy { it.id }
            ids.mapNotNull { byId[it] }.also { recentAhead = AheadList(ids.joinToString(","), it) }
        }
    }

    /** A list for the Add to this playlist page read ahead of time, and what it was read for. */
    private class AheadList(val key: String, val songs: List<AddCandidate>)

    /** First-round suggestions read ahead, by playlist id. */
    private val suggestionsAhead = ConcurrentHashMap<String, AheadList>()

    /** The recently played songs as last read, with the song ids they were read for. */
    @Volatile
    private var recentAhead: AheadList? = null

    private fun suggestionsKey(target: Target): String = target.trackIds.hashCode().toString()

    /**
     * The first suggestions for [target] read ahead of time, while the playlist page was open, or
     * null when none are held for the songs it holds now.
     */
    internal fun suggestionsAhead(target: Target): List<AddCandidate>? =
        suggestionsAhead[target.id]?.takeIf { it.key == suggestionsKey(target) }?.songs

    /** The recently played songs held from the last reading, for the page to show at once. */
    internal fun recentAhead(): List<AddCandidate>? = recentAhead?.songs

    /**
     * Reads the first suggestions and the recently played songs for [target] ahead of time, so the
     * Add to this playlist page lists them as soon as it opens. Lists already held are kept.
     */
    internal suspend fun readAddListsAhead(context: Context, target: Target) {
        if (suggestionsAhead(target) == null) {
            val (pool, _) = seedPool(target, emptyList())
            val exclude = target.trackIds.filter { it.isNotBlank() }.toSet()
            suggestions(context, pool, exclude, 0).getOrNull()?.takeIf { it.isNotEmpty() }?.let {
                suggestionsAhead[target.id] = AheadList(suggestionsKey(target), it)
            }
        }
        recentCandidates(context)
    }

    /** Keeps [songs] as the first suggestions shown for [target]. */
    internal fun keepSuggestions(target: Target, songs: List<AddCandidate>) {
        if (songs.isNotEmpty()) suggestionsAhead[target.id] = AheadList(suggestionsKey(target), songs)
    }

    /**
     * The songs suggestions start from: the playlist's songs and those added on the page, or, for
     * an empty playlist, the listener's most recent liked songs. The flag tells which was used.
     */
    internal fun seedPool(target: Target, added: List<String>): Pair<List<String>, Boolean> {
        val own = (target.trackIds + added).filter { it.isNotBlank() }
        if (own.isNotEmpty()) return own to false
        val liked = Api.HomeCache.likedSongs.orEmpty().map { it.spotifyTrackId }.filter { it.isNotBlank() }.take(50)
        return liked to true
    }

    /**
     * Songs suggested from [seedPool]: catalog recommendations for a few of its songs, interleaved,
     * without the songs in [exclude]. Each [round] starts from other seed songs. Fails only when
     * every seed lookup fails.
     */
    internal suspend fun suggestions(
        context: Context,
        seedPool: List<String>,
        exclude: Set<String>,
        round: Int,
    ): Result<List<AddCandidate>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val seeds = PlaylistEditLogic.seeds(seedPool, round = round)
                if (seeds.isEmpty()) return@runCatching emptyList()
                SpotifyTokenProvider.ensureToken(context.applicationContext)
                // One request per seed song, sent together.
                val answers = coroutineScope { seeds.map { seed -> async { Spotify.recommendedTracks(seed) } }.awaitAll() }
                if (answers.all { it.isFailure }) throw answers.first().exceptionOrNull() ?: IllegalStateException()
                val lists = answers.map { answer -> answer.getOrNull().orEmpty().mapNotNull { candidate(it) } }
                PlaylistEditLogic.mergeSuggestions(lists, exclude)
            }
        }

    /** The add or remove request of each song on the Add page, by playlist and song, run in order. */
    private val songJobs = HashMap<String, Job>()

    /**
     * Adds [song] to [playlistId] when [wanted] is true, or takes the copy added from the Add
     * page out again when it is false, as a second tap on the song's check mark does. Requests
     * for the same song run one after another in the order of the taps, and go on after the page
     * closes. [onResult] runs on the main thread with whether the request succeeded.
     */
    internal fun setAdded(context: Context, playlistId: String, song: AddCandidate, wanted: Boolean, onResult: (Boolean) -> Unit) {
        val app = context.applicationContext
        val key = playlistId + ":" + song.id
        val previous = songJobs[key]
        val job = background.launch {
            previous?.join()
            val ok = runCatching { if (wanted) add(app, playlistId, song) else takeBack(app, playlistId, song) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)
            onResult(ok)
        }
        songJobs[key] = job
        job.invokeOnCompletion { background.launch { if (songJobs[key] === job) songJobs.remove(key) } }
    }

    /**
     * Adds one song to the end of [playlistId], where the official app adds it too. The song
     * shows at once at the end of the open playlist page and is taken off again when the playlist
     * service refuses it. For [LIKED_TARGET] the song is liked.
     */
    private suspend fun add(context: Context, playlistId: String, song: AddCandidate): Boolean {
        val app = context.applicationContext
        if (playlistId == LIKED_TARGET) {
            // Liking shows at once and is stored and sent by the like queue (SpotifySync.setLiked).
            val row = song.toSong()
            return withContext(Dispatchers.Main) {
                com.music.spotui.data.api.SpotifySync.setLiked(app, row.id, row.spotifyTrackId, true)
            }
        }
        val scope = Api.HomeCache.scope(app)
        appendLocally(app, playlistId, scope, listOf(song.toSong()))
        val ok = withContext(Dispatchers.IO) {
            SpotifyTokenProvider.ensureToken(app) &&
                Spotify.addTracksToPlaylist(playlistId, listOf(song.uri))
                    .onFailure { Log.w(TAG, "add failed for $playlistId: ${it.message}") }
                    .isSuccess
        }
        if (!ok) showLocally(app, playlistId, scope) { list -> PlaylistEditLogic.withoutLast(list, song.id) { it.spotifyTrackId } }
        return ok
    }

    /**
     * Takes back a song added from the Add page: the last copy of [song] in [playlistId] (the one
     * just added at the end) leaves the open page at once and is removed on the playlist service.
     * A copy that is no longer there counts as removed. For [LIKED_TARGET] the song is unliked.
     */
    private suspend fun takeBack(context: Context, playlistId: String, song: AddCandidate): Boolean {
        val app = context.applicationContext
        if (playlistId == LIKED_TARGET) {
            val row = song.toSong()
            return withContext(Dispatchers.Main) {
                com.music.spotui.data.api.SpotifySync.setLiked(app, row.id, row.spotifyTrackId, false)
            }
        }
        val scope = Api.HomeCache.scope(app)
        showLocally(app, playlistId, scope) { list -> PlaylistEditLogic.withoutLast(list, song.id) { it.spotifyTrackId } }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                check(SpotifyTokenProvider.ensureToken(app)) { "not signed in" }
                val item = lastItem(playlistId, song.id)
                if (item != null) Spotify.removeTracksFromPlaylist(playlistId, listOf(item)).getOrThrow()
                true
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "taking back ${song.id} from $playlistId failed: ${it.message}")
            }.getOrDefault(false)
        }
        if (!ok) appendLocally(app, playlistId, scope, listOf(song.toSong()))
        return ok
    }

    /** How many songs at the end of a playlist are searched for a song just added, before the whole playlist. */
    private const val TAIL_SEARCH = 300

    /**
     * The item of the last copy of [trackId] in [playlistId], with the item id the playlist service
     * needs to remove it, or null when the playlist no longer holds the song. A song just added is
     * at the end, so the last pages are read first; the whole playlist is read only when the song
     * is not among its last [TAIL_SEARCH] songs.
     */
    private suspend fun lastItem(playlistId: String, trackId: String): Spotify.PlaylistItemRef? {
        fun ref(row: SpotifyPlaylistTrack) = row.uid?.let { Spotify.PlaylistItemRef(uri = "spotify:track:$trackId", uid = it) }
        val total = Spotify.playlistTracks(playlistId, limit = 1, offset = 0).getOrThrow().total
        var end = total
        while (end > 0 && total - end < TAIL_SEARCH) {
            val start = (end - ORDER_PAGE).coerceAtLeast(0)
            val page = Spotify.playlistTracks(playlistId, limit = end - start, offset = start).getOrThrow()
            page.items.lastOrNull { it.track?.id == trackId && it.uid != null }?.let { return ref(it) }
            end = start
        }
        if (end <= 0) return null
        return readRows(playlistId, MAX_PLAYLIST_ITEMS).lastOrNull { it.track?.id == trackId && it.uid != null }?.let(::ref)
    }

    /**
     * Reports the songs added from the Add page once it closes. The open playlist page already
     * shows them at the end, so the playlist is not read again now; the held copy is compared with
     * the playlist service on the next visit. The notice carries Show, which scrolls an open page
     * of the playlist to the first song added.
     */
    internal fun addsDone(context: Context, target: Target, songIds: List<String>) {
        if (songIds.isEmpty()) return
        val name = target.name.ifBlank { Lang.t("the playlist") }
        val text = if (songIds.size == 1) {
            Lang.t("Added 1 song to {}").replace("{}", name)
        } else {
            Lang.t("Added {} songs to {}").replaceFirst("{}", songIds.size.toString()).replaceFirst("{}", name)
        }
        if (isLiked(target)) {
            AppNotice.success(text)
            return
        }
        settled(context.applicationContext, target.id)
        val first = songIds.first()
        // The notice stays a little longer than plain messages, so there is time to tap Show.
        AppNotice.show(text, AppNoticeKind.SUCCESS, AppNotice.LONG_MS + 1_000L, Lang.t("Show"), Runnable { revealed.tryEmit(target.id to first) })
    }

    /** Shows [songs] at the end of [playlistId]'s open page and held copy, each once. */
    private fun appendLocally(context: Context, playlistId: String, scope: Api.HomeCache.Scope, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        showLocally(context, playlistId, scope) { list ->
            val present = list.mapTo(HashSet()) { it.spotifyTrackId }
            val missing = songs.filter { it.spotifyTrackId.isNotBlank() && it.spotifyTrackId !in present }
            if (missing.isEmpty()) list else list + missing
        }
    }

    /** A playlist row for [this] song, as the playlist page shows it until the playlist is read again. */
    internal fun AddCandidate.toSong(): SongsModel = SongsModel(
        id = ("track:$id").hashCode() and 0x7fffffff,
        title = title,
        album = "",
        singer = artists,
        coverUri = cover,
        url = com.music.spotui.di.SongPlayer.buildSpotifyPlayQuery(id, title, artists),
        spotifyTrackId = id,
        explicit = explicit,
        durationMs = durationMs,
        addedAt = System.currentTimeMillis(),
    )

    /**
     * Prepares the picture at [uri] for upload: decoded at a reduced size, turned upright from its
     * camera orientation, cut to its centred square, scaled to [PlaylistEditLogic.COVER_SIZE] and
     * compressed to JPEG within [PlaylistEditLogic.COVER_MAX_BYTES]. Returns the bytes and a preview
     * bitmap, or null when the picture cannot be read.
     */
    internal suspend fun prepareCover(context: Context, uri: Uri): Pair<ByteArray, Bitmap>? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val options = BitmapFactory.Options().apply {
                inSampleSize = PlaylistEditLogic.sampleSize(bounds.outWidth, bounds.outHeight)
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                ?: return@runCatching null
            val rotation = resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            val (left, top, side) = PlaylistEditLogic.centreSquare(decoded.width, decoded.height)
            val matrix = Matrix().apply {
                val scale = PlaylistEditLogic.COVER_SIZE.toFloat() / side
                postScale(scale, scale)
                if (rotation != 0f) postRotate(rotation)
            }
            val square = Bitmap.createBitmap(decoded, left, top, side, side, matrix, true)
            if (square !== decoded) decoded.recycle()
            encodeCover(square) to square
        }.onFailure { Log.w(TAG, "cover preparation failed: ${it.message}") }.getOrNull()
    }

    /**
     * Compresses a square cover [bitmap] to JPEG, trying [PlaylistEditLogic.COVER_QUALITIES] in turn
     * until the file fits [PlaylistEditLogic.COVER_MAX_BYTES]. Returns the last attempt when none fits.
     */
    fun encodeCover(bitmap: Bitmap): ByteArray {
        var bytes = ByteArray(0)
        for (quality in PlaylistEditLogic.COVER_QUALITIES) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            bytes = out.toByteArray()
            if (bytes.size <= PlaylistEditLogic.COVER_MAX_BYTES) break
        }
        return bytes
    }

    /**
     * Saves the Edit page: [cover] when a new picture was chosen, then the name and description
     * when they differ from [target]. Returns null on success, else a message for the listener.
     */
    internal suspend fun save(
        context: Context,
        target: Target,
        name: String,
        description: String,
        cover: ByteArray?,
    ): String? = withContext(Dispatchers.IO) {
        // The account is read before the requests, so the in-memory library is changed only for
        // the account the edit was made on.
        val account = Api.HomeCache.scope(context.applicationContext)
        if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) {
            return@withContext "Sign in to change this playlist"
        }
        var pictureFailed = false
        var shownCover: String? = null
        if (cover != null) {
            Spotify.setPlaylistCover(target.id, cover).onFailure {
                Log.w(TAG, "cover upload failed for ${target.id}: ${it.message}")
                pictureFailed = true
            }
            // The uploaded picture is shown from a copy on the device until the playlist service
            // reports its own address for it, which can take a while after the upload.
            if (!pictureFailed) shownCover = keepCoverCopy(context, target.id, cover)
        }
        val newName = name.takeIf { it != target.name }
        val newDescription = description.takeIf { it != target.description }
        var detailsFailed = false
        if (newName != null || newDescription != null) {
            Spotify.editPlaylistAttributes(target.id, newName = newName, newDescription = newDescription).onFailure {
                Log.w(TAG, "details change failed for ${target.id}: ${it.message}")
                detailsFailed = true
            }
            if (!detailsFailed && newName != null) {
                Api.HomeCache.editLibrary(context.applicationContext, account) { entries ->
                    entries.map { entry ->
                        if (entry.isPlaylist && entry.spotifyId == target.id) entry.copy(name = newName) else entry
                    }
                }
                // The rename is announced only for the account it was made on.
                if (Api.HomeCache.isCurrent(context.applicationContext, account.key, account.generation)) {
                    renamed.tryEmit(target.id to newName)
                }
            }
        }
        if (!pictureFailed || !detailsFailed) {
            val savedName = newName?.takeIf { !detailsFailed }
            val savedDescription = newDescription?.takeIf { !detailsFailed }
            if (savedName != null || savedDescription != null || shownCover != null) {
                withContext(Dispatchers.Main) {
                    val before = headerEdits[target.id]
                    headerEdits[target.id] = HeaderEdit(
                        name = savedName ?: before?.name,
                        description = savedDescription ?: before?.description,
                        cover = shownCover ?: before?.cover,
                        coverBefore = if (shownCover != null) target.cover else before?.coverBefore,
                        at = android.os.SystemClock.elapsedRealtime(),
                    )
                    if (shownCover != null && Api.HomeCache.isCurrent(context.applicationContext, account.key, account.generation)) {
                        recovered.tryEmit(target.id to shownCover)
                    }
                }
            }
            changed(context, target.id)
        }
        when {
            pictureFailed && detailsFailed -> "Couldn't save the changes"
            pictureFailed -> "Couldn't change the picture"
            detailsFailed -> "Couldn't change the name or description"
            else -> null
        }
    }

    /**
     * Writes [bytes], a picture just uploaded for [playlistId], to the app's cache and returns
     * its path, or null when it cannot be written. Older copies for the playlist are deleted.
     */
    private fun keepCoverCopy(context: Context, playlistId: String, bytes: ByteArray): String? =
        runCatching {
            val folder = File(context.cacheDir, "playlist-covers").apply { mkdirs() }
            folder.listFiles { file -> file.name.startsWith("$playlistId-") }?.forEach { it.delete() }
            File(folder, "$playlistId-${System.currentTimeMillis()}.jpg").apply { writeBytes(bytes) }.absolutePath
        }.onFailure { Log.w(TAG, "keeping the picture of $playlistId failed: ${it.message}") }.getOrNull()

    /** Visibilities chosen in this session, shown before the playlist service confirms them. */
    private val shownVisibilities = mutableStateMapOf<String, PlaylistVisibility>()

    /**
     * The visibility last chosen for [playlistId] in this session, shown at once while the change
     * is sent, or null when none was chosen. Reads snapshot state.
     */
    fun shownVisibility(playlistId: String): PlaylistVisibility? = shownVisibilities[playlistId]

    /** The visibility remembered for [playlistId] in this session, or null before it was read. */
    fun knownVisibility(playlistId: String): PlaylistVisibility? = visibilities[playlistId]

    /**
     * Reads whether [playlistId] is public, private or collaborative with the listener's account.
     * Null when it cannot be read (no connection, signed out, no answer); that is not remembered.
     */
    suspend fun visibility(context: Context, playlistId: String): PlaylistVisibility? {
        visibilities[playlistId]?.let { return it }
        val generation = Api.HomeCache.generation()
        return withContext(Dispatchers.IO) {
            runCatching {
                if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching null
                PlaylistEditLogic.visibility(Spotify.playlistBasePermission(playlistId).getOrThrow())
            }.onFailure { Log.w(TAG, "visibility lookup failed for $playlistId: ${it.message}") }
                .getOrNull()
                ?.also { found ->
                    synchronized(roles) { if (Api.HomeCache.generation() == generation) visibilities[playlistId] = found }
                }
        }
    }

    /**
     * Makes [playlistId] public or private on the listener's account and reports the result in
     * the notice pill. The base permission is read back afterwards; a change the account did not
     * apply counts as failed. Returns true when it was applied.
     */
    suspend fun setPublic(context: Context, playlistId: String, public: Boolean): Boolean {
        val app = context.applicationContext
        val wanted = if (public) PlaylistVisibility.PUBLIC else PlaylistVisibility.PRIVATE
        // Open pages show the new visibility at once; it is taken back when the change fails.
        withContext(Dispatchers.Main) { shownVisibilities[playlistId] = wanted }
        val applied = withContext(Dispatchers.IO) {
            if (!SpotifyTokenProvider.ensureToken(app)) return@withContext false
            val sent = Spotify.setPlaylistPublic(playlistId, public)
                .onFailure { Log.w(TAG, "visibility change failed for $playlistId: ${it.message}") }
                .isSuccess
            if (!sent) return@withContext false
            // The playlist answer can trail the change by a moment, so a stale answer is read once more.
            var readBack = Spotify.playlistAccess(playlistId).getOrNull()?.basePermission
            if (!PlaylistEditLogic.visibilityApplied(public, readBack)) {
                kotlinx.coroutines.delay(1_500)
                readBack = Spotify.playlistAccess(playlistId).getOrNull()?.basePermission
            }
            PlaylistEditLogic.visibilityApplied(public, readBack).also {
                if (!it) Log.w(TAG, "visibility change for $playlistId not applied, account reports $readBack")
            }
        }
        if (applied) {
            visibilities[playlistId] = if (public) PlaylistVisibility.PUBLIC else PlaylistVisibility.PRIVATE
            changed(app, playlistId)
            AppNotice.success(Lang.t(if (public) "Playlist made public" else "Playlist made private"))
        } else {
            withContext(Dispatchers.Main) { if (shownVisibilities[playlistId] == wanted) shownVisibilities.remove(playlistId) }
            AppNotice.error(Lang.t("Couldn't change who can see this playlist"))
        }
        return applied
    }

    /**
     * Creates a link that lets others add songs to [playlistId] and opens the share sheet with it.
     * Failures are reported in the notice pill.
     */
    internal suspend fun invite(context: Context, playlistId: String, name: String) {
        val link = withContext(Dispatchers.IO) {
            if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@withContext null
            Spotify.playlistInviteLink(playlistId)
                .onFailure { Log.w(TAG, "invite link failed for $playlistId: ${it.message}") }
                .getOrNull()
        }
        if (link == null) {
            AppNotice.error(Lang.t("Couldn't create an invite link"))
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, PlaylistEditLogic.inviteText(name, link))
            putExtra(Intent.EXTRA_SUBJECT, name)
        }
        val chooser = Intent.createChooser(send, Lang.t("Invite collaborators")).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
            .onFailure { AppNotice.error(Lang.t("No app can share this link")) }
    }
}
