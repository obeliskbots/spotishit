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

import com.music.spotui.plugin.host.registry.ProviderDefaults
import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.data.preferences.getSpotifyCachedInfo
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.threads.Workers
import com.music.spotui.update.NetworkNoticeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's playback cache: one size limit and one eviction policy for every place that keeps
 * streamed audio for reuse.
 *
 * It owns the media cache that playback reads through (`no_backup/media`, a Media3
 * [SimpleCache]) and counts two further folders against the same limit: the extension intro
 * folder (`cache/ext-intros`) and the folder of completed playback copies
 * (`no_backup/spotify_playback_cache`). The media cache is trimmed by [SmartCacheEvictor];
 * playback copies are trimmed by [sweep] with the same song scores.
 *
 * Downloaded songs are never stored here and never counted or removed: they live in the music
 * folder and are played from there before the cache is consulted.
 */
@OptIn(UnstableApi::class)
object PlaybackCache {

    private const val TAG = "PlaybackCache"

    /** Size of each file the media cache writes; also the granularity of tail trimming. */
    const val FRAGMENT_BYTES: Long = 2L * 1024L * 1024L

    /** Bytes from the start of a song that eviction keeps the longest, for instant starts. */
    const val INTRO_KEEP_BYTES: Long = 512L * 1024L

    /** Bytes the predictive cache downloads for a compressed stream intro (~12 s at 256 kbps). */
    const val INTRO_WARM_BYTES: Long = 384L * 1024L

    /** Bytes the predictive cache downloads for a lossless stream intro (~8-10 s of FLAC). */
    const val LOSSLESS_INTRO_WARM_BYTES: Long = 1024L * 1024L

    /** Cached opening bytes that are enough to start a song before its stream is resolved. */
    const val INSTANT_START_BYTES: Long = 192L * 1024L

    /** How long a cached opening must play, so that its extension need not prepare the song ahead. */
    private const val OPENING_MS: Long = 5_000L

    private val SPOTIFY_ID = Regex("spotify:track:([A-Za-z0-9]{22})")

    @Volatile
    private var instance: SimpleCache? = null
    /** What [cache] hands out: [instance] behind a facade that never blocks the main thread. */
    @Volatile
    private var facade: Cache? = null
    private val mirror = CacheMirror()
    @Volatile
    private var evictor: SmartCacheEvictor? = null
    private var appContext: Context? = null

    /** Bytes held outside the media cache (intro folder and playback copies), from the last sweep. */
    @Volatile
    private var externalBytes = 0L
    @Volatile
    private var limitCache = CacheSettings.DEFAULT_LIMIT_BYTES

    private val protectedKeys: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    /** The key each owner holds (see [hold]); an owner holds at most one key. */
    private val holders = ConcurrentHashMap<Any, String>()

    /**
     * Guards taking a hold or a protection ([hold], [protect]) and the decision to remove one
     * duplicate copy in [evictDuplicateProviders] or one key of a size trim ([claimForTrim]). The
     * removal checks that no owner holds the key and marks the key as being removed ([removing])
     * under this lock, then removes its spans outside it. No cache operation runs while this lock
     * is held, so the size trim may take it inside the cache's own lock. Nothing waits for a removal: a hold of a key that is being removed is taken at
     * once and reports that the key's cached copy cannot be relied on, so the caller (often on
     * the main thread) does not block and does not play from that copy.
     */
    private val holdLock = ReentrantLock()

    /** Keys whose duplicate copy is being removed; guarded by [holdLock]. */
    private val removing = HashSet<String>()

    /** Test hook: runs after a copy was claimed for removal (see [removeCopy]) and before it is checked and removed. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var beforeDuplicateRemoval: ((String) -> Unit)? = null
    private val protectedTracks = ConcurrentHashMap<String, Long>()
    @Volatile
    private var likedTracks: Set<String> = emptySet()
    private val _cacheRevision = MutableStateFlow(0)

    /** Monotonically incremented when cached entries are completed, evicted, or cleared. */
    val cacheRevision: StateFlow<Int> = _cacheRevision.asStateFlow()

    /** Signals observers that complete cached track availability on disk has changed. */
    fun notifyCacheUpdated() {
        _cacheRevision.value = _cacheRevision.value + 1
    }

