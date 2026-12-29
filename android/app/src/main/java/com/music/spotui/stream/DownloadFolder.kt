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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addDownload
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.getIndexedDownloadEntries
import com.music.spotui.data.preferences.indexedDownload
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.drive.DriveSongs
import com.music.spotui.library.ServerLibrary
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The folder the listener chose for downloads, for example on an SD card.
 *
 * Without a choice downloads go to the phone's Music folder ([MusicFolder]) and nothing here is used.
 * A song in a chosen folder is named in the download list by its document address, so it plays from
 * there. While the card is out, or after the permission was taken back, its songs count as not saved;
 * they stay in the download list and are there again as soon as the folder can be read.
 *
 * Songs of the sources that Google Drive takes none of ([takes]) are not saved here; they stay where the
 * app keeps them.
 */
object DownloadFolder {
    private const val TAG = "SpotishitDownloads"
    private const val PREFS = "spotishit_music_folder"
    private const val TREE = "tree"
    private const val STORAGE = "com.android.externalstorage.documents"

    /** The end of the name of a file that is still being written. */
    private const val UNFINISHED = ".part"
    private const val UNFINISHED_TYPE = "application/octet-stream"

    /** The storage reports a new card a moment before its files can be listed. */
    private const val CARD_READY_MS = 1_500L

    /** How many songs are held as files of the phone for a TV or a speaker that plays them. */
    private const val FILES_KEPT = 2

    /** The ending of the names that [MusicFolder.filename] gives. */
    private val OWN_NAME = Regex(""".+ \[([A-Za-z0-9_-]+)]( \(\d+\))?\.(flac|mp3|m4a|mp4|aac|ogg|opus|wav)""", RegexOption.IGNORE_CASE)

    /** A saved song: the name, length and time of its file. */
    class Saved(val name: String, val bytes: Long, val modified: Long)

    /** The songs in the chosen folders by address, or null before they were listed. */
    @Volatile
    private var listed: Map<String, Saved>? = null

    /** The folders that could not be read when they were listed. */
    @Volatile
    private var missing: Set<Uri> = emptySet()

    /** Counts the changes made here, so that a list read meanwhile is read again. */
    private val changes = AtomicInteger()

    /** The files being written now. */
    private val writing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Whether a song is being written; a list read meanwhile can show its file before [writing] has it. */
    @Volatile
    private var storing = false

    private val listing = Any()
    private val saving = Any()
    private val filing = Any()
    private var watching = false
    private val main = Handler(Looper.getMainLooper())

    /** Whether the listener was told that the folder cannot be used; said once until it works again. */
    @Volatile
    private var told = false

    // ---- The choice --------------------------------------------------------------------------

    /** Whether [path] is the address of a song in a chosen folder instead of a file of the phone. */
    @JvmStatic
    fun isDocument(path: String?): Boolean = path != null && path.startsWith("content://") && "/tree/" in path

    /** The chosen folder, or null while downloads go to the phone. */
    @JvmStatic
    fun chosen(context: Context): Uri? = prefs(context).getString(TREE, null)?.let(Uri::parse)

    /**
     * Takes the folder [tree] that the listener picked, if files can be made in it, and returns whether
     * it is used from now on. Call off the main thread.
     */
    @JvmStatic
    fun take(context: Context, tree: Uri): Boolean {
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val usable = runCatching {
            context.contentResolver.takePersistableUriPermission(tree, PERMISSION)
            context.contentResolver.query(folder, arrayOf(Document.COLUMN_FLAGS), null, null)
                ?.use { it.moveToFirst() && it.getInt(0) and Document.FLAG_DIR_SUPPORTS_CREATE != 0 } == true
        }.onFailure { Log.w(TAG, "chosen folder refused: $it") }.getOrDefault(false)
        if (usable) choose(context, tree)
        else runCatching { context.contentResolver.releasePersistableUriPermission(tree, PERMISSION) }
        return usable
    }

