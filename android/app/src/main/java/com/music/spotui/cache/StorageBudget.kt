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
package com.music.spotui.cache

import android.content.Context
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Measures everything Spotishit keeps in its private storage, the total that Android shows as
 * "User data" plus "Cache" on the app's storage page, sorts it into groups and keeps the
 * groups that can give way within the storage limit chosen in Settings.
 *
 * The limit covers that whole total. Each sweep of the playback cache ([PlaybackCache.sweep])
 * first applies [enforce]: files left by finished installs, downloads and shares are removed, the
 * image cache and the web player's caches are held to a share of the limit ([imageShareBytes],
 * [webShareBytes]). Whatever the limit leaves after every other group is the budget of the cached
 * songs, which the playback cache then trims to. Downloads, extensions, voice packs, settings and
 * the library are never removed; when they alone fill the limit, no songs are kept beyond those
 * playing or about to play.
 */
object StorageBudget {

    private const val TAG = "SpotishitStorage"

    // Decimal units, as on Android's storage page and in [CacheSettings].
    private const val MB: Long = 1_000_000L

    /** What a measured folder is used for, which decides whether the limit may shrink it. */
    enum class Group(val label: String) {
        /** Songs kept for reuse by the playback cache; trimmed to what the limit leaves. */
        SONGS("Cached songs"),
        /** Covers and artist pictures; held to [imageShareBytes]. */
        IMAGES("Images"),
        /** The web player's and sign-in pages' caches; held to [webShareBytes]. */
        WEB("Web player cache"),
        /**
         * Files that extensions keep in their own cache folders (`files/extensions/<id>/data/cache`),
         * such as songs they prepared. Spotishit keeps its own copy of played songs, so these are
         * held to [extensionCacheShareBytes] together.
         */
        EXTENSION_CACHE("Extension caches"),
        /** Short videos and preview clips; each has its own small fixed limit. */
        VIDEO("Videos and previews"),
        /** Files left by finished installs, downloads and shares; removed once they are old. */
        TEMPORARY("Temporary files"),
        /** Songs saved inside the app's private folder. Never removed. */
        DOWNLOADS("Downloads"),
        /** Installed extensions, voice packs and models. Never removed by the limit. */
        ADD_ONS("Extensions and voices"),
        /** Settings, library, sign-ins, databases and everything else. Never removed. */
        APP_DATA("App data"),
    }

    /** Sizes of each group in bytes. */
    data class Breakdown(val bytes: Map<Group, Long>) {
        /** Everything Android counts as the app's user data and cache. */
        val total: Long get() = bytes.values.sum()
        operator fun get(group: Group): Long = bytes[group] ?: 0L
    }

    /**
     * Folders by their path below the app's data folder. A folder that is not listed belongs to
     * the group of its nearest listed parent, and to [Group.APP_DATA] when there is none; web
     * caches and temporary files in the cache folder are also recognised by name
     * ([cacheGroupByName]).
     */
    private val GROUPS: Map<String, Group> = linkedMapOf(
        "no_backup/media" to Group.SONGS,
        "no_backup/spotify_playback_cache" to Group.SONGS,
        "cache/ext-intros" to Group.SONGS,
        "cache/media" to Group.SONGS,
        "cache/spotify_playback_cache" to Group.SONGS,
        "no_backup/direct-prefetch" to Group.SONGS,
        "cache/image_manager_disk_cache" to Group.IMAGES,
        "cache/canvas-video" to Group.VIDEO,
        "cache/reel-clips" to Group.VIDEO,
        "cache/plugin-downloads" to Group.TEMPORARY,
        "cache/external-install" to Group.TEMPORARY,
        "cache/lyric-cards" to Group.TEMPORARY,
        "files/downloads" to Group.DOWNLOADS,
        "no_backup/episodes" to Group.DOWNLOADS,
        "files/extensions" to Group.ADD_ONS,
        "files/orpheon" to Group.ADD_ONS,
        "files/orpheon-data" to Group.ADD_ONS,
        "files/dj-voice" to Group.ADD_ONS,
        "no_backup/dj-voice-bundled" to Group.ADD_ONS,
        "no_backup/karaoke" to Group.ADD_ONS,
    )

