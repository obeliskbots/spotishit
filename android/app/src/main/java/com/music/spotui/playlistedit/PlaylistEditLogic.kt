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

import com.music.spotui.library.FindText

/** What the signed-in listener may change on a playlist. */
enum class PlaylistRole {
    /** The listener owns the playlist: songs, details, picture and invitations. */
    OWNER,

    /** The playlist is shared with the listener, who may add songs to it. */
    CONTRIBUTOR,

    /** The playlist belongs to someone else and is read only. */
    NONE;

    /** Whether songs may be added. */
    val canAdd: Boolean get() = this != NONE

    /** Whether the name, description and picture may be changed, and others invited. */
    val canEdit: Boolean get() = this == OWNER
}

/** Who may open a playlist without being invited, from its base permission. */
enum class PlaylistVisibility {
    /** Anyone with the link can open it. */
    PUBLIC,

    /** Only the owner and its members can open it. */
    PRIVATE,

    /** Anyone with the link can add songs; it is changed from the collaboration tools instead. */
    COLLABORATIVE,
}

/**
 * One song offered on the Add songs page. [id] is its catalog id or, for a song of another engine,
 * the queue address it plays from, which is then [address] as well.
 */
data class AddCandidate(
    val id: String,
    val title: String,
    val artists: String,
    val cover: String,
    val durationMs: Int,
    val explicit: Boolean,
    val album: String = "",
    val address: String = "",
) {
    /** The address the playlist service uses for this catalog song. */
    val uri: String get() = "spotify:track:$id"
}

/** The adding user shown under a song of a shared playlist. */
data class AddedBy(val name: String, val image: String, val userUri: String)

/**
 * Pure rules of the playlist editing pages, kept apart from the interface so they can be tested
 * on the JVM.
 */
object PlaylistEditLogic {
    /** Side length of an uploaded playlist picture, in pixels. */
    const val COVER_SIZE = 640

    /** Largest picture the upload accepts, in bytes. Pictures are compressed until they fit. */
    const val COVER_MAX_BYTES = 256 * 1024

    /** JPEG qualities tried in order until a picture fits [COVER_MAX_BYTES]. */
    val COVER_QUALITIES = intArrayOf(90, 82, 74, 66, 58, 50)

    /** How many playlist songs seed the suggestions. */
    const val SEED_COUNT = 5

    /** How many suggestions the page shows at most. */
    const val SUGGESTION_LIMIT = 40

    /** The visibility for a playlist-permission base level, or null for an unknown level. */
    fun visibility(basePermission: String?): PlaylistVisibility? = when (basePermission) {
        "VIEWER" -> PlaylistVisibility.PUBLIC
        "BLOCKED" -> PlaylistVisibility.PRIVATE
        "CONTRIBUTOR" -> PlaylistVisibility.COLLABORATIVE
        else -> null
    }

    /**
     * Whether the Library menu offers "Make public" or "Make private": only to the owner, once the
     * playlist's visibility is known, and not for collaborative playlists.
     */
    fun offersVisibilityChange(role: PlaylistRole?, visibility: PlaylistVisibility?): Boolean =
        role == PlaylistRole.OWNER && (visibility == PlaylistVisibility.PUBLIC || visibility == PlaylistVisibility.PRIVATE)

    /**
     * True when the songs the Edit page listed ([shown], song ids in order) are the songs read
     * with their item ids ([read]), so each listed row can take the item id at its place. A song
     * without an id (a local file or an unavailable item) has an empty id on both sides.
     */
    fun sameOrder(shown: List<String>, read: List<String>): Boolean = shown == read

    /**
     * The rows of [rows] in the order [wanted] gives by song id ([id] reads a row's id). Each id
     * in [wanted] takes the next unused row with that id, so a song listed twice keeps both of
     * its rows; rows that [wanted] no longer lists are left out, and ids without a row are
     * skipped. A list that holds only the first part of a playlist keeps only its own rows.
     */
    fun <T> applyOrder(rows: List<T>, wanted: List<String>, id: (T) -> String): List<T> {
        val byId = HashMap<String, ArrayDeque<T>>()
        for (row in rows) byId.getOrPut(id(row)) { ArrayDeque() }.addLast(row)
        val result = ArrayList<T>(rows.size)
        for (want in wanted) byId[want]?.removeFirstOrNull()?.let(result::add)
        return result
    }