    /** Saves downloads in [tree] from now on, or on the phone when it is null. Songs saved before stay where they are. */
    fun choose(context: Context, tree: Uri?) {
        val previous = chosen(context)
        prefs(context).edit().apply { if (tree == null) remove(TREE) else putString(TREE, tree.toString()) }.commit()
        told = false
        if (previous != null && previous != tree && previous !in used(context)) {
            runCatching { context.contentResolver.releasePersistableUriPermission(previous, PERMISSION) }
        }
        refresh(context)
    }

    /** Reading and writing, which the listener allows with the choice of a folder. */
    private const val PERMISSION: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /** The name of the chosen folder, such as "SD card/Music", or null while downloads go to the phone. */
    @JvmStatic
    fun name(context: Context): String? {
        val tree = chosen(context) ?: return null
        val id = DocumentsContract.getTreeDocumentId(tree)
        val folder = id.substringAfter(':')
        if (tree.authority != STORAGE) return folder.substringAfterLast('/')
        val volume = id.substringBefore(':')
        if (volume == "primary") return folder.ifEmpty { "/" }
        val card = context.getSystemService(StorageManager::class.java)?.storageVolumes
            ?.firstOrNull { it.uuid.equals(volume, ignoreCase = true) }?.getDescription(context)
        return listOf(card ?: Lang.t("SD card"), folder).filter { it.isNotEmpty() }.joinToString("/")
    }

    /** Whether the chosen folder could not be read, because the card is out or the permission was taken back. */
    @JvmStatic
    fun unavailable(context: Context): Boolean = chosen(context) in missing

    /**
     * The local ids of the songs in the chosen folder while it cannot be read, for example because the
     * card is out. They are not there now and need not be downloaded again. Call off the main thread.
     */
    fun outOfReach(context: Context): Set<Int> {
        songs(context)
        val tree = chosen(context)?.takeIf { it in missing } ?: return emptySet()
        return getIndexedDownloadEntries(context)
            .mapNotNullTo(HashSet()) { (song, path) -> song.id.takeIf { isDocument(path) && treeOf(path) == tree } }
    }

    /**
     * Whether a download of [song] from [providerId] goes to the chosen folder: it comes from a source
     * that Drive takes ([DriveSongs.takes]), or from the listener's own server.
     */
    fun takes(context: Context, song: SongsModel, providerId: String?): Boolean =
        chosen(context) != null && (providerId != null && DriveSongs.takes(providerId) || ServerLibrary.isServer(song.url))

    // ---- What is there -----------------------------------------------------------------------

    /**
     * Whether the song at [path], an address or a file, is there. The main thread does not wait for the
     * list of a folder: until that was read, a song in the download list counts as there.
     */
    @JvmStatic
    fun present(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        if (!isDocument(path)) return File(path).let { it.isFile && it.length() > 0L }
        listed?.let { return path in it }
        if (Looper.myLooper() != Looper.getMainLooper()) return path in refresh(context)
        DownloadRecognition.scheduleRefresh(context)
        return true
    }

    /** The name, length and time of the song at [address], or null when it is not there. */
    @JvmStatic
    fun find(context: Context, address: String): Saved? = songs(context)[address]

