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

package com.music.spotui.library

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyFolders
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SnapshotEdits
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.cache.AccountLists
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

/**
 * A folder of the Library. [playlists] and [folders] are the ids of what it holds directly, in
 * order, and [parent] is the folder it is in, or null at the top level.
 */
@Immutable
data class LibraryFolder(
    val id: String,
    val name: String,
    val parent: String?,
    val playlists: List<String>,
    val folders: List<String>,
)

/** The account's folders, built from its list of playlists and folders ([build]). */
@Immutable
class FolderTree private constructor(val uris: List<String>, private val byId: Map<String, LibraryFolder>) {
    private val owners: Map<String, String> =
        byId.values.flatMap { folder -> folder.playlists.map { it to folder.id } }.toMap()

    /** Every folder, in library order. */
    val folders: List<LibraryFolder> = byId.values.toList()

    fun folder(id: String?): LibraryFolder? = id?.let(byId::get)

    /** The folder that holds the playlist [playlistId] directly, or null when it is in none. */
    fun folderOf(playlistId: String): LibraryFolder? = byId[owners[playlistId]]

    /** Every playlist in the folder [id], those of the folders inside it included. */
    fun playlistsIn(id: String): Set<String> {
        val folder = byId[id] ?: return emptySet()
        return folder.playlists.toHashSet().apply { folder.folders.forEach { addAll(playlistsIn(it)) } }
    }

    /** The folders directly in [parent], or at the top level when it is null. */
    fun foldersIn(parent: String?): List<LibraryFolder> = folders.filter { it.parent == parent }

    /** Whether the folder [inner] is [outer] or somewhere inside it. */
    fun isWithin(inner: String, outer: String): Boolean {
        var at: String? = inner
        while (at != null) {
            if (at == outer) return true
            at = byId[at]?.parent
        }
        return false
    }

    override fun equals(other: Any?): Boolean = other is FolderTree && other.uris == uris

    override fun hashCode(): Int = uris.hashCode()

    companion object {
        val EMPTY = FolderTree(emptyList(), emptyMap())

        private const val PLAYLIST = "spotify:playlist:"

        /**
         * Builds the folders from the items of the account's list ([com.metrolist.spotify.Rootlist]).
         * A folder is the items between its two markers. A marker without its partner is left out,
         * and what it would have held stays at the level it was found.
         */
        fun build(uris: List<String>): FolderTree {
            class Open(val id: String, val name: String, val parent: String?) {
                val playlists = ArrayList<String>()
                val folders = ArrayList<String>()
            }
            val ended = uris.mapNotNullTo(HashSet()) { SpotifyFolders.endId(it) }
            val order = ArrayList<Open>()
            val stack = ArrayDeque<Open>()
            val seen = HashSet<String>()
            for (uri in uris) {
                val start = SpotifyFolders.startId(uri)
                val end = SpotifyFolders.endId(uri)
                when {
                    start != null -> if (start in ended && seen.add(start)) {
                        val folder = Open(start, SpotifyFolders.nameOf(uri), stack.lastOrNull()?.id)
                        stack.lastOrNull()?.folders?.add(start)
                        order += folder
                        stack.addLast(folder)
                    }
                    end != null -> if (stack.any { it.id == end }) {
                        while (stack.removeLast().id != end) Unit
                    }
                    // Older addresses name the owner as well: spotify:user:<name>:playlist:<id>.
                    uri.startsWith(PLAYLIST) || ":playlist:" in uri -> stack.lastOrNull()?.playlists?.add(uri.substringAfterLast(':'))
                }
            }
            val built = LinkedHashMap<String, LibraryFolder>()
            for (folder in order) {
                built[folder.id] = LibraryFolder(folder.id, folder.name, folder.parent, folder.playlists.distinct(), folder.folders)
            }
            return FolderTree(uris, built)
        }

        // The edits below return the list as the service will have it after the change, so the
        // Library shows a change at once.

        internal fun created(uris: List<String>, id: String, name: String, inside: List<String>): List<String> =
            listOf(SpotifyFolders.startUri(id, name)) + inside + SpotifyFolders.endUri(id) + (uris - inside.toSet())

        internal fun renamed(uris: List<String>, id: String, name: String): List<String> =
            uris.map { if (SpotifyFolders.startId(it) == id) SpotifyFolders.startUri(id, name) else it }

        internal fun dissolved(uris: List<String>, id: String): List<String> =
            uris.filterNot { SpotifyFolders.startId(it) == id || SpotifyFolders.endId(it) == id }

        internal fun deleted(uris: List<String>, id: String): List<String> {
            val range = SpotifyFolders.range(uris, id) ?: return uris
            return uris.filterIndexed { index, _ -> index !in range }
        }

        internal fun withoutPlaylist(uris: List<String>, playlistId: String): List<String> =
            uris.filterNot { it.endsWith(":playlist:$playlistId") }

        internal fun movedPlaylist(uris: List<String>, uri: String, into: String?): List<String> {
            val rest = uris - uri
            val at = if (into == null) 0 else rest.indexOfFirst { SpotifyFolders.startId(it) == into } + 1
            if (into != null && at == 0) return uris
            return rest.subList(0, at) + uri + rest.subList(at, rest.size)
        }

        internal fun movedFolder(uris: List<String>, id: String, into: String?): List<String> {
            val range = SpotifyFolders.range(uris, id) ?: return uris
            val block = uris.slice(range)
            if (into != null && block.any { SpotifyFolders.startId(it) == into }) return uris
            val rest = uris.filterIndexed { index, _ -> index !in range }
            val at = if (into == null) 0 else rest.indexOfFirst { SpotifyFolders.startId(it) == into } + 1
            if (into != null && at == 0) return uris
            return rest.subList(0, at) + block + rest.subList(at, rest.size)
        }
    }
}