    /** [rows] without the last row whose song id ([id]) is [songId]; [rows] itself when there is none. */
    fun <T> withoutLast(rows: List<T>, songId: String, id: (T) -> String): List<T> {
        val index = rows.indexOfLast { id(it) == songId }
        if (index < 0) return rows
        return ArrayList(rows).apply { removeAt(index) }
    }

    /**
     * [rows] with the rows [picked] marks moved together to the top ([toTop]) or the bottom, in
     * the order they had; the other rows keep their order.
     */
    fun <T> moveGroup(rows: List<T>, toTop: Boolean, picked: (T) -> Boolean): List<T> {
        val (chosen, rest) = rows.partition(picked)
        return if (toTop) chosen + rest else rest + chosen
    }

    /**
     * Undoes a change shown before it was saved: the rows of [before] come back in their former
     * order, keeping those [current] still holds and those [touched] marks as changed, and rows
     * that [current] gained meanwhile (from a reload) follow at the end.
     */
    fun <T> restore(current: List<T>, before: List<T>, touched: (T) -> Boolean): List<T> {
        val now = current.toHashSet()
        val earlier = before.toHashSet()
        return before.filter { touched(it) || it in now } + current.filter { it !in earlier }
    }

    /**
     * Whether a change to [wantPublic] took effect, from the base permission read back afterwards
     * ([readBack]). An answer without a permission is taken as applied, since the request itself
     * succeeded.
     */
    fun visibilityApplied(wantPublic: Boolean, readBack: String?): Boolean = when (visibility(readBack)) {
        null -> true
        PlaylistVisibility.PUBLIC -> wantPublic
        PlaylistVisibility.PRIVATE -> !wantPublic
        PlaylistVisibility.COLLABORATIVE -> false
    }

    /**
     * The listener's role from the playlist's reported capabilities. The owner check by user id is
     * kept as a fallback for answers that carry no capabilities.
     */
    fun role(ownerId: String?, myId: String?, canEditItems: Boolean, canEditMetadata: Boolean): PlaylistRole = when {
        canEditMetadata -> PlaylistRole.OWNER
        !ownerId.isNullOrBlank() && !myId.isNullOrBlank() && ownerId == myId -> PlaylistRole.OWNER
        canEditItems -> PlaylistRole.CONTRIBUTOR
        else -> PlaylistRole.NONE
    }

    /**
     * The centred square of a [width] by [height] picture, as left, top and side length. A picture
     * that is already square is used whole.
     */
    fun centreSquare(width: Int, height: Int): Triple<Int, Int, Int> {
        val side = minOf(width, height).coerceAtLeast(0)
        return Triple((width - side) / 2, (height - side) / 2, side)
    }

    /**
     * The sample size to decode a picture of [width] by [height] so its shorter side stays at or
     * above [target]: the largest power of two that keeps it there.
     */
    fun sampleSize(width: Int, height: Int, target: Int = COVER_SIZE): Int {
        var sample = 1
        val shorter = minOf(width, height)
        while (shorter / (sample * 2) >= target) sample *= 2
        return sample
    }

    /**
     * Seed songs for suggestions: up to [count] ids from [trackIds]. The first round spreads them
     * evenly from start to end, so a long playlist is represented by more than its first songs;
     * each later [round] picks a different mix. Blank ids and repeats are skipped.
     */
    fun seeds(trackIds: List<String>, count: Int = SEED_COUNT, round: Int = 0): List<String> {
        val ids = trackIds.filter { it.isNotBlank() }.distinct()
        if (count <= 0) return emptyList()
        if (round > 0) return ids.shuffled(java.util.Random(round.toLong())).take(count)
        if (ids.size <= count) return ids
        if (count == 1) return ids.take(1)
        val step = (ids.size - 1).toDouble() / (count - 1)
        return (0 until count).map { ids[Math.round(it * step).toInt()] }.distinct()
    }