    /** Whether the song at [address] opens right now. Looks at the card itself; call off the main thread. */
    @JvmStatic
    fun opens(context: Context, address: String): Boolean {
        val opened = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(address), "r")?.use { it.statSize != 0L } == true
        }.getOrDefault(false)
        if (!opened && listed?.containsKey(address) == true) DownloadRecognition.scheduleRefresh(context)
        return opened
    }

    private fun songs(context: Context): Map<String, Saved> =
        listed ?: if (Looper.myLooper() == Looper.getMainLooper()) emptyMap() else refresh(context)

    /** Lists the songs in the chosen folders again. Call off the main thread. */
    @JvmStatic
    fun refresh(context: Context): Map<String, Saved> = synchronized(listing) {
        val app = context.applicationContext
        val trees = used(app) + listOfNotNull(chosen(app))
        if (trees.isEmpty()) {
            missing = emptySet()
            return emptyMap<String, Saved>().also { listed = it }
        }
        watchCards(app)
        read(app, trees)
    }

    /** Lists [trees], again when a song was saved or removed here meanwhile. */
    private tailrec fun read(app: Context, trees: Set<Uri>): Map<String, Saved> {
        val seen = changes.get()
        val found = HashMap<String, Saved>()
        val gone = HashSet<Uri>()
        for (tree in trees) children(app, tree)?.let(found::putAll) ?: gone.add(tree)
        synchronized(this) {
            if (seen == changes.get()) {
                missing = gone
                listed = found
                return found
            }
        }
        return read(app, trees)
    }

    /** The folders that hold songs of the download list. */
    private fun used(context: Context): Set<Uri> =
        getIndexedDownloadEntries(context).mapNotNullTo(HashSet()) { (_, path) -> if (isDocument(path)) treeOf(path) else null }

    private fun treeOf(address: String): Uri = Uri.parse(address).let {
        DocumentsContract.buildTreeDocumentUri(it.authority, DocumentsContract.getTreeDocumentId(it))
    }

    /** The files in the folder [tree] by address, or null when it cannot be read. */
    private fun children(context: Context, tree: Uri): Map<String, Saved>? = runCatching {
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        resolver.query(folder, columns, null, null)?.use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    val address = DocumentsContract.buildDocumentUriUsingTree(tree, rows.getString(0))
                    val name = rows.getString(1).orEmpty()
                    val bytes = rows.getLong(2)
                    if (address.toString() in writing) continue
                    if (name.endsWith(UNFINISHED) && OWN_NAME.matches(name.removeSuffix(UNFINISHED))) {
                        // What a save left behind that ended with the app's process.
                        if (!storing) runCatching { DocumentsContract.deleteDocument(resolver, address) }
                    } else if (bytes > 0L) {
                        put(address.toString(), Saved(name, bytes, rows.getLong(3)))
                    }
                }
            }
        }
    }.onFailure { Log.w(TAG, "download folder not readable: ${it.javaClass.simpleName}") }.getOrNull()

    /** Looks again whenever a card goes in or out. */
    private fun watchCards(app: Context) {
        if (watching) return
        watching = true
        val events = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val wait = if (intent.action == Intent.ACTION_MEDIA_MOUNTED) CARD_READY_MS else 0L
                main.postDelayed({ DownloadRecognition.scheduleRefresh(app) }, wait)
            }
        }
        ContextCompat.registerReceiver(app, receiver, events, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /**
     * The songs in the chosen folders for [DownloadRecognition]: those of the download list, and those
     * that carry a name the app gave, for example after it was installed again.
     */
    @JvmStatic
    fun candidates(context: Context): List<DownloadRecognitionRules.AudioCandidate> {
        val songs = refresh(context)
        if (songs.isEmpty()) return emptyList()
        val known = getIndexedDownloadEntries(context).associate { (song, path) -> path to song }
        val ids = known.values.mapTo(HashSet()) { it.id.toString() }
        return songs.mapNotNull { (address, saved) ->
            val song = known[address]
            val id = OWN_NAME.matchEntire(saved.name)?.groupValues?.get(1)
            // A song that the download list has elsewhere is not listed twice.
            if (song == null && (id == null || id in ids)) return@mapNotNull null
            val parsed = DownloadRecognitionRules.parseFilename(saved.name)
            DownloadRecognitionRules.AudioCandidate(
                address, "", saved.name, "", song?.url.orEmpty(),
                song?.spotifyTrackId?.ifEmpty { null } ?: parsed.spotifyTrackId, "",
                song?.title ?: parsed.title, song?.singer ?: parsed.artist, song?.album.orEmpty(),
                song?.durationMs?.toLong() ?: 0L, saved.bytes, 0, 0, 0,
                lossless(context, address, saved), false, false, saved.modified, false,
            )
        }
    }

    /** The songs found by name whose file had to be opened to tell its format, by address, length and time. */
    private val opened = ConcurrentHashMap<String, Boolean>()

    /** An MP4 file holds AAC or lossless ALAC, which only its content tells. */
    private fun lossless(context: Context, address: String, saved: Saved): Boolean {
        val named = DownloadSources.formatOfFile(context, saved.name) ?: return false
        if (named.first != "AAC") return named.second
        return opened.getOrPut("$address ${saved.bytes} ${saved.modified}") { DownloadSources.formatOfFile(context, address)?.second == true }
    }

    // ---- Saving ------------------------------------------------------------------------------

    /**
     * Saves [source] as the download of [song] with its tags, cover and the lyrics the phone has, and
     * returns its address. Returns null, with [source] kept, when the folder cannot take it: the card is
     * out or full, or the permission was taken back. [hint] names the format when [source] does not.
     */
    fun save(context: Context, song: SongsModel, source: File, hint: File?): String? {
        val tree = chosen(context) ?: return null
        val prepared = LyricsEmbed.prepare(context, song, source, hint, false)
        try {
            val previous = previous(context, song)
            if (previous != null && !PluginRoutes.isRedownload(song.url) && !betterThan(context, prepared.file, previous)) return previous
            val address = store(context, tree, song, prepared.file, hint) ?: return null
            told = false
            // The copy that this one takes the place of; one in a chosen folder is removed by the download list.
            if (previous != null && !isDocument(previous)) MusicFolder.removeReplaced(context, File(previous))
            source.delete()
            DownloadRecognition.refresh(context)
            LyricsEmbed.later(context, song)
            return address
        } finally {
            if (prepared.file != source) prepared.file.delete()
        }
    }

    private fun previous(context: Context, song: SongsModel): String? =
        (downloadedPathForQuery(context, song.url) ?: DownloadRecognition.recognizedPath(context, song, null, true))
            ?.takeIf { present(context, it) }

    private fun betterThan(context: Context, file: File, saved: String): Boolean {
        val there = DownloadRecognition.candidateAt(context, saved) ?: return true
        return DownloadRecognitionRules.isHigherQuality(DownloadRecognition.inspectFile(context, file), there)
    }

    /** Writes [file] into [tree], puts it into the download list and returns its address, or null. */
    private fun store(context: Context, tree: Uri, song: SongsModel, file: File, hint: File?): String? = synchronized(saving) {
        var made: Uri? = null
        storing = true
        try {
            val name = MusicFolder.filename(song, file, hint)
            made = write(context, tree, name, file)
            list(context, song, made, name, file.length())
            // The name was taken by the song's earlier file, which is gone now.
            val saved = find(context, made.toString())
            if (saved != null && saved.name != name) made = rename(context, song, made, name)
            Log.i(TAG, "saved in the chosen folder name=$name bytes=${file.length()}")
            made.toString()
        } catch (error: Exception) {
            Log.w(TAG, "chosen folder did not take the song: ${error.javaClass.simpleName}")
            if (made != null) remove(context, made.toString())
            null
        } finally {
            storing = false
        }
    }

    /** Puts the song at [address] into the list of the folder and into the download list. */
    private fun list(context: Context, song: SongsModel, address: Uri, wanted: String, bytes: Long) {
        val name = nameOf(context, address) ?: wanted
        songs(context)
        edit { it + (address.toString() to Saved(name, bytes, System.currentTimeMillis())) }
        addDownload(context, song, address.toString())
        if (indexedDownload(context, song.id.toString())?.second != address.toString()) throw IOException("Download index was not saved")
    }

    private fun rename(context: Context, song: SongsModel, address: Uri, name: String): Uri {
        val renamed = runCatching { DocumentsContract.renameDocument(context.contentResolver, address, name) }.getOrNull() ?: return address
        val moved = inTree(address, renamed)
        val saved = find(context, address.toString()) ?: return address
        edit { it - address.toString() + (moved.toString() to Saved(name, saved.bytes, saved.modified)) }
        addDownload(context, song, moved.toString())
        return moved
    }

    /**
     * Writes a copy of [source] named [name] into the folder [tree]. The file carries another ending until
     * its bytes were read back, so one that was cut off never counts as a song.
     */
    private fun write(context: Context, tree: Uri, name: String, source: File): Uri {
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        fun create(type: String, called: String): Uri {
            val made = DocumentsContract.createDocument(resolver, folder, type, called) ?: throw IOException("Folder is not writable")
            return inTree(tree, made).also { writing += it.toString() }
        }
        val part = create(UNFINISHED_TYPE, name + UNFINISHED)
        var made = part
        try {
            fill(context, made, source)
            val named = try {
                DocumentsContract.renameDocument(resolver, part, name)?.let { inTree(tree, it) } ?: part
            } catch (_: UnsupportedOperationException) {
                null
            }
            if (named != null) return named
            // A folder without renaming gets the file under its own name from the start.
            made = create(MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.')) ?: "audio/*", name)
            fill(context, made, source)
            DocumentsContract.deleteDocument(resolver, part)
            return made
        } catch (error: Exception) {
            for (left in setOf(part, made)) runCatching { DocumentsContract.deleteDocument(resolver, left) }
            throw error
        } finally {
            changes.incrementAndGet()
            writing -= setOf(part.toString(), made.toString())
        }
    }

    /** Copies [source] to [address] and compares what arrived. */
    private fun fill(context: Context, address: Uri, source: File) {
        val resolver = context.contentResolver
        val sent = MessageDigest.getInstance("SHA-256")
        (resolver.openFileDescriptor(address, "w") ?: throw IOException("Folder is not writable")).use { target ->
            FileOutputStream(target.fileDescriptor).use { output ->
                FileInputStream(source).use { input -> input.pour { bytes, count -> output.write(bytes, 0, count); sent.update(bytes, 0, count) } }
                output.flush()
                runCatching { target.fileDescriptor.sync() }
            }
        }
        val arrived = MessageDigest.getInstance("SHA-256")
        (resolver.openInputStream(address) ?: throw IOException("Saved song cannot be read")).use { input ->
            input.pour { bytes, count -> arrived.update(bytes, 0, count) }
        }
        if (!sent.digest().contentEquals(arrived.digest())) throw IOException("Saved song does not match")
    }

    private inline fun java.io.InputStream.pour(take: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            take(buffer, count)
        }
    }

    /** [made], which a folder answered, as an address that the permission of the folder [tree] covers. */
    private fun inTree(tree: Uri, made: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getDocumentId(made))

    private fun nameOf(context: Context, address: Uri): String? = runCatching {
        context.contentResolver.query(address, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private inline fun edit(change: (Map<String, Saved>) -> Map<String, Saved>) {
        synchronized(this) {
            changes.incrementAndGet()
            listed = change(listed.orEmpty())
        }
    }

    /** Removes the song at [address] from its folder and returns whether it is gone. */
    @JvmStatic
    fun remove(context: Context, address: String): Boolean {
        val gone = runCatching { DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(address)) }.getOrDefault(false) ||
            !opens(context, address) && treeOf(address) !in missing && refresh(context).let { treeOf(address) !in missing && address !in it }
        if (gone) edit { it - address }
        return gone
    }

    /** Says that a download went to the phone, once until the folder can be used again. */
    fun tellSavedOnPhone() {
        if (told) return
        told = true
        main.post { AppNotice.show(Lang.t("Saved on your phone instead"), AppNoticeKind.WARNING) }
    }

    // ---- Songs as files of the phone -----------------------------------------------------------

    /** Copies the song at [address] to [target] and returns whether all of it arrived. */
    fun copyTo(context: Context, address: String, target: File): Boolean = runCatching {
        val bytes = find(context, address)?.bytes
        context.contentResolver.openInputStream(Uri.parse(address))!!.use { input -> target.outputStream().use { input.copyTo(it) } }
        target.length() > 0L && (bytes == null || target.length() == bytes)
    }.getOrDefault(false).also { if (!it) target.delete() }

    /**
     * The song at [path] as a file: [path] itself for a file of the phone, else a copy in the app's
     * cache, of which the latest [FILES_KEPT] stay. Null when the song is not there.
     */
    @JvmStatic
    fun asFile(context: Context, path: String): File? {
        if (!isDocument(path)) return File(path).takeIf { it.isFile && it.length() > 0L }
        val saved = find(context, path) ?: return null
        synchronized(filing) {
            val folder = File(context.cacheDir, "folder-songs").apply { mkdirs() }
            val key = Integer.toHexString("$path|${saved.bytes}|${saved.modified}".hashCode())
            val file = File(folder, "$key.${saved.name.substringAfterLast('.')}")
            if (file.length() != saved.bytes) {
                val part = File(folder, "$key$UNFINISHED")
                if (!copyTo(context, path, part) || !part.renameTo(file)) return null
            }
            file.setLastModified(System.currentTimeMillis())
            folder.listFiles().orEmpty().sortedByDescending(File::lastModified).drop(FILES_KEPT).forEach(File::delete)
            return file
        }
    }

    // ---- Lyrics found later, and moving --------------------------------------------------------

    /**
     * Writes the lyrics the phone has now into the song at [address] when they differ from those in the
     * file. A song that plays is left for later. Returns whether the file was changed.
     */
    @JvmStatic
    fun updateLyrics(context: Context, song: SongsModel, address: String): Boolean {
        val name = find(context, address)?.name ?: return false
        val extension = MusicFolder.extension(File(name))
        if (!AudioLyricsTags.supported(extension)) return false
        val copy = File.createTempFile("folder-lyrics-", extension, context.cacheDir)
        var tagged: File? = null
        try {
            if (!copyTo(context, address, copy)) return false
            tagged = LyricsEmbed.attach(context, song, copy, copy, null, false)
            if (tagged == null || tagged == copy) return false
            val open = File(Uri.parse(address).path.orEmpty())
            if (com.music.spotui.di.SongPlayer.isReadingFile(open.path)) {
                LyricsEmbed.whenClosed(context, song, open)
                return false
            }
            return store(context, treeOf(address), song, tagged, null) != null
        } finally {
            copy.delete()
            tagged?.delete()
        }
    }

    /** How the move of one song ended. */
    enum class Moved { YES, THERE, STAYS, FAILED }

    /**
     * Moves the download of [song] at [path] to where downloads go now. The old file is removed only
     * after the new one was read back and is in the download list.
     */
    @JvmStatic
    fun move(context: Context, song: SongsModel, path: String): Moved {
        val tree = chosen(context)
        val source = if (isDocument(path)) {
            if (tree != null && treeOf(path) == tree) return Moved.THERE
            if (!present(context, path)) return Moved.FAILED
            File.createTempFile("folder-move-", MusicFolder.extension(File(find(context, path)?.name.orEmpty())), context.cacheDir)
                .also { if (!copyTo(context, path, it)) return Moved.FAILED }
        } else {
            if (tree == null) return moveOnPhone(context, song, File(path))
            if (!takes(context, song, DownloadSources.get(context, song.url)?.providerId)) return Moved.STAYS
            File(path)
        }
        if (tree == null) {
            // The download list removes the song from the folder once it names the new file.
            val kept = File(File(context.filesDir, "downloads").apply { mkdirs() }, "${song.id}.${source.extension}")
            return if (MusicFolder.commit(context, song, source, kept) != null) Moved.YES else Moved.FAILED.also { source.delete() }
        }
        val saved = store(context, tree, song, source, null)
        if (source.path != path) source.delete()
        if (saved == null) return Moved.FAILED
        if (!isDocument(path)) MusicFolder.removeReplaced(context, source)
        return Moved.YES
    }

    private fun moveOnPhone(context: Context, song: SongsModel, file: File): Moved {
        val saved = MusicFolder.commit(context, song, file, null) ?: return Moved.FAILED
        return if (saved.canonicalPath == file.canonicalPath) Moved.THERE else Moved.YES
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