    /** Gives Liked Songs' openings priority when the playback cache needs space. */
    fun retainLikedIntros(songs: List<com.music.spotui.data.entity.SongsModel>) {
        likedTracks = songs.mapTo(HashSet(songs.size)) { it.spotifyTrackId }
    }

    private val worker = Workers.timer("spotishit-playback-cache")
    private val sweepScheduled = AtomicBoolean(false)

    /**
     * The media cache, created on first use. Read-only questions asked on the main thread are
     * answered without waiting for the cache's own lock (see [MainThreadCache]); everything else
     * goes to the Media3 cache.
     */
    fun cache(context: Context): Cache {
        facade?.let { return it }
        synchronized(this) {
            facade?.let { return it }
            val app = context.applicationContext
            appContext = app
            ListeningSignals.initialize(app)
            val directory = File(app.noBackupFilesDir, "media")
            val legacy = File(app.cacheDir, "media")
            val folder = if (legacy.isDirectory && !directory.exists() && !legacy.renameTo(directory)) legacy else directory
            limitCache = CacheSettings.songBudgetBytes(app)
            val created = SmartCacheEvictor(
                // The song budget can reach zero when the storage limit is filled by other data;
                // songs that play or are about to play stay, because they are held or protected.
                limitBytes = { (limitCache - externalBytes).coerceAtLeast(0L) },
                valueOf = { key -> spotifyIdOf(key)?.let(ListeningSignals::affinityFast) ?: 0.0 },
                isProtected = ::isProtectedKey,
                keepIntro = { key -> spotifyIdOf(key) in likedTracks },
                claim = ::claimForTrim,
                finish = ::finishTrim,
                mirror = mirror,
            )
            // The constructor returns while a Media3 thread still indexes the folder under the
            // cache's lock. Nothing here waits for that, so a caller on the main thread that
            // arrives first is not held up behind it.
            val cache = SimpleCache(folder, created, StandaloneDatabaseProvider(app))
            val wrapped = MainThreadCache(cache, mirror)
            evictor = created
            instance = cache
            facade = wrapped
            scheduleSweep(5_000L)
            // Every write of a song, intro or copy schedules its own sweep (scheduleSweep), so this
            // periodic one only catches slow growth outside the song folders. It walks the app's
            // whole data folder (a song's sweep does so at most every 20 minutes, see
            // StorageBudget.enforce), so it runs every 30 minutes rather than every 10, which
            // matters most while the app sits idle in the background.
            worker.scheduleWithFixedDelay({ runCatching { sweep(app) } }, 30, 30, TimeUnit.MINUTES)
            worker.execute {
                val started = android.os.SystemClock.elapsedRealtime()
                runCatching {
                    // Waits for the index on this worker thread.
                    val keys = cache.keys.size
                    Log.i(
                        TAG,
                        "media cache ready: ${CacheSettings.format(cache.cacheSpace)} in $keys songs " +
                            "(waited ${android.os.SystemClock.elapsedRealtime() - started} ms)",
                    )
                    val (kept, unusable) = cache.keys.filter(::isOutdated)
                        .partition { isEarlierCopy(it) && isFullyCached(app, it) }
                    kept.forEach(::playOfflineOnly)
                    unusable.forEach { removeCopy(app, it) }
                    if (kept.isNotEmpty()) Log.i(TAG, "${kept.size} songs stored under earlier rules play offline only")
                }
            }
            return wrapped
        }
    }

    /** The write sink used for every cached stream, with [FRAGMENT_BYTES] files. */
    fun sinkFactory(cache: Cache): CacheDataSink.Factory =
        CacheDataSink.Factory().setCache(cache).setFragmentSize(FRAGMENT_BYTES)

    // ------------------------------------------------------------------------------------
    // Keys
    // ------------------------------------------------------------------------------------

    /**
     * The media cache key of an extension stream. It matches the key playback uses, so bytes
     * warmed ahead are read when the song is played.
     */
    fun extensionKey(providerId: String, tier: String, canonicalTrack: String, asset: String): String {
        val song = "extension|$providerId|$tier|$canonicalTrack|"
        val earlier = song in earlierCopies && NetworkNoticeStore.state.value.offline
        return song + (if (earlier) earlierVersion(providerId) else copyVersion(providerId)) + asset
    }