    /**
     * The song folders the playback cache itself measures and trims. Their size is taken from
     * the playback cache instead of walking thousands of small files again.
     */
    private val MANAGED_SONGS = setOf("no_backup/media", "no_backup/spotify_playback_cache", "cache/ext-intros")

    /** A temporary file younger than this may still be written or read, so it is kept. */
    internal const val TEMPORARY_AGE_MS: Long = 6L * 60L * 60L * 1000L

    /** A web cache file changed more recently than this may be in use, so it is kept. */
    internal const val WEB_IN_USE_MS: Long = 15L * 60L * 1000L

    /** Last breakdown measured by [enforce], for Settings; null before the first sweep. */
    @Volatile
    var last: Breakdown? = null
        private set

    /**
     * The share of the limit the image cache may use: a twentieth of it, at least 32 MB and at
     * most the image loader's usual 250 MB.
     */
    fun imageShareBytes(limitBytes: Long): Long = (limitBytes / 20L).coerceIn(32L * MB, 250L * MB)

    /**
     * The share of the limit the web player's caches may use together: a twelfth of it, at
     * least 48 MB and at most 384 MB.
     */
    fun webShareBytes(limitBytes: Long): Long = (limitBytes / 12L).coerceIn(48L * MB, 384L * MB)

    /**
     * The share of the limit the extensions' own cache folders may use together: a twentieth of
     * it, at least 24 MB and at most 200 MB. A whole song takes 5 to 10 MB there, and one that is
     * removed before it was played is downloaded again.
     */
    fun extensionCacheShareBytes(limitBytes: Long): Long = (limitBytes / 20L).coerceIn(24L * MB, 200L * MB)

    /** The disk cache size, in kilobytes, given to the built-in browser engine for [limitBytes]. */
    @JvmStatic
    fun browserCacheKb(limitBytes: Long): Long = webShareBytes(limitBytes) / 2L / 1024L

    /**
     * The song budget for a total [limitBytes] when everything outside the managed song folders
     * takes [outsideBytes]: what is left after a small margin ([marginBytes]), and never less than
     * zero.
     */
    fun songBudget(limitBytes: Long, outsideBytes: Long): Long =
        (limitBytes - outsideBytes - marginBytes(limitBytes)).coerceAtLeast(0L)

    /**
     * Room kept free under the limit: a fiftieth of it, at least 10 MB and at most 64 MB. Between
     * full measures the other groups keep their measured sizes while they grow a little (see
     * [enforce]), and Android counts whole disk blocks; the margin absorbs both, so the total shown
     * in Settings stays at or under the limit.
     */
    fun marginBytes(limitBytes: Long): Long = (limitBytes / 50L).coerceIn(10L * MB, 64L * MB)

    /**
     * What everything outside the managed song folders would take under a limit of [limitBytes]:
     * the [breakdown] as measured, with the image and web caches held to their shares of that
     * limit. [managedSongBytes] is the part of [Group.SONGS] that the playback cache trims.
     */
    fun outsideAt(breakdown: Breakdown, managedSongBytes: Long, limitBytes: Long): Long {
        val outside = breakdown.total - managedSongBytes
        val images = breakdown[Group.IMAGES]
        val web = breakdown[Group.WEB]
        val extensions = breakdown[Group.EXTENSION_CACHE]
        return (outside - images - web - extensions + minOf(images, imageShareBytes(limitBytes)) +
            minOf(web, webShareBytes(limitBytes)) + minOf(extensions, extensionCacheShareBytes(limitBytes)))
            .coerceAtLeast(0L)
    }

    /** How long a full measure made by [enforce] stands for the folders it walks. */
    internal const val FULL_MEASURE_MS: Long = 20L * 60L * 1000L

    /** How long it stands while Android's count shows that nothing else was written meanwhile. */
    internal const val UNCHANGED_MEASURE_MS: Long = 6L * 60L * 60L * 1000L

