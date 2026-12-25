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
package com.music.spotui.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Registry
import com.bumptech.glide.disklrucache.DiskLruCache
import com.bumptech.glide.load.Key
import com.bumptech.glide.load.engine.cache.DiskCache
import com.bumptech.glide.load.engine.cache.SafeKeyGenerator
import com.bumptech.glide.load.model.GlideUrl
import com.music.spotui.net.PictureDownloads
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * Disk cache of the image loader whose index can be closed while Spotishit is hidden.
 *
 * Entries are stored exactly as by the image loader's default disk cache: the same directory,
 * journal format and keys, so the covers already on disk stay cached. The size limit is the image
 * share of the storage limit chosen in Settings (see StorageBudget) and follows it when it
 * changes. The index of that cache lists every stored image and is kept in memory while the cache
 * is open; with about 5,500 stored images it takes about 3 MB of the Java heap. [park] closes the
 * index when no image is being read or written, and the next read or write opens it again from
 * its journal on the image loader's own thread. While the app stays hidden, an index opened again by a late
 * cover load is closed again after [REPARK_MS], until [unpark] ends the hidden period.
 */
class ImageDiskCache internal constructor(
    private val directory: File,
    @Volatile private var maxSize: Long,
) : DiskCache {

    private val keys = SafeKeyGenerator()

    /** Reads and writes hold the read side; closing the index needs the write side. */
    private val access = ReentrantReadWriteLock()

    /** Serialises writes of the same key, as the default cache does with its write locker. */
    private val writeLocks = Array(WRITE_LOCK_STRIPES) { ReentrantLock() }

    @Volatile
    private var index: DiskLruCache? = null

    /** Counts the times the index was opened; a park compares it to tell a later open apart. */
    @Volatile
    internal var openGeneration = 0L
        private set

    /** [openGeneration] of the index that [tryCloseIndex] last closed. */
    @Volatile
    internal var closedGeneration = -1L
        private set

    private fun open(): DiskLruCache {
        index?.takeIf { !it.isClosed }?.let { return it }
        synchronized(this) {
            index?.takeIf { !it.isClosed }?.let { return it }
            val opened = DiskLruCache.open(directory, APP_VERSION, VALUE_COUNT, maxSize).also { index = it }
            openGeneration += 1
            if (parkWanted && this === installed) reopenedWhileParked()
            return opened
        }
    }

    /**
     * Changes the size limit. An open index trims its oldest images to the new limit on the
     * image loader's own thread; a closed one applies it when it is opened again.
     */
    internal fun setMaxSize(bytes: Long) {
        if (bytes == maxSize) return
        maxSize = bytes
        access.readLock().lock()
        try {
            index?.takeIf { !it.isClosed }?.setMaxSize(bytes)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Image cache resize failed", error)
        } finally {
            access.readLock().unlock()
        }
    }

    override fun get(key: Key): File? {
        val safeKey = keys.getSafeKey(key)
        access.readLock().lock()
        return try {
            open().get(safeKey)?.getFile(0)
        } catch (error: IOException) {
            Log.w(TAG, "Image cache read failed", error)
            null
        } finally {
            access.readLock().unlock()
        }
    }

    override fun put(key: Key, writer: DiskCache.Writer) {
        val safeKey = keys.getSafeKey(key)
        val writeLock = writeLocks[(safeKey.hashCode() and Int.MAX_VALUE) % WRITE_LOCK_STRIPES]
        writeLock.lock()
        access.readLock().lock()
        try {
            val cache = open()
            if (cache.get(safeKey) != null) return
            // Another writer of the same key in a different stripe cannot exist, so a missing
            // editor only means a write that is already in progress; it is skipped.
            val editor = cache.edit(safeKey) ?: return
            try {
                if (writer.write(editor.getFile(0))) editor.commit()
            } finally {
                editor.abortUnlessCommitted()
            }
        } catch (error: IOException) {
            Log.w(TAG, "Image cache write failed", error)
        } finally {
            access.readLock().unlock()
            writeLock.unlock()
        }
    }

    override fun delete(key: Key) {
        val safeKey = keys.getSafeKey(key)
        access.readLock().lock()
        try {
            open().remove(safeKey)
        } catch (error: IOException) {
            Log.w(TAG, "Image cache delete failed", error)
        } finally {
            access.readLock().unlock()
        }
    }

    override fun clear() {
        access.writeLock().lock()
        try {
            synchronized(this) {
                // A closed index is not read back from its journal only to be deleted.
                val open = index?.takeIf { !it.isClosed }
                try {
                    if (open != null) open.delete() else directory.listFiles()?.forEach { it.deleteRecursively() }
                } catch (error: IOException) {
                    Log.w(TAG, "Image cache clear failed", error)
                } finally {
                    // An index whose close failed is still open and stays in use.
                    if (open == null || open.isClosed) index = null
                }
            }
        } finally {
            access.writeLock().unlock()
        }
    }

    /** Outcome of [tryCloseIndex]. */
    internal enum class CloseResult {
        /** The index was open and is closed now. */
        CLOSED,

        /** A read or write held the cache; the index stays open. */
        BUSY,

        /** The index was not open, or it could not be closed. */
        NOT_CLOSED,
    }

    /**
     * Closes the index if it is open and no read or write is in progress. Stored images stay on
     * disk. Returns true when the index was closed.
     */
    fun closeIndex(): Boolean = tryCloseIndex() == CloseResult.CLOSED

    /** As [closeIndex], and tells a cache in use apart from an index that was not open. */
    internal fun tryCloseIndex(): CloseResult {
        if (!access.writeLock().tryLock()) return CloseResult.BUSY
        try {
            synchronized(this) {
                val open = index ?: return CloseResult.NOT_CLOSED
                if (open.isClosed) {
                    index = null
                    return CloseResult.NOT_CLOSED
                }
                return try {
                    open.close()
                    index = null
                    closedGeneration = openGeneration
                    CloseResult.CLOSED
                } catch (error: IOException) {
                    Log.w(TAG, "Image cache index close failed", error)
                    // An index that did not finish closing stays the open one, so the next read
                    // uses it rather than opening a second index on the same directory.
                    if (open.isClosed) index = null
                    CloseResult.NOT_CLOSED
                }
            }
        } finally {
            access.writeLock().unlock()
        }
    }

    companion object {
        private const val TAG = "SpotishitImages"

        /** The default cache's journal version and value count; both must match to read it. */
        private const val APP_VERSION = 1
        private const val VALUE_COUNT = 1
        private const val WRITE_LOCK_STRIPES = 16

        /**
         * Upper cap on the image disk cache size. Limiting the cache to 80 MB keeps roughly a
         * thousand covers cached on disk while cutting the resident DiskLruCache journal index
         * (File objects, arrays and key strings) by about two thirds compared with 250 MB.
         */
        internal const val MAX_DISK_CACHE_BYTES: Long = 80L * 1_000_000L

        internal fun capSize(bytes: Long): Long = bytes.coerceAtMost(MAX_DISK_CACHE_BYTES)

        @Volatile
        private var installed: ImageDiskCache? = null

        /**
         * Runs [park] off the main thread: closing the index flushes its journal and waits for a
         * journal rebuild that may be in progress. The thread ends 5 s after its last task.
         */
        private val parkExecutor = ThreadPoolExecutor(0, 1, 5L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "ImageCachePark").apply { isDaemon = true }
        }

        /** True while a park is queued, so repeated requests do not queue more than one. */
        private val parkQueued = AtomicBoolean(false)

        /** Wait before trying again when a read or write held the cache. */
        private const val PARK_RETRY_MS = 5_000L

        /** Tries of one park, including the first. */
        private const val PARK_TRIES = 3

        /**
         * Time after a cover load opened a parked index again before it is closed again. Cover
         * retries of the playback service and the widgets come up to 40 s apart.
         */
        const val REPARK_MS = 30_000L

        /** True from [park] until [unpark]: the index is kept closed while the app is hidden. */
        @Volatile
        private var parkWanted = false

        /**
         * Changes at every [park] and [unpark]. The outcome of a park task is acted on only while
         * the period it started in lasts, so a late task cannot act after a return to the
         * foreground or for an earlier hidden period. Main thread.
         */
        @Volatile
        private var parkPeriod = 0

        /** Runs park tasks off the main thread. Tests replace it to run them at chosen moments. */
        @Volatile
        internal var parkRunner: (Runnable) -> Unit = { parkExecutor.execute(it) }

        /** Called by a park task right after its close attempt. Tests only. */
        @Volatile
        internal var afterCloseAttempt: (() -> Unit)? = null

        private val main by lazy { Handler(Looper.getMainLooper()) }

        private val repark = Runnable { if (parkWanted) queuePark("after a late cover load", 1) }

        /**
         * Creates the cache in the default cache's directory, limited to the image share of the
         * storage limit (see StorageBudget), or
         * returns null when the app has no cache directory; the image loader then keeps no disk
         * cache, as with its own default factory.
         */
        fun create(context: Context): ImageDiskCache? {
            val cacheDir: File = context.cacheDir ?: return null
            val directory = File(cacheDir, DiskCache.Factory.DEFAULT_DISK_CACHE_DIR)
            val requested = pendingMaxSize.takeIf { it > 0L } ?: com.music.spotui.cache.StorageBudget.imageShareBytes(
                com.music.spotui.cache.CacheSettings.limitBytes(context),
            )
            return ImageDiskCache(directory, capSize(requested))
                .also { installed = it }
        }

        /**
         * Sets the size limit of the installed cache, and of one created later, to [bytes]
         * clamped to [MAX_DISK_CACHE_BYTES].
         */
        @JvmStatic
        fun resize(bytes: Long) {
            val capped = capSize(bytes)
            installed?.setMaxSize(capped)
            pendingMaxSize = capped
        }

        /** The size limit [resize] set, used when the cache is created after it. */
        @Volatile
        private var pendingMaxSize = 0L

        /**
         * Closes the index of the installed cache while the app is hidden. Returns at once; the
         * index is closed on a background thread. When a read or write holds the cache at that
         * moment, the park is tried again [PARK_RETRY_MS] later, up to [PARK_TRIES] times.
         */
        @JvmStatic
        fun park(occasion: String) {
            parkWanted = true
            parkPeriod += 1
            main.removeCallbacks(repark)
            queuePark(occasion, 1)
        }

        /**
         * Ends the hidden period started by [park]; the index stays open again. Main thread. Every
         * pending retry and re-park is dropped (the handler carries nothing else).
         */
        @JvmStatic
        fun unpark() {
            parkWanted = false
            parkPeriod += 1
            main.removeCallbacksAndMessages(null)
        }

        private fun queuePark(occasion: String, attempt: Int) {
            val cache = installed ?: return
            if (!parkQueued.compareAndSet(false, true)) return
            parkRunner(Runnable {
                parkQueued.set(false)
                if (!parkWanted) return@Runnable
                val period = parkPeriod
                val result = cache.tryCloseIndex()
                val closedAt = cache.closedGeneration
                if (result == CloseResult.CLOSED) Log.i(TAG, "Image cache index closed $occasion")
                afterCloseAttempt?.invoke()
                // What follows is decided on the main thread, where park, unpark and the re-park
                // after a reopen are decided as well. A decision from an earlier period is
                // dropped, and a pending re-park is removed only when no read has opened the index
                // again since this close.
                main.post {
                    if (period != parkPeriod || !parkWanted) return@post
                    when (result) {
                        CloseResult.CLOSED -> if (cache.openGeneration == closedAt) main.removeCallbacks(repark)
                        CloseResult.BUSY -> if (attempt < PARK_TRIES) {
                            main.postDelayed({ queuePark(occasion, attempt + 1) }, PARK_RETRY_MS)
                        }
                        CloseResult.NOT_CLOSED -> Unit
                    }
                }
            })
        }

        /**
         * Called on the image loader's disk thread when a read or write opened the index again
         * while it is to be kept closed. The re-park is planned on the main thread, where [unpark]
         * runs, so a return to the foreground at the same moment cannot leave one behind.
         */
        private fun reopenedWhileParked() {
            main.post {
                if (!parkWanted) return@post
                main.removeCallbacks(repark)
                main.postDelayed(repark, REPARK_MS)
            }
        }
    }
}