    /** The version that copies of [providerId]'s streams carry in their key, or an empty text. */
    private fun copyVersion(providerId: String): String = when {
        // Earlier YouTube and package answers may hold another recording of the song.
        providerId == ProviderDefaults.YOUTUBE_ID -> "match-v3:"
        providerId.startsWith("orpheon.") -> "match-v2:"
        // Older archive streams had no seek index, so they cannot seek.
        providerId == "com.music.spotui.plugin.ak1ra" -> "alac-v2:"
        else -> ""
    }

    /** What the key of an extension stream says of its copy. [rules] is the [copyVersion] it was stored under. */
    internal class CopyName(val provider: String, val tier: String, val trackId: String, val rules: String, val asset: String) {
        val key: String get() = extensionKey(provider, tier, "spotify:track:$trackId", asset)
    }

    /** The parts of [key], or null for other keys and for copies stored under earlier rules. */
    internal fun nameOf(key: String): CopyName? {
        val parts = key.split('|', limit = 5)
        val trackId = spotifyIdOf(key)
        if (parts.size != 5 || parts[0] != "extension" || trackId == null) return null
        val rules = copyVersion(parts[1])
        if (!parts[4].startsWith(rules)) return null
        return CopyName(parts[1], parts[2], trackId, rules, parts[4].removePrefix(rules))
    }

    /** The rules under which copies of [provider]'s streams are stored now. */
    internal fun rulesOf(provider: String): String = copyVersion(provider)

    /** Whether copies of [provider]'s streams are still stored under [rules]. */
    internal fun isCurrent(provider: String, rules: String): Boolean = copyVersion(provider) == rules

    /** The version before [copyVersion] where such copies are still played offline, or null. */
    private fun earlierVersion(providerId: String): String? = when {
        providerId == ProviderDefaults.YOUTUBE_ID -> "match-v2:"
        providerId.startsWith("orpheon.") -> ""
        else -> null
    }

    /**
     * The whole songs whose copies were stored under [earlierVersion], as [songPart] of their keys.
     * Such a copy plays while the phone is offline. Online the song is looked up again under the
     * current rules, and its new copy replaces the earlier one once it is complete.
     */
    private val earlierCopies: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Adds the copy stored under [key] to [earlierCopies]. */
    @androidx.annotation.VisibleForTesting
    internal fun playOfflineOnly(key: String) {
        earlierCopies += songPart(key)
    }

    /** Ends the use of the copy stored under [key], which was removed or shortened, as an earlier one. */
    private fun forgetEarlierCopy(key: String) {
        if (earlierCopies.isNotEmpty() && isOutdated(key)) earlierCopies -= songPart(key)
    }

    /** The part of an extension stream's key that names its provider, quality and track. */
    private fun songPart(key: String): String = key.split('|').take(4).joinToString("|", postfix = "|")

    /** True for the key of an extension stream that was stored before the current [copyVersion]. */
    internal fun isOutdated(key: String): Boolean {
        val parts = key.split('|', limit = 5)
        return parts.size == 5 && parts[0] == "extension" && !parts[4].startsWith(copyVersion(parts[1]))
    }

    /** True when the outdated [key] was stored under [earlierVersion]. */
    private fun isEarlierCopy(key: String): Boolean {
        val (provider, asset) = key.split('|', limit = 5).let { it[1] to it[4] }
        return earlierVersion(provider)?.let(asset::startsWith) == true
    }

    /** Deterministic asset tag for a seekable-FD stream served by an external extension. */
    fun externalAssetKey(providerId: String, tier: String, trackId: String): String =
        "ext|$providerId|$trackId|$tier"

    /**
     * Finds a cached asset tag under [keyPrefix], checking [preferredAsset] first and otherwise
     * scanning any cached asset stored for the same provider, tier and canonical track.
     */
    internal fun cachedExtensionAsset(
        keys: () -> Set<String>,
        keyPrefix: String,
        preferredAsset: String?,
        isUsable: (String) -> Boolean,
    ): String? {
        if (!preferredAsset.isNullOrBlank()) {
            val preferredKey = keyPrefix + preferredAsset
            if (isUsable(preferredKey)) return preferredAsset
        }
        return keys().asSequence()
            .filter { it.startsWith(keyPrefix) && it.length > keyPrefix.length }
            .firstOrNull(isUsable)
            ?.removePrefix(keyPrefix)
    }