    /** A change in Android's count that is too small to matter, such as a settings file. */
    private const val UNCHANGED_BYTES: Long = 256L * 1024L

    /**
     * A change in Android's count of the app's storage that the managed song folders do not
     * account for and that calls for a full measure before [FULL_MEASURE_MS] has passed, for
     * example after an album was downloaded.
     */
    private const val UNEXPLAINED_CHANGE_BYTES: Long = 64L * MB

    /** The last full measure made by [enforce] and what it was made under. */
    private class FullMeasure(
        val breakdown: Breakdown,
        val managedSongBytes: Long,
        val limitBytes: Long,
        val systemBytes: Long,
        val atElapsedMs: Long,
    )

    @Volatile
    private var lastFull: FullMeasure? = null

    /**
     * Measures the app's private storage, removes old temporary files and holds the image and
     * web caches to their shares of [limitBytes]. [managedSongBytes] is the size of the playback
     * cache's own folders. Returns the breakdown after the removals. Worker thread only.
     *
     * The playback cache calls this after every song it stores. Walking the whole data folder
     * each time costs more than the answer is worth, so within [FULL_MEASURE_MS] of a full
     * measure only the managed song folders are taken anew and the other groups keep their
     * measured sizes. A full measure is made instead when [full] is set, when the limit fell by
     * more than a tenth, or when Android's own count changed by more than the song folders
     * explain ([UNEXPLAINED_CHANGE_BYTES]). While that count stays as it was, as in the hours after
     * a pause, the measured sizes are used for up to [UNCHANGED_MEASURE_MS].
     */
    fun enforce(context: Context, limitBytes: Long, managedSongBytes: Long, full: Boolean = false): Breakdown {
        val app = context.applicationContext
        val elapsed = SystemClock.elapsedRealtime()
        val previous = lastFull
        if (!full && previous != null && elapsed - previous.atElapsedMs < UNCHANGED_MEASURE_MS &&
            limitBytes >= previous.limitBytes - previous.limitBytes / 10L
        ) {
            val songsChange = managedSongBytes - previous.managedSongBytes
            val system = systemBytes(app)
            val counted = system >= 0L && previous.systemBytes >= 0L
            val unexplained = if (counted) kotlin.math.abs(system - previous.systemBytes - songsChange) else 0L
            val recent = elapsed - previous.atElapsedMs < FULL_MEASURE_MS
            val stands = if (recent) unexplained < UNEXPLAINED_CHANGE_BYTES else counted && unexplained < UNCHANGED_BYTES
            if (stands) {
                val bytes = HashMap(previous.breakdown.bytes)
                bytes[Group.SONGS] = ((bytes[Group.SONGS] ?: 0L) + songsChange).coerceAtLeast(0L)
                return Breakdown(bytes).also { last = it }
            }
        }
        val now = System.currentTimeMillis()
        removeTemporary(app, now)
        com.music.spotui.ui.ImageDiskCache.resize(imageShareBytes(limitBytes))
        trimWeb(app, webShareBytes(limitBytes), now)
        trimExtensionCaches(app, extensionCacheShareBytes(limitBytes), now)
        val folders = if (largestLogged.compareAndSet(false, true)) HashMap<String, Long>() else null
        val (measured, system) = measureWithSystem(app, managedSongBytes, folders)
        folders?.let(::logLargest)
        last = measured
        lastFull = FullMeasure(measured, managedSongBytes, limitBytes, system, elapsed)
        return measured
    }

    /**
     * Measures the app's private storage, grouped. The managed song folders count as
     * [managedSongBytes] when it is given (not negative) and are walked otherwise. Walks the
     * other folders; call off the main thread.
     *
     * Android counts whole blocks on disk, so its total (see [systemBytes]) is somewhat larger
     * than the sum of the file sizes, mostly where there are many small files. When it is, the
     * difference is added to [Group.APP_DATA], so the total matches the storage page.
     */
    fun measure(context: Context, managedSongBytes: Long = -1L): Breakdown =
        measureWithSystem(context.applicationContext, managedSongBytes).first