/**
 * Image loader module that installs [ImageDiskCache]. It is declared in the manifest as a
 * `GlideModule` meta-data entry, which the image loader reads when it first starts, so no
 * generated module and no early start-up of the image loader are needed.
 */
@Suppress("DEPRECATION")
class ImageLoaderModule : com.bumptech.glide.module.GlideModule {
    override fun applyOptions(context: Context, builder: GlideBuilder) {
        val app = context.applicationContext
        val lowEnd = com.music.spotui.cache.BackgroundBudget.lowEndDevice(app)
        builder.setDiskCache { ImageDiskCache.create(app) }
        // A picture that does not exist is an everyday case, such as the cover of a local song. The
        // default level writes the stack trace of every attempt to the system log.
        builder.setLogLevel(android.util.Log.ERROR)
        // Size the image loader's in-memory caches for hardware-decoded artwork: Compose surfaces
        // decode straight into GPU-resident bitmaps via LeanArtwork, so the software bitmap pool
        // needs far less than Glide's default four screens.
        builder.setMemorySizeCalculator(
            com.bumptech.glide.load.engine.cache.MemorySizeCalculator.Builder(app)
                .setMemoryCacheScreens(memoryCacheScreens(lowEnd))
                .setBitmapPoolScreens(bitmapPoolScreens(lowEnd))
                .setArrayPoolSize(arrayPoolBytes(lowEnd))
                .build(),
        )
        // Covers that are already on disk are read and decoded on the disk-cache threads. The
        // default is one thread, so while a list scrolls quickly each newly shown cover waits for
        // every cover queued before it. Several threads decode them side by side; the disk cache
        // above allows parallel reads.
        builder.setDiskCacheExecutor(
            com.bumptech.glide.load.engine.executor.GlideExecutor.newDiskCacheBuilder()
                .setThreadCount(diskThreads(lowEnd))
                .build(),
        )
    }

    internal companion object {
        /** Disk-cache threads: two on low-end phones, three elsewhere. */
        fun diskThreads(lowEnd: Boolean): Int = if (lowEnd) 2 else 3

        /** Memory-cache screen budget before SpicyPerformance's MemoryCategory.LOW factor. */
        fun memoryCacheScreens(lowEnd: Boolean): Float = if (lowEnd) 1.2f else 2.0f

        /** Software bitmap-pool screen budget (reduced because Compose covers use hardware bitmaps). */
        fun bitmapPoolScreens(lowEnd: Boolean): Float = if (lowEnd) 0.25f else 0.5f

        /** Decode byte-array pool budget in bytes (down from Glide's 4 MB default). */
        fun arrayPoolBytes(lowEnd: Boolean): Int = if (lowEnd) 512 * 1024 else 1 shl 20
    }

    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        registry.replace(GlideUrl::class.java, InputStream::class.java, PictureDownloads())
    }
}