    /** The Spotify track id named in [key], or null. */
    fun spotifyIdOf(key: String): String? = SPOTIFY_ID.find(key)?.groupValues?.get(1)

    /** Whether the main thread is told what the cache holds, and need not wait for it (see [MainThreadCache]). */
    val isKnownOnMain: Boolean get() = mirror.ready

    /** Contiguous bytes cached from the start of [key]. */
    fun cachedPrefixBytes(context: Context, key: String): Long =
        runCatching { cache(context).getCachedLength(key, 0L, Long.MAX_VALUE).coerceAtLeast(0L) }.getOrDefault(0L)

    /** The total length recorded for [key], or -1 when unknown. */
    fun contentLength(context: Context, key: String): Long =
        runCatching { ContentMetadata.getContentLength(cache(context).getContentMetadata(key)) }.getOrDefault(-1L)

    /** True when every byte of [key] is cached. */
    fun isFullyCached(context: Context, key: String): Boolean {
        val length = contentLength(context, key)
        return length > 0L && cachedPrefixBytes(context, key) >= length
    }

    /**
     * True when the cached bytes of [key] were written by a non-seekable pipe stream and no
     * later seekable stream has supplied the file length. A new play of such a source always
     * starts at the first byte, so a partial copy is not enough for an instant start.
     */
    fun isPipeOnly(context: Context, key: String): Boolean = runCatching {
        cache(context).getContentMetadata(key).get(META_PIPE_ONLY, "") == "1"
    }.getOrDefault(false)

    /**
     * True when [key] can start a song at once: the copy is complete, or enough of its opening
     * is cached from a seekable source that can supply the rest when playback reaches it.
     */
    fun hasInstantStart(context: Context, key: String): Boolean =
        isFullyCached(context, key) ||
            (!isPipeOnly(context, key) && cachedPrefixBytes(context, key) >= INSTANT_START_BYTES)

    /**
     * True when the cached opening of [track] from the extension [providerId] plays for at least
     * [OPENING_MS]. Playback asks the extension for the rest as soon as the song starts, so an
     * opening of this length bridges the answer.
     */
    fun holdsOpening(context: Context, providerId: String, track: TrackDescriptor): Boolean {
        val id = track.spotifyTrackId?.takeIf { it.length == 22 } ?: return false
        if (!isSpotifyPlaybackCacheEnabled(context)) return false
        val tier = track.preferredQuality
        val key = extensionKey(providerId, tier, "spotify:track:$id", externalAssetKey(providerId, tier, id))
        if (!hasInstantStart(context, key)) return false
        val length = contentLength(context, key)
        return length > 0L && track.durationMs > 0L &&
            cachedPrefixBytes(context, key) * track.durationMs >= length * minOf(OPENING_MS, track.durationMs)
    }

    /** Returns Spotify track IDs that currently have a complete cached stream on disk. */
    fun completeSpotifyTrackIds(context: Context): Set<String> {
        val cache = runCatching { cache(context) }.getOrNull() ?: return emptySet()
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        val out = HashSet<String>()
        for (key in keys) {
            if (!key.startsWith("extension|")) continue
            val id = spotifyIdOf(key) ?: continue
            if (id !in out && isFullyCached(context, key)) {
                out.add(id)
            }
        }
        return out
    }

    /** Records the total length of [key] when it was learned outside the cache. */
    fun recordContentLength(context: Context, key: String, length: Long) {
        recordStreamMetadata(context, key, length)
    }