    /** [measure], with Android's own count ([systemBytes]) read for it. */
    private fun measureWithSystem(
        app: Context,
        managedSongBytes: Long,
        folders: HashMap<String, Long>? = null,
    ): Pair<Breakdown, Long> {
        val sums = HashMap<Group, Long>()
        walk(app.dataDir, "", sums, skipManaged = managedSongBytes >= 0L, folders)
        if (managedSongBytes >= 0L) add(sums, Group.SONGS, managedSongBytes)
        // App-specific folders on shared storage are counted by Android as user data too.
        app.getExternalFilesDir(null)?.parentFile?.let { add(sums, Group.APP_DATA, size(it)) }
        val walked = sums.values.sum()
        val system = systemBytes(app)
        if (system > walked) add(sums, Group.APP_DATA, system - walked)
        return Breakdown(sums) to system
    }

    /**
     * Android's own count of the app's user data and cache together (the storage page's "User
     * data" plus "Cache"), or -1 when it is not available. An app may read its own figures
     * without a permission.
     */
    fun systemBytes(context: Context): Long = systemCount(context)

    /** Reads [systemBytes] from Android. Replaced in tests. */
    internal var systemCount: (Context) -> Long = ::readSystemBytes

    private fun readSystemBytes(context: Context): Long = runCatching {
        val stats = context.getSystemService(android.app.usage.StorageStatsManager::class.java) ?: return -1L
        stats.queryStatsForUid(android.os.storage.StorageManager.UUID_DEFAULT, android.os.Process.myUid()).dataBytes
    }.getOrDefault(-1L)

    /** Set once the largest folders have been logged in this process. */
    private val largestLogged = AtomicBoolean(false)

    /**
     * Logs the largest of the [folders] that a measure went through, so a report shows where the
     * space goes. The song folders are not among them: the playback cache logs their sizes.
     */
    private fun logLargest(folders: Map<String, Long>) {
        val largest = folders.entries.filter { it.value >= 4L * MB }.sortedByDescending { it.value }.take(24)
        Log.i(TAG, "largest folders: " + largest.joinToString { "${it.key}=${CacheSettings.format(it.value)}" })
    }

    /** Adds what lies below [folder] to [sums], and to [folders] by its path of at most two levels. */
    private fun walk(
        folder: File,
        relative: String,
        sums: HashMap<Group, Long>,
        skipManaged: Boolean,
        folders: HashMap<String, Long>?,
    ) {
        fun count(path: String, group: Group, bytes: Long) {
            add(sums, group, bytes)
            folders?.merge(path.split('/', limit = 3).take(2).joinToString("/"), bytes, Long::plus)
        }
        val children = folder.listFiles() ?: return
        for (child in children) {
            val path = if (relative.isEmpty()) child.name else "$relative/${child.name}"
            if (skipManaged && path in MANAGED_SONGS) continue
            if (path == EXTENSIONS_PATH && child.isDirectory) {
                walkExtensions(child) { group, bytes -> count(path, group, bytes) }
                continue
            }
            val group = GROUPS[path] ?: if (relative == "cache") cacheGroupByName(child.name, child.isDirectory) else null
            when {
                group != null -> count(path, group, size(child))
                child.isDirectory && GROUPS.keys.any { it.startsWith("$path/") } -> walk(child, path, sums, skipManaged, folders)
                // The folders below one that is not grouped are counted one by one for the log.
                folders != null && relative.isEmpty() && child.isDirectory && !java.nio.file.Files.isSymbolicLink(child.toPath()) ->
                    child.listFiles()?.forEach { count("$path/${it.name}", Group.APP_DATA, size(it)) }
                else -> count(path, Group.APP_DATA, size(child))
            }
        }
    }