    /**
     * Interleaves suggestion lists (one per seed) so each seed contributes in turn, drops songs that
     * are already in the playlist ([exclude]) or repeated, and keeps at most [limit].
     */
    fun mergeSuggestions(
        lists: List<List<AddCandidate>>,
        exclude: Set<String>,
        limit: Int = SUGGESTION_LIMIT,
    ): List<AddCandidate> {
        val out = ArrayList<AddCandidate>()
        val seen = HashSet<String>(exclude)
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (round in 0 until longest) {
            for (list in lists) {
                val item = list.getOrNull(round) ?: continue
                if (item.id.isBlank() || !seen.add(item.id)) continue
                out += item
                if (out.size >= limit) return out
            }
        }
        return out
    }

    /**
     * Who added each row, keyed as [PlaylistEdit.listedId] names it: by track id, or by the whole
     * address of an episode or a local file. Only returned when at least two different people
     * added songs, since a name repeated on every row of a one-person playlist tells nothing.
     * [entries] pairs an item address (such as `spotify:track:<id>`) with its adder; the first
     * entry for an item wins.
     */
    fun addersByItem(entries: List<Pair<String, AddedBy>>): Map<String, AddedBy> {
        if (entries.map { it.second.userUri.ifBlank { it.second.name } }.distinct().size < 2) return emptyMap()
        val out = LinkedHashMap<String, AddedBy>()
        for ((uri, adder) in entries) {
            val id = uri.removePrefix("spotify:track:")
            if (id.isNotBlank() && id !in out) out[id] = adder
        }
        return out
    }

    /** The text sent with an invitation link. */
    fun inviteText(playlistName: String, link: String): String =
        if (playlistName.isBlank()) link else "“${playlistName.trim()}”\n$link"

    /** Prefix of an album picture id in the catalog's image addresses, before the size code. */
    private const val ALBUM_IMAGE = "ab67616d"

    /** Size code of the 640 pixel album picture, used when a single album picture is the cover. */
    private const val ALBUM_IMAGE_640 = "0000b273"

    /** Size code of the 300 pixel album picture, which each quarter of a four-picture cover uses. */
    private const val ALBUM_IMAGE_300 = "00001e02"

    /** Album picture ids in image addresses: the album prefix, an 8-digit size code and 24 hex digits. */
    private val ALBUM_IMAGE_ID = Regex("ab67616d[0-9a-f]{8}([0-9a-f]{24})")

    /** How many leading songs are searched for the four different pictures of a cover. */
    private const val COVER_SCAN = 200

    /**
     * The 24 hex digits that identify the album picture in [coverUri] whatever its size, or null
     * when the address is not an album picture of the catalog.
     */
    fun albumImageKey(coverUri: String): String? = ALBUM_IMAGE_ID.find(coverUri)?.groupValues?.get(1)

    /**
     * True when [cover], a playlist's picture address, is the picture the service makes from the
     * playlist's songs rather than one the owner uploaded: the four-picture cover, a single album
     * picture, or no picture yet.
     */
    fun isAutomaticCover(cover: String): Boolean =
        cover.isBlank() || cover.startsWith(MOSAIC_PREFIX) || "mosaic.scdn.co/" in cover || albumImageKey(cover) != null

    /**
     * Prefix of a four-picture cover drawn by the app: the four album picture addresses follow,
     * separated by `|`, in the order they fill the cover (first row left to right, then the second
     * row). The catalog's image service orders the four pictures by their ids, so the app draws
     * the cover itself to keep the playlist order, as the official app does
     * (see `ui.components.MosaicArtwork`).
     */
    const val MOSAIC_PREFIX = "spotishit-mosaic:"

    /**
     * The address the catalog's image service gives for [cover]: for a cover the app draws
     * ([MOSAIC_PREFIX]) the service's own four-picture address with the same pictures (which the
     * service orders by id), for use where only plain picture addresses are understood, such as
     * Library rows and home screen widgets; any other address unchanged.
     */
    fun serviceCover(cover: String): String {
        val parts = mosaicParts(cover) ?: return cover
        val keys = parts.mapNotNull { albumImageKey(it) }
        if (keys.size < 4) return parts.firstOrNull().orEmpty()
        return "https://mosaic.scdn.co/640/" + keys.joinToString("") { ALBUM_IMAGE + ALBUM_IMAGE_640 + it }
    }