    /**
     * Records total length and audio stream attributes in SimpleCache metadata for restart reuse.
     * [pipeOnly] marks a copy written by a non-seekable pipe stream (true) or clears that mark
     * when a seekable stream supplies the same file (false); null leaves the mark unchanged.
     */
    fun recordStreamMetadata(
        context: Context,
        key: String,
        length: Long,
        mimeType: String? = null,
        qualityLabel: String? = null,
        container: String? = null,
        pipeOnly: Boolean? = null,
    ) {
        val hasExtras = !mimeType.isNullOrBlank() || !qualityLabel.isNullOrBlank() ||
            !container.isNullOrBlank() || pipeOnly != null
        if (length <= 0L && !hasExtras) return
        runCatching {
            val cache = cache(context)
            val meta = cache.getContentMetadata(key)
            val mutations = ContentMetadataMutations()
            var changed = false
            if (length > 0L && ContentMetadata.getContentLength(meta) != length) {
                ContentMetadataMutations.setContentLength(mutations, length)
                changed = true
            }
            if (!mimeType.isNullOrBlank() && meta.get(META_MIME, "") != mimeType) {
                mutations.set(META_MIME, mimeType)
                changed = true
            }
            if (!qualityLabel.isNullOrBlank() && meta.get(META_QUALITY, "") != qualityLabel) {
                mutations.set(META_QUALITY, qualityLabel)
                changed = true
            }
            if (!container.isNullOrBlank() && meta.get(META_CONTAINER, "") != container) {
                mutations.set(META_CONTAINER, container)
                changed = true
            }
            if (pipeOnly != null) {
                val marked = meta.get(META_PIPE_ONLY, "") == "1"
                if (marked != pipeOnly) {
                    if (pipeOnly) mutations.set(META_PIPE_ONLY, "1") else mutations.remove(META_PIPE_ONLY)
                    changed = true
                }
            }
            if (changed) {
                cache.applyContentMetadataMutations(key, mutations)
            }
        }
    }

    /** Returns persisted MIME type recorded for [key], or null. */
    fun streamMimeType(context: Context, key: String): String? =
        runCatching { cache(context).getContentMetadata(key).get(META_MIME, "")?.takeIf { it.isNotBlank() } }.getOrNull()

    /** Returns persisted quality label recorded for [key], or null. */
    fun streamQualityLabel(context: Context, key: String): String? =
        runCatching { cache(context).getContentMetadata(key).get(META_QUALITY, "")?.takeIf { it.isNotBlank() } }.getOrNull()

    /** Returns persisted container format recorded for [key], or null. */
    fun streamContainer(context: Context, key: String): String? =
        runCatching { cache(context).getContentMetadata(key).get(META_CONTAINER, "")?.takeIf { it.isNotBlank() } }.getOrNull()

    /**
     * Removes redundant unprotected cache entries for [spotifyTrackId] from other providers or
     * quality tiers once [keepKey] holds a complete copy on disk. Entries that a player reads
     * (protected or held, see [hold]) stay.
     */
    fun evictDuplicateProviders(context: Context, spotifyTrackId: String?, keepKey: String) {
        val id = spotifyTrackId?.takeIf { it.length == 22 } ?: return
        val cache = runCatching { cache(context) }.getOrNull() ?: return
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        var removed = 0
        for (key in keys) {
            if (key == keepKey || !key.startsWith("extension|")) continue
            if (spotifyIdOf(key) != id) continue
            // Only the entries themselves count here: a protected track keeps its other copies
            // out of trimming, not out of this duplicate removal.
            if (removeCopy(context, key)) removed++
        }
        if (removed > 0) {
            Log.i(TAG, "removed $removed duplicate cached copies for track=$id")
        }
    }

    /**
     * Decides whether a stream of [streamLength] bytes may be cached under [key]. Different
     * lengths mean a different file, and mixing its bytes with the cached ones would corrupt
     * playback, so a copy of another length is removed first (see [removeCopy]). While that copy
     * is in use (a player holds or protects it) it stays, and false is returned: the caller then
     * does not write the stream under [key]. True when the stream may be written there.
     */
    fun admitStream(context: Context, key: String, streamLength: Long): Boolean {
        if (streamLength <= 0L) return true
        val known = contentLength(context, key)
        if (known <= 0L || known == streamLength) return true
        if (removeCopy(context, key, expectedLength = known)) {
            Log.w(TAG, "cached copy of $key has length $known, stream has $streamLength; removed it")
            return true
        }
        // The other copy may have gone or been replaced by one of this length meanwhile.
        val now = contentLength(context, key)
        if (now <= 0L || now == streamLength) return true
        Log.w(TAG, "cached copy of $key has length $known and is in use; the stream of length $streamLength is not cached under it")
        return false
    }