    /**
     * Counts the installed extensions: each one's cache folder as [Group.EXTENSION_CACHE] and the
     * rest (its code and its stored data) as [Group.ADD_ONS].
     */
    private fun walkExtensions(folder: File, add: (Group, Long) -> Unit) {
        for (extension in folder.listFiles().orEmpty()) {
            if (!extension.isDirectory) {
                add(Group.ADD_ONS, extension.length())
                continue
            }
            val cache = File(extension, EXTENSION_CACHE_PATH)
            val cacheBytes = if (cache.isDirectory) size(cache) else 0L
            add(Group.EXTENSION_CACHE, cacheBytes)
            add(Group.ADD_ONS, (size(extension) - cacheBytes).coerceAtLeast(0L))
        }
    }

    /**
     * Holds the extensions' cache folders to [shareBytes] together by removing their oldest files.
     * Files changed in the last [WEB_IN_USE_MS] stay, so a song an extension is writing or has
     * just prepared is kept. An extension that finds a file missing prepares it again; a file that
     * is open for playback stays readable until it is closed.
     */
    private fun trimExtensionCaches(app: Context, shareBytes: Long, now: Long) {
        val root = File(app.filesDir, EXTENSIONS_PATH.removePrefix("files/"))
        val folders = root.listFiles()?.map { File(it, EXTENSION_CACHE_PATH) }?.filter { it.isDirectory }.orEmpty()
        if (folders.isEmpty()) return
        val entries = folders.flatMap { files(it) }.map { Triple(it, it.length(), it.lastModified()) }
        val used = entries.sumOf { it.second }
        if (used <= shareBytes) return
        val excess = used - shareBytes * 9L / 10L
        var freed = 0L
        for ((file, bytes, modified) in entries.sortedBy { it.third }) {
            if (freed >= excess) break
            if (now - modified < WEB_IN_USE_MS) continue
            if (file.delete()) freed += bytes
        }
        if (freed > 0L) {
            Log.i(TAG, "extension caches ${CacheSettings.format(used)} over their ${CacheSettings.format(shareBytes)} share; removed ${CacheSettings.format(freed)}")
        }
    }

    private const val EXTENSIONS_PATH = "files/extensions"
    private const val EXTENSION_CACHE_PATH = "data/cache"

    private fun add(sums: HashMap<Group, Long>, group: Group, bytes: Long) {
        sums[group] = (sums[group] ?: 0L) + bytes
    }

    /**
     * The group of an entry directly in the cache folder that is recognised by its name: the
     * caches of the system web view (`WebView`, `webview_…`) and of the built-in browser engine
     * (its profile folder ends in `.default`), the workspaces of downloads, and single temporary files.
     */
    internal fun cacheGroupByName(name: String, directory: Boolean): Group? = when {
        directory && (name == "WebView" || name.startsWith("webview_") || name.endsWith(".default") ||
            name == "org.chromium.android_webview") -> Group.WEB
        directory && WORKSPACES.any(name::startsWith) -> Group.TEMPORARY
        !directory && isTemporaryName(name) -> Group.TEMPORARY
        else -> null
    }

    /** Names of single files that installs, syncs, shares and interrupted transfers leave in the cache folder. */
    internal fun isTemporaryName(name: String): Boolean =
        name.endsWith(".zip") || name.endsWith(".sxt") || name.endsWith(".tmp") || name.endsWith(".apk") ||
            name.endsWith(".part") || name.endsWith(".bin") || name.endsWith(".bak") ||
            SONG_COPIES.any(name::startsWith)

    /** What the names of songs begin with that are written for Google Drive, get tags or lyrics, or move to another folder. */
    private val SONG_COPIES = listOf("drive-", "spotishit-tags-", "spotishit-lyrics-", "folder-lyrics-", "folder-move-")

    /**
     * What the names of folders begin with in which one download is prepared, or an update of the app.
     * The download removes its folder; one that is still there hours later belongs to a process that
     * ended in between.
     */
    private val WORKSPACES = listOf("direct-download-", "direct-save", "drmare-", "update")