    /** The album picture addresses of a cover made with [MOSAIC_PREFIX], or null for any other address. */
    fun mosaicParts(cover: String): List<String>? =
        if (cover.startsWith(MOSAIC_PREFIX)) cover.removePrefix(MOSAIC_PREFIX).split('|').filter { it.isNotBlank() } else null

    /**
     * The picture a playlist shows for songs whose album pictures are [covers], in playlist order,
     * when its current picture [cover] is automatic (see [isAutomaticCover]); null when it keeps
     * [cover] (an uploaded picture, or no song with an album picture). As in the official app, the
     * first four different album pictures make a two by two cover (first row left to right, then
     * the second row); with fewer than four the first song's album picture is used alone. The
     * four-picture cover is returned as a [MOSAIC_PREFIX] address, which the app draws itself.
     */
    fun followingCover(cover: String, covers: List<String>): String? {
        if (!isAutomaticCover(cover)) return null
        val keys = LinkedHashSet<String>()
        for (uri in covers.asSequence().take(COVER_SCAN)) {
            val key = albumImageKey(uri) ?: continue
            keys += key
            if (keys.size == 4) break
        }
        if (keys.isEmpty()) return null
        if (keys.size >= 4) {
            // The drawn cover is used even when the service's cover holds the same pictures, so
            // the page keeps one picture address while the playlist is read again.
            val drawn = MOSAIC_PREFIX + keys.joinToString("|") { "https://i.scdn.co/image/$ALBUM_IMAGE$ALBUM_IMAGE_300$it" }
            return if (drawn == cover) null else drawn
        }
        val single = "https://i.scdn.co/image/$ALBUM_IMAGE$ALBUM_IMAGE_640${keys.first()}"
        return if (sameCover(single, cover)) null else single
    }

    /**
     * True when two automatic cover addresses show the same pictures in the same places, whatever
     * picture size each address asks for.
     */
    private fun sameCover(a: String, b: String): Boolean {
        val left = ALBUM_IMAGE_ID.findAll(a).map { it.groupValues[1] }.toList()
        val right = ALBUM_IMAGE_ID.findAll(b).map { it.groupValues[1] }.toList()
        return left.isNotEmpty() && left == right
    }

    /**
     * Songs of [pool] whose title or artists contain every word of [query], ignoring case and
     * accents, in the order of [pool], each once and at most [limit]. Used to list matches from
     * the lists already on the device while the catalog search is still answering.
     */
    fun localMatches(query: String, pool: List<AddCandidate>, limit: Int = 20): List<AddCandidate> {
        val words = FindText.fold(query).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<AddCandidate>()
        for (song in pool) {
            if (song.id.isBlank() || song.id in seen) continue
            val text = FindText.fold(song.title + " " + song.artists)
            if (words.all { it in text } && seen.add(song.id)) {
                out += song
                if (out.size >= limit) break
            }
        }
        return out
    }
}

/**
 * The undo and redo history of the Edit playlist page: each change keeps the list as it was
 * before it, so undo returns to it and redo goes forward again. A new change after an undo drops
 * the changes that could have been redone, as in the official app's editor.
 */
class EditHistory<T> {
    private val undoStack = ArrayList<T>()
    private val redoStack = ArrayList<T>()

    /** True when a change can be undone. */
    val canUndo: Boolean get() = undoStack.isNotEmpty()

    /** True when an undone change can be made again. */
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** Records that the list was [before] until a change was made. */
    fun record(before: T) {
        undoStack += before
        redoStack.clear()
    }

    /** The list before the last change, given the list [now]; null when nothing can be undone. */
    fun undo(now: T): T? {
        val previous = undoStack.removeLastOrNull() ?: return null
        redoStack += now
        return previous
    }

    /** The list after the last undone change, given the list [now]; null when nothing can be redone. */
    fun redo(now: T): T? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack += now
        return next
    }

    /** Forgets every change, as when the list is read again from the playlist service. */
    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