    /**
     * The one way to remove a single cached copy outside the size trim (duplicate copies, a
     * file that changed, a copy found wrong after an error, Settings). The key is claimed under
     * [holdLock] first; the claim fails while a player holds or protects the key, or another
     * removal has it, and with [trackProtection] also while its track is protected (see
     * [protectTracks]). Once claimed, the copy is checked again: with [expectedLength] its
     * recorded length must still be that length, so a replacement written under the key since
     * the caller decided stays. The spans are then removed outside the lock, so no hold waits
     * for the deletion; a hold taken meanwhile reports the removal (see [hold]). Returns true
     * when the copy was removed.
     */
    fun removeCopy(context: Context, key: String, expectedLength: Long = -1L, trackProtection: Boolean = false): Boolean {
        val cache = runCatching { cache(context) }.getOrNull() ?: return false
        val claimed = holdLock.withLock {
            val inUse = if (trackProtection) isProtectedKey(key) else key in protectedKeys || isHeld(key)
            if (inUse || key in removing) false else removing.add(key)
        }
        if (!claimed) return false
        return try {
            beforeDuplicateRemoval?.invoke(key)
            if (expectedLength > 0L && contentLength(context, key) != expectedLength) {
                false
            } else {
                forgetEarlierCopy(key)
                runCatching { cache.removeResource(key); true }.getOrDefault(false)
            }
        } finally {
            holdLock.withLock { removing.remove(key) }
        }
    }

    // ------------------------------------------------------------------------------------
    // Protection
    // ------------------------------------------------------------------------------------

    /**
     * Keeps [key] from eviction until [release] is called with it. Returns false when a duplicate
     * copy under [key] is being removed right now, so its cached bytes cannot be relied on.
     */
    fun protect(key: String?): Boolean {
        if (key.isNullOrBlank()) return true
        return holdLock.withLock {
            protectedKeys.add(key)
            key !in removing
        }
    }

    fun release(key: String?) {
        if (!key.isNullOrBlank()) protectedKeys.remove(key)
    }

    /**
     * Keeps [key] from eviction for [owner] (the active player route or a prepared standby)
     * until [drop] is called for [owner] or [owner] holds another key; a null [key] ends the
     * owner's hold. A key stays protected while any owner holds it, so two owners that share a
     * key (the same song in two queue rows) never end each other's protection.
     *
     * The hold never waits. It returns false when a duplicate copy under [key] is being removed
     * right now (see [evictDuplicateProviders]): the hold is taken, but the key's cached bytes
     * cannot be relied on, so the caller does not play from them alone. Returns true otherwise,
     * and for a null [key].
     */
    fun hold(owner: Any, key: String?): Boolean {
        return holdLock.withLock {
            if (key.isNullOrBlank()) {
                holders.remove(owner)
                true
            } else {
                holders[owner] = key
                (key !in removing).also { free ->
                    if (!free) Log.w(TAG, "hold of $key taken while its duplicate copy is being removed")
                }
            }
        }
    }

    /** Ends the hold of [owner]. Calling it again, or for an owner without a hold, does nothing. */
    fun drop(owner: Any?) {
        if (owner != null) holders.remove(owner)
    }

    /** Whether any owner holds [key] (see [hold]). */
    fun isHeld(key: String): Boolean = holders.containsValue(key)

    /**
     * Keeps every cached copy of the songs in [spotifyIds] from eviction for [forMs], for the
     * song playing now and the next songs in the queue.
     */
    fun protectTracks(spotifyIds: Collection<String>, forMs: Long = 45 * 60_000L) {
        val until = System.currentTimeMillis() + forMs
        for (id in spotifyIds) if (id.isNotBlank()) protectedTracks[id] = until
    }

    /**
     * Claims [key] for removal by the size trim, which calls it inside the cache's lock right
     * before removing the key's spans: false when a player holds or protects the key or another
     * removal has it. A hold taken until [finishTrim] reports the removal (see [hold]).
     */
    private fun claimForTrim(key: String): Boolean = holdLock.withLock {
        if (isProtectedKey(key) || key in removing) false else removing.add(key)
    }

    /** Ends the claim [claimForTrim] made for [key]. */
    private fun finishTrim(key: String) {
        forgetEarlierCopy(key)
        holdLock.withLock { removing.remove(key) }
    }

    private fun isProtectedKey(key: String): Boolean {
        if (key in protectedKeys || holders.containsValue(key)) return true
        val id = spotifyIdOf(key) ?: return false
        val until = protectedTracks[id] ?: return false
        if (System.currentTimeMillis() < until) return true
        protectedTracks.remove(id, until)
        return false
    }