    /**
     * Removes temporary files older than [TEMPORARY_AGE_MS]: those in the temporary folders and
     * the recognised single files and workspaces in the cache folder.
     */
    private fun removeTemporary(app: Context, now: Long) {
        var freed = 0L
        val cache = app.cacheDir ?: return
        cache.listFiles()?.forEach { file ->
            if (file.isFile && isTemporaryName(file.name) && now - file.lastModified() > TEMPORARY_AGE_MS) {
                val bytes = file.length()
                if (file.delete()) freed += bytes
            } else if (file.isDirectory && cacheGroupByName(file.name, true) == Group.TEMPORARY) {
                freed += removeOlderThan(file, now - TEMPORARY_AGE_MS)
                // Only an empty folder can be deleted, so one that is in use stays.
                if (now - file.lastModified() > TEMPORARY_AGE_MS) file.delete()
            }
        }
        for ((path, group) in GROUPS) {
            if (group != Group.TEMPORARY || !path.startsWith("cache/")) continue
            freed += removeOlderThan(File(cache, path.removePrefix("cache/")), now - TEMPORARY_AGE_MS)
        }
        if (freed > 0L) Log.i(TAG, "removed ${CacheSettings.format(freed)} of old temporary files")
    }

    private fun removeOlderThan(folder: File, cutoff: Long): Long {
        var freed = 0L
        files(folder).forEach { file ->
            if (file.lastModified() < cutoff) {
                val bytes = file.length()
                if (file.delete()) freed += bytes
            }
        }
        return freed
    }

    /**
     * Holds the web caches in the cache folder to [shareBytes] together by removing their oldest
     * files, as Android does with cache folders when storage runs low. Files changed in the last
     * [WEB_IN_USE_MS] stay, so a page that is loading keeps what it is writing; a removed entry
     * is fetched again when a page needs it.
     */
    private fun trimWeb(app: Context, shareBytes: Long, now: Long) {
        val folders = app.cacheDir?.listFiles()?.filter { it.isDirectory && cacheGroupByName(it.name, true) == Group.WEB }.orEmpty()
        if (folders.isEmpty()) return
        val entries = folders.flatMap { files(it) }.map { Triple(it, it.length(), it.lastModified()) }
        val used = entries.sumOf { it.second }
        if (used <= shareBytes) return
        // Down to 90 % of the share, so the next pages do not cross it again at once.
        val excess = used - shareBytes * 9L / 10L
        var freed = 0L
        for ((file, bytes, modified) in entries.sortedBy { it.third }) {
            if (freed >= excess) break
            if (now - modified < WEB_IN_USE_MS) continue
            if (file.delete()) freed += bytes
        }
        if (freed > 0L) {
            Log.i(TAG, "web caches ${CacheSettings.format(used)} over their ${CacheSettings.format(shareBytes)} share; removed ${CacheSettings.format(freed)}")
        }
    }

    /** Every file below [folder], not following symbolic links. */
    private fun files(folder: File): List<File> {
        val out = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.addLast(folder)
        while (stack.isNotEmpty()) {
            val next = stack.removeLast()
            val children = next.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    if (!java.nio.file.Files.isSymbolicLink(child.toPath())) stack.addLast(child)
                } else {
                    out += child
                }
            }
        }
        return out
    }

    /** Bytes in [file], following folders but not symbolic links. */
    internal fun size(file: File): Long {
        if (!file.isDirectory) return file.length()
        if (java.nio.file.Files.isSymbolicLink(file.toPath())) return 0L
        // One question to the system for each entry answers what it is and how large it is.
        var bytes = 0L
        val folders = ArrayDeque<File>()
        folders.addLast(file)
        while (folders.isNotEmpty()) {
            val folder = folders.removeLast()
            for (name in folder.list() ?: continue) {
                val entry = File(folder, name)
                val stat = try {
                    Os.lstat(entry.path)
                } catch (_: ErrnoException) {
                    continue
                }
                when {
                    OsConstants.S_ISDIR(stat.st_mode) -> folders.addLast(entry)
                    OsConstants.S_ISLNK(stat.st_mode) -> if (!entry.isDirectory) bytes += entry.length()
                    else -> bytes += stat.st_size
                }
            }
        }
        return bytes
    }
}
