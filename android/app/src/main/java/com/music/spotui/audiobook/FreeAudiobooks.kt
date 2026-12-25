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
package com.music.spotui.audiobook

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.stream.Lang
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A book as the audiobook page and the Home rows show it. [id] is the catalog's audiobook id, or
 * `lv:<recording id>` for a LibriVox recording that has no catalog entry.
 */
data class BookRef(val id: String, val title: String, val author: String, val cover: String) {
    /** The LibriVox recording id when [id] names one directly, else null. */
    val recordingId: String? get() = id.takeIf { it.startsWith(LV) }?.removePrefix(LV)

    companion object {
        /** The id prefix of a book known only from LibriVox. */
        const val LV = "lv:"
    }
}

/**
 * Free audiobooks: catalog audiobooks matched to public-domain recordings from LibriVox.
 *
 * The audiobook catalog plays books only for accounts with audiobook access. Books whose
 * copyright has expired have free recordings made by LibriVox volunteers and hosted by the
 * Internet Archive. This object finds the recording of a catalog book ([match], see
 * [AudiobookMatch]), keeps the recordings on the device, turns their chapters into queue entries
 * (`audiobook:<recording>/<chapter>`, played by the player like a podcast episode, with the
 * position saved by [PodcastProgress]), keeps the books in progress for Continue listening, and
 * builds the free rows of the Audiobooks home filter. Books still under copyright have no free
 * recording and are reported as such; nothing else is searched for them.
 */
object FreeAudiobooks {
    private const val TAG = "SpotishitAudiobooks"
    /** The queue entry prefix of a free audiobook chapter. */
    const val PREFIX = "audiobook:"
    private const val PREFS = "spotishit_audiobooks"
    private const val DIR = "audiobooks"
    private const val MATCH_TTL_MS = 30L * 24 * 3_600_000L
    private const val MISS_TTL_MS = 3L * 24 * 3_600_000L
    private const val BOOK_TTL_MS = 30L * 24 * 3_600_000L
    private const val CLASSICS_TTL_MS = 7L * 24 * 3_600_000L
    private const val SHELF_LIMIT = 20
    /** The format of the stored rows and recordings; a change makes them be read again. */
    private const val FORMAT = 1

    /**
     * Version of the stored free rows; 2 prefers publisher editions to repeat uploads, 3 reads
     * recording covers from the catalog's ZIP address.
     */
    private const val CLASSICS_FORMAT = 3

    /**
     * Version of the stored matches; 2 compares first names as well as surnames and ignores
     * names in a second script, so books marked as not free by version 1 are looked up again.
     */
    private const val MATCH_FORMAT = 2

    /** The result of looking for a free recording of a book. */
    sealed class Match {
        /** [book] is the recording to play; [others] are further recordings of the same book. */
        data class Free(val book: LibriVoxBook, val others: List<LibriVoxBook>) : Match()

        /** The book has no free recording (it is most likely still under copyright). */
        object NotFree : Match()

        /** The recording catalog could not be reached. */
        object Unavailable : Match()
    }

    /** One book in progress, for Continue listening. */
    data class ShelfEntry(val ref: BookRef, val recordingId: String, val chapter: Int, val updatedAt: Long)

    private val books = ConcurrentHashMap<String, LibriVoxBook>()
    private val _revision = MutableStateFlow(0)

    /** Increases whenever the shelf or a match changes, so screens can redraw. */
    val revision: StateFlow<Int> = _revision

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun dir(context: Context): File = File(context.applicationContext.noBackupFilesDir, DIR).apply { mkdirs() }

    // ── Queue entries ────────────────────────────────────────────────────

    /** Whether [query] names a free audiobook chapter. */
    @JvmStatic
    fun isChapter(query: String?): Boolean = query?.startsWith(PREFIX) == true

    /** The queue entry address of chapter [number] of recording [recordingId]. */
    fun chapterQuery(recordingId: String, number: Int): String = "$PREFIX$recordingId/$number"

    /** The recording id and chapter number of [query], or null when it is not a chapter. */
    fun parse(query: String?): Pair<String, Int>? {
        if (!isChapter(query)) return null
        val body = query!!.removePrefix(PREFIX).substringBefore('?')
        val id = body.substringBefore('/').takeIf { it.isNotBlank() } ?: return null
        val number = body.substringAfter('/', "").toIntOrNull() ?: return null
        return id to number
    }