    // ------------------------------------------------------------------------------------
    // Limit, usage and cleanup
    // ------------------------------------------------------------------------------------

    /** Cache usage for Settings. */
    data class Usage(val mediaBytes: Long, val introBytes: Long, val copyBytes: Long, val songs: Int) {
        val totalBytes: Long get() = mediaBytes + introBytes + copyBytes
    }

    fun usage(context: Context): Usage {
        val app = context.applicationContext
        val cache = cache(app)
        val copyDir = copyFolder(app)
        val copySongs = copyDir.listFiles(::isCopyFile)?.size ?: 0
        return Usage(
            mediaBytes = runCatching { cache.cacheSpace }.getOrDefault(0L),
            introBytes = folderBytes(introFolder(app)),
            copyBytes = folderBytes(copyDir),
            songs = runCatching { cache.keys.size }.getOrDefault(0) + copySongs,
        )
    }

    /** Applies a changed limit: recomputes the budget and trims the cache if needed. */
    fun onLimitChanged(context: Context) {
        val app = context.applicationContext
        worker.execute { runCatching { sweep(app, full = true) } }
    }

    /** The bytes the cached songs may use, from the last sweep (see [CacheSettings.songBudgetBytes]). */
    fun songBudgetBytes(context: Context): Long = CacheSettings.songBudgetBytes(context)

    /**
     * Brings everything the app stores under the storage limit. [StorageBudget.enforce] first
     * removes old temporary files and holds the image and web caches to their shares; the cached
     * songs then get what the limit leaves after every other group. Playback copies are removed
     * lowest score first when they take more than their share of that budget; the media cache is
     * then trimmed by its evictor to what remains. [full] asks for every folder to be measured
     * again (see [StorageBudget.enforce]).
     */
    fun sweep(context: Context, full: Boolean = false) {
        val app = context.applicationContext
        val cache = cache(app)
        val media = runCatching { cache.cacheSpace }.getOrDefault(0L)
        var intros = folderBytes(introFolder(app))
        var copies = folderBytes(copyFolder(app))
        val songs = media + intros + copies
        val breakdown = StorageBudget.enforce(app, CacheSettings.limitBytes(app), songs, full)
        val outside = (breakdown.total - songs).coerceAtLeast(0L)
        if (CacheSettings.isAutomatic(app)) CacheSettings.refreshAutomaticLimit(app, songs, outside)
        val limit = CacheSettings.effectiveLimitBytes(app, breakdown.total)
        val budget = StorageBudget.songBudget(limit, outside)
        limitCache = budget
        CacheSettings.recordSongBudget(app, budget)
        // Playback copies come from a rate-limited source and are the most expensive songs to
        // fetch again, so they may use up to 60 % of the budget and are trimmed last.
        val copyBudget = (budget * 0.6).toLong()
        // Copies are trimmed only beyond their share; the media cache gives way to them first.
        if (copies > copyBudget) {
            copies -= trimCopies(app, copies - copyBudget)
        }
        if (intros > 0L && budget < intros) {
            intros -= trimIntros(app, intros - budget)
        }
        externalBytes = intros + copies
        runCatching { instance?.let { evictor?.trim(it) } }
        Log.i(
            TAG,
            "sweep: media=${CacheSettings.format(runCatching { cache.cacheSpace }.getOrDefault(0L))} " +
                "intros=${CacheSettings.format(intros)} copies=${CacheSettings.format(copies)} " +
                "songBudget=${CacheSettings.format(budget)} outside=${CacheSettings.format(outside)} " +
                "limit=${CacheSettings.format(limit)} " +
                StorageBudget.Group.values().filter { breakdown[it] > 0L }
                    .joinToString(" ") { "${it.name.lowercase()}=${CacheSettings.format(breakdown[it])}" },
        )
    }