/**
 * The Library's folders: read from the account, kept on the phone so the Library opens with them,
 * and changed from the Library. A change shows at once and is taken back with a notice when the
 * service refuses it. Changes are sent one at a time, in the order they were made.
 */
object LibraryFolders {
    private const val TAG = "SpotishitFolders"
    private const val STORE = "folders"
    private const val FRESH_MS = 2 * 60_000L

    /** How long after a change the list is read again, so it matches what the service made of it. */
    private const val SETTLE_MS = 2_500L

    /** How long a list outside of the app's pages waits for the folders. */
    private const val LOAD_MS = 5_000L

    /** The account's folders as they are shown now. */
    var tree by mutableStateOf(FolderTree.EMPTY)
        private set

    /** The folders made in this session. An empty one is listed first, so it is easy to find. */
    var fresh by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Playlists deleted together with their folder, hidden until they are added to the library again. */
    var leaving by mutableStateOf<Set<String>>(emptySet())
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sending = Mutex()

    // The changes sent or waiting to be sent; a list read while one is under way is not shown,
    // because it may not have the change yet.
    private var edits = 0

    // The list as it is without the changes that are still on their way, and those changes in order.
    private var settled: List<String> = emptyList()
    private val pending = ArrayList<(List<String>) -> List<String>>()
    private var readAt = 0L
    private var generation = -1L

    // The latest read of the stored folders and of the account's list.
    private var opening: Job? = null
    private var reading: Job? = null

    init {
        HomeCache.addRetireListener(Runnable { scope.launch { reset() } })
    }

    private fun reset() {
        tree = FolderTree.EMPTY
        fresh = emptySet()
        leaving = emptySet()
        pending.clear()
        readAt = 0L
        generation = -1L
    }

    /** Shows the stored folders when none are shown yet, and reads them again when they are old. */
    fun open(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        val now = HomeCache.generation()
        if (generation != now) {
            generation = now
            readAt = 0L
            opening = scope.launch {
                val stored = withContext(Dispatchers.IO) { stored(app) }
                if (generation == now && readAt == 0L && stored != null) tree = stored
            }
        }
        if (!force && readAt != 0L && android.os.SystemClock.elapsedRealtime() - readAt < FRESH_MS) return
        reading = scope.launch { refresh(app) }
    }

    /**
     * The folders for a list outside of the app's pages, such as the car's. It waits for the stored ones,
     * and when there are none a moment for those of the account.
     */
    suspend fun load(context: Context): FolderTree = withContext(Dispatchers.Main.immediate) {
        open(context)
        withTimeoutOrNull(LOAD_MS) {
            opening?.join()
            if (tree.folders.isEmpty()) reading?.join()
        }
        tree
    }