    /** The recording part of [query] (`audiobook:<recording>`), used to keep one speed per book. */
    @JvmStatic
    fun bookKey(query: String?): String? = parse(query)?.let { PREFIX + it.first }

    /** The queue entries for every chapter of [book], titled for [ref]. */
    fun songs(book: LibriVoxBook, ref: BookRef): List<SongsModel> = book.chapters.map { chapter ->
        val query = chapterQuery(book.id, chapter.number)
        SongsModel(
            id = query.hashCode() and 0x7fffffff,
            title = chapter.title.ifBlank { Lang.format("Chapter {}", chapter.number) },
            album = ref.title,
            singer = ref.author.ifBlank { book.authorLine },
            coverUri = ref.cover.ifBlank { book.cover },
            url = query,
            durationMs = chapter.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /** The MP3 address of the chapter named by [query], or null when it cannot be found. */
    suspend fun chapterUrl(context: Context, query: String): String? {
        val (id, number) = parse(query) ?: return null
        val book = book(context, id) ?: return null
        return book.chapters.firstOrNull { it.number == number }?.url
    }

    // ── Matching ─────────────────────────────────────────────────────────

    /**
     * Finds the free recording of [ref]. [authors] are the catalog's author names (the page has
     * them after reading the book's details; [BookRef.author] is used when empty). A recording
     * picked by the listener ([choose]) wins over the automatic match. Matches are kept for 30
     * days and books without a recording for 3 days.
     */
    suspend fun match(context: Context, ref: BookRef, authors: List<String> = emptyList()): Match = withContext(Dispatchers.IO) {
        ref.recordingId?.let { direct ->
            return@withContext try {
                book(context, direct, strict = true)?.let { Match.Free(it, emptyList()) } ?: Match.NotFree
            } catch (_: LibriVox.Unavailable) {
                Match.Unavailable
            }
        }
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val picked = p.getString("pick:${ref.id}", null)
        val saved = p.getString("m:${ref.id}", null)?.split('|')
        val savedId = saved?.getOrNull(0).orEmpty()
        val savedAt = saved?.getOrNull(1)?.toLongOrNull() ?: 0L
        val fresh = saved != null && saved.getOrNull(2) == MATCH_FORMAT.toString() &&
            now - savedAt in 0 until (if (savedId.isBlank()) MISS_TTL_MS else MATCH_TTL_MS)
        try {
            val known = picked ?: savedId.takeIf { fresh && it.isNotBlank() }
            if (known != null) {
                book(context, known)?.let { return@withContext Match.Free(it, emptyList()) }
            } else if (fresh) {
                return@withContext Match.NotFree
            }
            val names = authors.ifEmpty { listOf(ref.author).filter { it.isNotBlank() } }
            val ranked = search(ref.title, names)
            val best = ranked.firstOrNull()
            val full = best?.let { book(context, it.id, strict = true) }
            p.edit().putString("m:${ref.id}", "${full?.id.orEmpty()}|$now|$MATCH_FORMAT").apply()
            _revision.value = _revision.value + 1
            Log.i(TAG, "match '${ref.title}' -> ${full?.let { "${it.id} '${it.title}' (${ranked.size} recordings)" } ?: "none"}")
            if (full == null) Match.NotFree else Match.Free(full, ranked.drop(1))
        } catch (error: LibriVox.Unavailable) {
            Log.w(TAG, "recording catalog unavailable for '${ref.title}': ${error.message}")
            Match.Unavailable
        }
    }

    /** Every free recording of [ref], best first (for the recording chooser). */
    suspend fun recordings(context: Context, ref: BookRef, authors: List<String>): List<LibriVoxBook> = withContext(Dispatchers.IO) {
        val names = authors.ifEmpty { listOf(ref.author).filter { it.isNotBlank() } }
        runCatching { search(ref.title, names) }.getOrDefault(emptyList())
    }

    /** Keeps [recordingId] as the recording played for [ref]. */
    fun choose(context: Context, ref: BookRef, recordingId: String) {
        prefs(context).edit().putString("pick:${ref.id}", recordingId).apply()
        _revision.value = _revision.value + 1
    }

    /**
     * Whether [id] is known to have a free recording: a recording id, a book matched before or
     * one of the free classics rows.
     */
    fun isKnownFree(context: Context, id: String): Boolean {
        if (id.startsWith(BookRef.LV)) return true
        val p = prefs(context)
        if (p.contains("pick:$id")) return true
        val saved = p.getString("m:$id", null)?.split('|')
        val savedId = saved?.getOrNull(0).orEmpty()
        if (savedId.isNotBlank()) return true
        // A miss from an older matcher is not trusted; the book is looked up again when opened.
        if (saved != null && saved.getOrNull(2) == MATCH_FORMAT.toString()) return false
        return id in classicIds(context)
    }

    private fun search(title: String, authors: List<String>): List<LibriVoxBook> {
        val language = AudiobookMatch.languageName(Lang.tag())
        val byTitle = AudiobookMatch.rank(title, authors, LibriVox.searchTitle(AudiobookMatch.searchPrefix(title)), language)
        if (byTitle.isNotEmpty() || authors.isEmpty()) return byTitle
        // Catalog titles sometimes differ at the start ("The Complete ..."); the author's list is
        // searched as well.
        val surname = authors.first().trim().split(' ').lastOrNull().orEmpty()
        return AudiobookMatch.rank(title, authors, LibriVox.searchAuthor(surname), language)
    }

    /**
     * Recordings of other books by [author], for a book that has no free recording. Empty when
     * the author has none or the catalog could not be reached.
     */
    suspend fun byAuthor(context: Context, author: String, limit: Int = 12): List<BookRef> = withContext(Dispatchers.IO) {
        val surname = author.split(',').first().trim().split(' ').lastOrNull().orEmpty()
        if (surname.length < 2) return@withContext emptyList()
        val language = AudiobookMatch.languageName(Lang.tag())
        val list = runCatching { LibriVox.searchAuthor(surname) }.getOrDefault(emptyList())
            .filter { book ->
                book.totalSeconds > 0 && !AudiobookMatch.isDramatic(book.title) &&
                    (book.language.equals(language, true) || book.language.equals("English", true)) &&
                    AudiobookMatch.recordingAuthorMatches(listOf(author), book.authors) == true
            }
        // One recording per book, the first listed (the original recording).
        list.distinctBy { AudiobookMatch.core(it.title.replace(Regex("""(?i)\(version[^)]*\)"""), "")) }
            .take(limit)
            .map { BookRef(BookRef.LV + it.id, cleanTitle(it.title), it.authorLine, it.cover) }
    }

    /** [title] without LibriVox's recording notes such as "(version 2)". */
    fun cleanTitle(title: String): String =
        title.replace(Regex("""\s*\((?i:version|edition|dramatic)[^)]*\)"""), "").trim().ifBlank { title }

    // ── Recordings ───────────────────────────────────────────────────────

    /**
     * The full recording [id] from memory, the device or the catalog. A stored copy older than 30
     * days is read again; when the catalog cannot be reached the stored copy is used anyway,
     * unless [strict] asks for the catalog's answer, in which case [LibriVox.Unavailable] is
     * thrown.
     */
    suspend fun book(context: Context, id: String, strict: Boolean = false): LibriVoxBook? = withContext(Dispatchers.IO) {
        books[id]?.let { return@withContext it }
        val file = File(dir(context), "book-$id.json")
        val stored = runCatching { if (file.isFile) fromJson(JSONObject(file.readText())) else null }.getOrNull()
        if (stored != null && System.currentTimeMillis() - file.lastModified() in 0 until BOOK_TTL_MS) {
            books[id] = stored
            return@withContext stored
        }
        val fetched = try {
            LibriVox.book(id)
        } catch (error: LibriVox.Unavailable) {
            if (stored != null) {
                books[id] = stored
                return@withContext stored
            }
            if (strict) throw error
            return@withContext null
        }
        if (fetched == null || fetched.chapters.isEmpty()) return@withContext stored
        books[id] = fetched
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(toJson(fetched).toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
        fetched
    }

    private fun toJson(book: LibriVoxBook): JSONObject = JSONObject()
        .put("format", FORMAT)
        .put("id", book.id)
        .put("title", book.title)
        .put("description", book.description)
        .put("language", book.language)
        .put("seconds", book.totalSeconds)
        .put("archive", book.archiveUrl)
        .put("page", book.pageUrl)
        .put("text", book.textUrl)
        .put("authors", JSONArray().apply { book.authors.forEach { put(JSONArray().put(it.first).put(it.surname)) } })
        .put("chapters", JSONArray().apply {
            book.chapters.forEach { c ->
                put(
                    JSONObject().put("n", c.number).put("title", c.title).put("url", c.url).put("ms", c.durationMs)
                        .put("readers", JSONArray(c.readers)),
                )
            }
        })

    private fun fromJson(o: JSONObject): LibriVoxBook? {
        if (o.optInt("format") != FORMAT) return null
        val authors = o.optJSONArray("authors") ?: JSONArray()
        val chapters = o.optJSONArray("chapters") ?: JSONArray()
        return LibriVoxBook(
            id = o.getString("id"),
            title = o.optString("title"),
            authors = (0 until authors.length()).mapNotNull { i ->
                authors.optJSONArray(i)?.let { LibriVoxAuthor(it.optString(0), it.optString(1)) }
            },
            description = o.optString("description"),
            language = o.optString("language"),
            totalSeconds = o.optLong("seconds"),
            archiveUrl = o.optString("archive"),
            pageUrl = o.optString("page"),
            textUrl = o.optString("text"),
            chapters = (0 until chapters.length()).mapNotNull { i ->
                val c = chapters.optJSONObject(i) ?: return@mapNotNull null
                val readers = c.optJSONArray("readers") ?: JSONArray()
                LibriVoxChapter(
                    number = c.optInt("n"),
                    title = c.optString("title"),
                    url = c.optString("url"),
                    durationMs = c.optLong("ms"),
                    readers = (0 until readers.length()).map { readers.optString(it) },
                )
            }.let(LibriVox::uniqueNumbers),
        ).takeIf { it.chapters.isNotEmpty() }
    }

    // ── Progress and Continue listening ──────────────────────────────────

    /** How much of [book] was heard: the fraction from 0 to 1 and the time left in ms. */
    fun progress(context: Context, book: LibriVoxBook): Pair<Float, Long> {
        var total = 0L
        var heard = 0L
        book.chapters.forEach { chapter ->
            val length = chapter.durationMs
            total += length
            val entry = PodcastProgress.entry(context, chapterQuery(book.id, chapter.number))
            heard += when {
                entry == null -> 0L
                entry.played -> length
                length > 0L -> entry.positionMs.coerceIn(0L, length)
                else -> entry.positionMs.coerceAtLeast(0L)
            }
        }
        if (total <= 0L) return 0f to 0L
        return (heard.toFloat() / total).coerceIn(0f, 1f) to (total - heard).coerceAtLeast(0L)
    }

    /**
     * The chapter index where [book] continues: the last chapter played unless it was finished,
     * then the next unfinished one; the first chapter when nothing was heard.
     */
    fun resumeIndex(context: Context, book: LibriVoxBook): Int {
        val chapters = book.chapters
        if (chapters.isEmpty()) return 0
        val last = shelf(context).firstOrNull { it.recordingId == book.id }?.chapter
        val lastIndex = chapters.indexOfFirst { it.number == last }
        fun played(i: Int) = PodcastProgress.entry(context, chapterQuery(book.id, chapters[i].number))?.played == true
        if (lastIndex >= 0) {
            if (!played(lastIndex)) return lastIndex
            for (i in lastIndex + 1 until chapters.size) if (!played(i)) return i
        }
        return chapters.indices.firstOrNull { !played(it) } ?: 0
    }

    /** Whether any chapter of [book] has been started or finished. */
    fun started(context: Context, book: LibriVoxBook): Boolean = book.chapters.any { chapter ->
        PodcastProgress.entry(context, chapterQuery(book.id, chapter.number))?.let { it.played || it.positionMs > 0 } == true
    }

    /** Remembers that [ref] plays from recording [book], so a chapter that starts can update the shelf. */
    fun link(context: Context, ref: BookRef, book: LibriVoxBook) {
        prefs(context).edit().putString("ref:${book.id}", refJson(ref).toString()).apply()
    }

    /** The book that the chapter named by [query] belongs to, or null when it is not known. */
    fun refFor(context: Context, query: String?): BookRef? {
        val id = parse(query)?.first ?: return null
        return prefs(context).getString("ref:$id", null)?.let { runCatching { refFrom(JSONObject(it)) }.getOrNull() }
            ?: books[id]?.let { BookRef(BookRef.LV + id, cleanTitle(it.title), it.authorLine, it.cover) }
    }

    /** Records that the chapter named by [query] started playing. */
    @JvmStatic
    fun notePlayed(context: Context, query: String) {
        val (id, number) = parse(query) ?: return
        val p = prefs(context)
        val ref = refFor(context, query) ?: return
        val entries = shelf(context).filterNot { it.recordingId == id || it.ref.id == ref.id }
        val updated = listOf(ShelfEntry(ref, id, number, System.currentTimeMillis())) + entries
        writeShelf(p, updated.take(SHELF_LIMIT))
    }

    /** The books in progress, most recently played first. */
    fun shelf(context: Context): List<ShelfEntry> {
        val raw = prefs(context).getString("shelf", null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val ref = runCatching { refFrom(o.getJSONObject("ref")) }.getOrNull() ?: return@mapNotNull null
            ShelfEntry(ref, o.optString("recording"), o.optInt("chapter"), o.optLong("at"))
        }
    }

    private fun writeShelf(p: SharedPreferences, entries: List<ShelfEntry>) {
        val array = JSONArray()
        entries.forEach { e ->
            array.put(JSONObject().put("ref", refJson(e.ref)).put("recording", e.recordingId).put("chapter", e.chapter).put("at", e.updatedAt))
        }
        p.edit().putString("shelf", array.toString()).apply()
        _revision.value = _revision.value + 1
    }

    /**
     * How far the book of [entry] was heard, from 0 to 1, using the stored recording. Null when
     * the recording is not on the device.
     */
    fun shelfProgress(context: Context, entry: ShelfEntry): Float? {
        val book = books[entry.recordingId] ?: runCatching {
            File(dir(context), "book-${entry.recordingId}.json").takeIf { it.isFile }?.let { fromJson(JSONObject(it.readText())) }
        }.getOrNull()?.also { books[entry.recordingId] = it } ?: return null
        return progress(context, book).first
    }

    private fun refJson(ref: BookRef): JSONObject =
        JSONObject().put("id", ref.id).put("title", ref.title).put("author", ref.author).put("cover", ref.cover)

    private fun refFrom(o: JSONObject): BookRef =
        BookRef(o.getString("id"), o.optString("title"), o.optString("author"), o.optString("cover"))

    // ── Free classics for the Audiobooks home filter ─────────────────────

    /** A curated title for the free rows: the book's title and its author's name. */
    internal data class Classic(val title: String, val author: String)

    /**
     * The free rows: well-known public-domain books that LibriVox has recorded (each title was
     * checked against the LibriVox catalog). Each is shown with its catalog entry when the
     * catalog has one, else with the recording's own details.
     */
    internal val classics: List<Pair<String, List<Classic>>> = listOf(
        "Free classics" to listOf(
            Classic("Pride and Prejudice", "Jane Austen"),
            Classic("Great Expectations", "Charles Dickens"),
            Classic("Little Women", "Louisa May Alcott"),
            Classic("Frankenstein", "Mary Shelley"),
            Classic("The Picture of Dorian Gray", "Oscar Wilde"),
            Classic("Moby Dick", "Herman Melville"),
            Classic("Emma", "Jane Austen"),
            Classic("The Great Gatsby", "F. Scott Fitzgerald"),
        ),
        "Free mysteries and adventures" to listOf(
            Classic("The Adventures of Sherlock Holmes", "Arthur Conan Doyle"),
            Classic("The Hound of the Baskervilles", "Arthur Conan Doyle"),
            Classic("Treasure Island", "Robert Louis Stevenson"),
            Classic("The Count of Monte Cristo", "Alexandre Dumas"),
            Classic("Around the World in Eighty Days", "Jules Verne"),
            Classic("Dracula", "Bram Stoker"),
            Classic("The Moonstone", "Wilkie Collins"),
            Classic("The Call of the Wild", "Jack London"),
        ),
        "Free sci-fi and fantasy" to listOf(
            Classic("The Time Machine", "H. G. Wells"),
            Classic("The War of the Worlds", "H. G. Wells"),
            Classic("Alice's Adventures in Wonderland", "Lewis Carroll"),
            Classic("The Wonderful Wizard of Oz", "L. Frank Baum"),
            Classic("Twenty Thousand Leagues Under the Sea", "Jules Verne"),
            Classic("Peter Pan", "J. M. Barrie"),
            Classic("Strange Case of Dr Jekyll and Mr Hyde", "Robert Louis Stevenson"),
            Classic("A Princess of Mars", "Edgar Rice Burroughs"),
        ),
    )

    @Volatile
    private var classicIdCache: Set<String>? = null

    private fun classicIds(context: Context): Set<String> =
        classicIdCache ?: storedClassics(context)?.second.orEmpty().flatMap { it.second }.mapTo(HashSet()) { it.id }
            .also { classicIdCache = it }

    /** The stored free rows and when they were built, or null when none are stored. */
    private fun storedClassics(context: Context): Pair<Long, List<Pair<String, List<BookRef>>>>? {
        val raw = prefs(context).getString("classics", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            if (o.optInt("format") != CLASSICS_FORMAT) return null
            val rows = o.getJSONArray("rows")
            o.getLong("at") to (0 until rows.length()).map { i ->
                val row = rows.getJSONObject(i)
                val items = row.getJSONArray("items")
                row.getString("title") to (0 until items.length()).map { refFrom(items.getJSONObject(it)) }
            }
        }.getOrNull()
    }

    /** The stored free rows, at once, or null when none are stored yet. */
    fun cachedClassics(context: Context): List<Pair<String, List<BookRef>>>? = storedClassics(context)?.second

    /**
     * The free rows for the Audiobooks home filter. Stored rows are used for a week; building
     * them asks the catalog for each title (four at a time), and the recording catalog for a
     * title the catalog does not have.
     */
    suspend fun classicRows(context: Context): List<Pair<String, List<BookRef>>> = withContext(Dispatchers.IO) {
        val stored = storedClassics(context)
        if (stored != null && System.currentTimeMillis() - stored.first in 0 until CLASSICS_TTL_MS) return@withContext stored.second
        val app = context.applicationContext
        val catalog = SpotifyTokenProvider.ensurePublicCatalogToken(app)
        val gate = Semaphore(4)
        val rows = coroutineScope {
            classics.map { (title, list) ->
                title to list.map { classic -> async { gate.withPermit { resolveClassic(classic, catalog) } } }
            }.map { (title, jobs) -> title to jobs.awaitAll().filterNotNull() }
        }.filter { it.second.isNotEmpty() }
        val complete = rows.sumOf { it.second.size } >= classics.sumOf { it.second.size } / 2
        if (complete) {
            val json = JSONObject().put("format", CLASSICS_FORMAT).put("at", System.currentTimeMillis()).put(
                "rows",
                JSONArray().apply {
                    rows.forEach { (title, items) ->
                        put(JSONObject().put("title", title).put("items", JSONArray().apply { items.forEach { put(refJson(it)) } }))
                    }
                },
            )
            prefs(app).edit().putString("classics", json.toString()).apply()
            classicIdCache = null
        }
        rows.ifEmpty { stored?.second.orEmpty() }
    }

    private suspend fun resolveClassic(classic: Classic, catalog: Boolean): BookRef? {
        if (catalog) {
            // Among the editions that match, the publisher's own edition is preferred to repeat
            // uploads of the same text; equal editions keep the catalog's order.
            val hit = Spotify.searchShows("${classic.title} ${classic.author}", audiobooks = true, limit = 8)
                .onFailure { Log.w(TAG, "catalog search failed for ${classic.title}: ${it.message}") }
                .getOrNull().orEmpty()
                .withIndex()
                .filter { (_, show) ->
                    AudiobookMatch.titleScore(show.name, classic.title) >= 0.8 &&
                        AudiobookMatch.authorMatches(listOf(show.publisher), listOf(classic.author.split(' ').last())) != false
                }
                .maxWithOrNull(compareBy<IndexedValue<com.metrolist.spotify.models.SpotifyHomeFeedItem.Show>> {
                    AudiobookMatch.editionScore(it.value.name, classic.title)
                }.thenByDescending { it.index })
                ?.value
            if (hit != null) return BookRef(hit.id, cleanTitle(hit.name), hit.publisher.ifBlank { classic.author }, hit.imageUrl.orEmpty())
        }
        val language = AudiobookMatch.languageName(Lang.tag())
        val recording = runCatching {
            AudiobookMatch.rank(classic.title, listOf(classic.author), LibriVox.searchTitle(AudiobookMatch.searchPrefix(classic.title)), language)
        }.getOrNull()?.firstOrNull() ?: return null
        return BookRef(BookRef.LV + recording.id, cleanTitle(recording.title), recording.authorLine, recording.cover)
    }
}