    /**
     * Removes extension intro files, oldest first, until [excessBytes] are freed. Used only when
     * the song budget is smaller than the intros alone, so the limit holds even then.
     */
    private fun trimIntros(context: Context, excessBytes: Long): Long {
        var freed = 0L
        val cutoff = System.currentTimeMillis() - 5 * 60_000L
        introFolder(context).listFiles()?.filter { it.isFile && it.lastModified() < cutoff }
            ?.sortedBy { it.lastModified() }
            ?.forEach { file ->
                if (freed >= excessBytes) return@forEach
                val size = file.length()
                if (file.delete()) freed += size
            }
        if (freed > 0L) Log.i(TAG, "removed ${CacheSettings.format(freed)} of extension intros")
        return freed
    }

    /** Schedules [sweep] after [delayMs], coalescing repeated requests. */
    fun scheduleSweep(delayMs: Long = 30_000L) {
        val app = appContext ?: return
        if (!sweepScheduled.compareAndSet(false, true)) return
        runCatching {
            worker.schedule({
                sweepScheduled.set(false)
                runCatching { sweep(app) }
            }, delayMs, TimeUnit.MILLISECONDS)
        }.onFailure { sweepScheduled.set(false) }
    }

    /**
     * Removes every cached song that is not playing or about to play. Downloads are untouched.
     * When [forgetHistory] is true the listening history the cache learns from is cleared too.
     */
    fun clear(context: Context, forgetHistory: Boolean) {
        val app = context.applicationContext
        val cache = cache(app)
        for (key in runCatching { cache.keys.toList() }.getOrDefault(emptyList())) {
            removeCopy(app, key, trackProtection = true)
        }
        introFolder(app).listFiles()?.forEach { file -> if (file.name.endsWith(".intro")) file.delete() }
        val cutoff = System.currentTimeMillis() - 5 * 60_000L
        copyFolder(app).listFiles()?.forEach { file ->
            if (isCopyFile(file) && file.lastModified() < cutoff) file.delete()
        }
        if (forgetHistory) ListeningSignals.clear()
        PredictiveCache.cancelAll()
        externalBytes = folderBytes(introFolder(app)) + folderBytes(copyFolder(app))
        notifyCacheUpdated()
        Log.i(TAG, "cleared playback cache (history cleared=$forgetHistory)")
    }

    private fun trimCopies(context: Context, excessBytes: Long): Long {
        if (excessBytes <= 0L) return 0L
        val now = System.currentTimeMillis()
        val files = copyFolder(context).listFiles(::isCopyFile).orEmpty()
        val ranked = files
            // A copy written in the last half hour may still be in use.
            .filter { now - it.lastModified() > 30 * 60_000L }
            .map { file ->
                val songId = copySongId(file.name)
                val spotifyId = runCatching { getSpotifyCachedInfo(context, songId)?.song?.spotifyTrackId }.getOrNull().orEmpty()
                val protected = spotifyId.isNotBlank() && (protectedTracks[spotifyId] ?: 0L) > now
                // Fetching a copy again needs a rate-limited license request, so every copy keeps a
                // base value well above an unplayed song and its listening score counts double.
                val value = COPY_BASE_VALUE + if (spotifyId.isBlank()) 0.0 else 2.0 * ListeningSignals.affinity(spotifyId, now)
                Triple(file, value, protected)
            }
            .filterNot { it.third }
            .sortedBy { it.second / (it.first.length().toDouble() / SmartCacheEvictor.MB).coerceAtLeast(1.0) }
        var freed = 0L
        for ((file, _, _) in ranked) {
            if (freed >= excessBytes) break
            val size = file.length()
            if (file.delete()) freed += size
        }
        if (freed > 0L) Log.i(TAG, "removed ${CacheSettings.format(freed)} of playback copies")
        return freed
    }

    private const val COPY_BASE_VALUE = 3.0
    private const val META_MIME = "spotishit_mime"
    private const val META_QUALITY = "spotishit_quality"
    private const val META_CONTAINER = "spotishit_container"
    private const val META_PIPE_ONLY = "spotishit_pipe_only"

    internal fun isCopyFile(file: File): Boolean =
        file.isFile && (file.name.endsWith(".wav") || file.name.endsWith(".m4a"))

    internal fun copySongId(fileName: String): String =
        fileName.removeSuffix(".wav").removeSuffix(".m4a")

    private fun introFolder(context: Context) = File(context.cacheDir, "ext-intros")

    private fun copyFolder(context: Context) = File(context.noBackupFilesDir, "spotify_playback_cache")

    private fun folderBytes(folder: File): Long =
        folder.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
}