    private fun stored(context: Context): FolderTree? {
        val uris = AccountLists.read(context, STORE)?.optJSONArray("uris") ?: return null
        return FolderTree.build(List(uris.length()) { uris.optString(it) })
    }

    private suspend fun refresh(app: Context) {
        val account = HomeCache.scope(app)
        val before = edits
        val read = withContext(Dispatchers.IO) {
            runCatching {
                check(SpotifyTokenProvider.ensureToken(app)) { "not signed in" }
                Spotify.rootlist().getOrThrow()
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "reading the folders failed: ${it.message}")
            }.getOrNull()
        } ?: return
        if (HomeCache.scope(app) != account || edits != before || sending.isLocked) return
        readAt = android.os.SystemClock.elapsedRealtime()
        // A deleted playlist that is in the account's list again was added on another device.
        if (leaving.isNotEmpty()) leaving = leaving - read.uris.mapTo(HashSet()) { it.substringAfterLast(':') }
        show(app, account, read.uris)
    }

    private fun show(app: Context, account: HomeCache.Scope, uris: List<String>) {
        val next = FolderTree.build(uris)
        if (next == tree) return
        tree = next
        scope.launch(Dispatchers.IO) {
            AccountLists.write(app, account, STORE, JSONObject().put("uris", JSONArray(uris)))
        }
    }

    /**
     * Shows [local] at once and sends the change made by [send]. When it cannot be made it is taken
     * back, with [failure] as the notice; the changes made since then stay.
     */
    private fun change(
        context: Context,
        local: (List<String>) -> List<String>,
        failure: String,
        onFailure: () -> Unit = {},
        send: suspend () -> Unit,
    ) {
        val app = context.applicationContext
        val account = HomeCache.scope(app)
        if (pending.isEmpty()) settled = tree.uris
        pending += local
        edits++
        show(app, account, local(tree.uris))
        scope.launch {
            val ok = sending.withLock {
                withContext(Dispatchers.IO) {
                    runCatching {
                        check(SpotifyTokenProvider.ensureToken(app) && HomeCache.scope(app) == account) { "not signed in" }
                        send()
                    }.onFailure { Log.w(TAG, "changing the folders failed: ${it.message}") }.isSuccess
                }
            }
            if (HomeCache.scope(app) != account) return@launch
            pending -= local
            if (ok) {
                settled = local(settled)
            } else {
                onFailure()
                show(app, account, pending.fold(settled) { uris, change -> change(uris) })
                AppNotice.error(Lang.t(failure))
            }
            val mine = edits
            delay(SETTLE_MS)
            if (edits == mine) refresh(app)
        }
    }

    private suspend fun apply(ops: List<JsonObject>, revision: String? = null) {
        Spotify.changeRootlist(ops, revision).getOrThrow()
    }

    /**
     * Creates a folder named [name], with the playlists [inside] moved into it, in the folder
     * [into] or at the top level when it is null. Returns its id.
     */
    fun create(context: Context, name: String, inside: List<String> = emptyList(), into: String? = null): String {
        val id = SpotifyFolders.newId()
        val (smart, lists) = inside.partition { SmartPlaylists.isSmart(it) }
        val uris = lists.map { playlistUri(it) }
        val before = if (smart.isEmpty()) emptyList() else SmartPlaylists.all(context).filter { it.id in smart }
        val takeBack = { before.forEach { moveSmart(context, listOf(it.id), it.folder) } }
        change(context, { FolderTree.created(it, id, name, uris) }, "Couldn't create the folder", onFailure = takeBack) {
            apply(SpotifyFolders.create(id, name, uris, System.currentTimeMillis()))
        }
        fresh = fresh + id
        moveSmart(context, smart, id)
        if (into != null) moveFolder(context, id, into)
        return id
    }

    /** Gives the folder [id] the name [name]. */
    fun rename(context: Context, id: String, name: String) {
        if (tree.folder(id)?.name == name) return
        change(context, { FolderTree.renamed(it, id, name) }, "Couldn't rename the folder") {
            apply(SpotifyFolders.rename(id, name, SpotifyFolders.newId(), System.currentTimeMillis()))
        }
    }

    /** Deletes the folder [id] and keeps what is in it, at the level the folder was. */
    fun dissolve(context: Context, id: String) {
        val parent = tree.folder(id)?.parent
        val smart = SmartPlaylists.all(context).filter { it.folder == id }.map { it.id }
        moveSmart(context, smart, parent)
        change(context, { FolderTree.dissolved(it, id) }, "Couldn't delete the folder", onFailure = { moveSmart(context, smart, id) }) {
            apply(listOf(SpotifyFolders.remove(listOf(SpotifyFolders.startUri(id), SpotifyFolders.endUri(id)))))
        }
    }

    /** Deletes the folder [id] with every playlist and folder in it. */
    fun deleteAll(context: Context, id: String) {
        val app = context.applicationContext
        val account = HomeCache.scope(app)
        val smart = SmartPlaylists.all(app).filter { it.folder.isNotEmpty() && tree.isWithin(it.folder, id) }.map { it.id }
        val inside = tree.playlistsIn(id) + smart
        leaving = leaving + inside
        change(context, { FolderTree.deleted(it, id) }, "Couldn't delete the folder", onFailure = { leaving = leaving - inside }) {
            // The positions are read just before the change, and the change names the revision they
            // were read at, so the service refuses it if the list changed in between.
            val list = Spotify.rootlist().getOrThrow()
            val range = SpotifyFolders.range(list.uris, id) ?: return@change
            apply(listOf(SpotifyFolders.removeRange(range.first, range.last - range.first + 1)), list.revision)
            SnapshotEdits.editLibrary(app, account) { entries -> entries.filterNot { it.isPlaylist && it.spotifyId in inside } }
            SnapshotEdits.libraryChanged()
            smart.forEach { SmartPlaylists.delete(app, it) }
        }
    }

    /**
     * Takes the playlist [playlistId] out of the folder it is shown in, after it was deleted or
     * removed from the library.
     */
    fun playlistRemoved(context: Context, playlistId: String) {
        if (tree.folderOf(playlistId) == null) return
        // A list that is being read now may still have the playlist.
        edits++
        val app = context.applicationContext
        settled = FolderTree.withoutPlaylist(settled, playlistId)
        show(app, HomeCache.scope(app), FolderTree.withoutPlaylist(tree.uris, playlistId))
    }

    /** Lists the playlist [playlistId] again if it was deleted with its folder and was now added anew. */
    fun playlistAdded(playlistId: String) {
        leaving = leaving - playlistId
    }

    /** Moves the playlist [playlistId] into the folder [into], or out of its folder when null. */
    fun movePlaylist(context: Context, playlistId: String, into: String?) {
        if (SmartPlaylists.isSmart(playlistId)) return moveSmart(context, listOf(playlistId), into)
        val uri = tree.uris.firstOrNull { it.endsWith(":playlist:$playlistId") } ?: playlistUri(playlistId)
        change(context, { FolderTree.movedPlaylist(it, uri, into) }, "Couldn't move the playlist") {
            apply(listOf(if (into == null) SpotifyFolders.moveOut(listOf(uri)) else SpotifyFolders.moveInto(into, listOf(uri))))
        }
    }

    /** One thread at a time, so that a move that is taken back never overtakes the move itself. */
    private val smartMoves = Dispatchers.IO.limitedParallelism(1)

    /** Files the smart playlists [ids] under the folder [into]. They lie on this phone only, so the account hears nothing of it. */
    private fun moveSmart(context: Context, ids: List<String>, into: String?) {
        if (ids.isEmpty()) return
        val app = context.applicationContext
        scope.launch(smartMoves) {
            for (id in ids) SmartPlaylists.update(app, id) { it.copy(folder = into.orEmpty()) }
        }
    }

    /** Moves the folder [id] into the folder [into], or to the top level when null. */
    fun moveFolder(context: Context, id: String, into: String?) {
        if (into != null && tree.isWithin(into, id)) return
        change(context, { FolderTree.movedFolder(it, id, into) }, "Couldn't move the folder") {
            val list = Spotify.rootlist().getOrThrow()
            val range = SpotifyFolders.range(list.uris, id) ?: error("folder is gone")
            val to = if (into == null) 0 else (SpotifyFolders.range(list.uris, into) ?: error("target is gone")).first + 1
            apply(listOf(SpotifyFolders.moveRange(range.first, to, range.last - range.first + 1)), list.revision)
        }
    }

    private fun playlistUri(id: String) = "spotify:playlist:$id"
}
