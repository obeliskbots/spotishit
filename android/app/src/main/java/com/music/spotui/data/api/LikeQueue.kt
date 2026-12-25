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
package com.music.spotui.data.api

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.threads.Workers
import com.music.spotui.update.NetworkBannerState
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask

/**
 * The latest liked state the listener chose for one track in one account, waiting to be sent.
 *
 * [account] is the stable key of the session that was signed in at the tap (the session cookie
 * hash, `HomeCache.accountOwner`); it never changes afterwards. [liked] is the wanted state.
 * [waits] counts the tries that could not reach the library and [nextAt] is the earliest time of
 * the next try; both only space out tries and never decide which choice wins. [madeAt] is the
 * time of the latest tap. [before] is the state the heart showed before the first tap of the run
 * of taps this entry holds (null for an entry moved from an earlier build); after a refusal the
 * heart shows it again, because the library still holds it. [song] is the row Liked Songs shows for
 * a like that waits; null when the tap did not name it.
 */
data class LikeEntry(
    val account: String,
    val trackId: String,
    val songId: String,
    val liked: Boolean,
    val waits: Int = 0,
    val nextAt: Long = 0L,
    val madeAt: Long = 0L,
    val before: Boolean? = null,
    val song: SongsModel? = null,
)

/**
 * The store of like changes and the worker that sends them to the library.
 *
 * The store holds one entry per account and track with only the latest wanted state (see
 * [LikeEntry]). Every like change, made online or offline, takes the same way: it is written to the
 * store by one writer thread, in the order of the taps, and the heart shows it at once (see
 * [put]). A newer tap of the same track replaces the entry; there are no revisions and no
 * cancellation of opposite changes, so the store always holds the listener's last choice.
 *
 * One worker sends the entries of the signed-in account, one at a time (see [runPass]). After a
 * send it reads the entry again: when the wanted state changed meanwhile, the new state is sent
 * next; otherwise the entry is removed after a confirmation or a refusal, or waits after a try
 * that could not reach the library. Sending a state the library already holds has no effect, so
 * a send repeated after a restart or an account change is harmless. Entries of other accounts
 * wait until their account is signed in again; a Log out removes them before the session is
 * cleared (see [forgetAccount]).
 */
object LikeQueue {

    private const val TAG = "LikeQueue"
    private const val PREFS = "spotishit_like_queue"
    private const val KEY = "entries"

    /** Set in the same write as the entries moved from the earlier queue (see [migrate]); kept for good. */
    private const val IMPORTED = "imported"

    /** When each session with waiting entries was last signed in, by session key (see [noteActive]). */
    private const val SEEN = "seen"

    /** The preference file and keys of the queue of earlier test builds, read by [migrate]. */
    private const val OLD_PREFS = "spotishit_offline_likes"
    private const val OLD_KEY = "queue"
    private const val OLD_IDS = "identities"

    /** The session that changes without an owner go to, written before the first import attempt. */
    private const val OLD_ASSIGNED = "assigned_owner"

    /** Wait after the first try that could not reach the library; it doubles after each one. */
    internal const val FIRST_WAIT_MS = 30_000L

    /** Longest wait between tries that could not reach the library. */
    internal const val MAX_WAIT_MS = 10L * 60L * 1000L

    /** Entries of a session that has not been signed in for this long are dropped. */
    internal const val KEEP_OTHER_MS = 30L * 24L * 60L * 60L * 1000L

    /** The signed-in session's last activity is written at most this often while it stays signed in. */
    private const val SEEN_STEP_MS = 60L * 60L * 1000L

    /** Shortest pause of the worker between two passes while entries wait. */
    private const val MIN_PASS_GAP_MS = 1_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val passing = Mutex()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)

    /** The entries as last read or changed, in insertion order; guarded by [lock]. */
    private var cached: LinkedHashMap<String, LikeEntry>? = null

    /** The last activity of sessions with waiting entries, as last read or changed; guarded by [lock]. */
    private var cachedSeen: HashMap<String, Long>? = null

    /**
     * A number for each track's latest stored tap, by store key; guarded by [lock]. A result is
     * shown only while the number it was settled with is still the latest (see [latestTap]).
     */
    private val tapNumbers = HashMap<String, Long>()
    private var tapCounter = 0L

    /**
     * The state the library answered for a track whose entry was removed, by store key, until the
     * heart showed it ([answerShown]) or a new tap of the track started a new run of taps; guarded
     * by [lock]. Such a tap may have been made before the heart showed the answer, so the new
     * entry takes this state as its state before the run instead of the heart's (M51).
     */
    private val answered = HashMap<String, Boolean>()

    /**
     * Sessions being logged out, with the account data generation of the Log out: a tap read
     * under that generation or an earlier one is not stored (see [forgetAccount]).
     */
    private val closing = ConcurrentHashMap<String, Long>()

    /** True once the earlier queue was moved, or there was none (see [ensureImported]). */
    @Volatile private var importDone = false

    /** The session signed in at start; changes without an owner go to it (see [migrate]). */
    @Volatile internal var startOwner = ""

    /** The session the worker last saw signed in, so its last activity is kept at an account change. */
    @Volatile private var activeOwner = ""

    /** Writes taps, one at a time and in the order of the taps (see [put]). */
    internal var writer: Executor = Workers.single("spotishit-like-queue")

    /** The clock of waits; tests replace it. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    /** The preference file of the store; tests replace it to make a write fail. */
    @Volatile internal var preferences: (Context) -> SharedPreferences =
        { it.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** The preference file of the earlier queue; tests replace it to make its cleanup fail. */
    @Volatile internal var oldPreferences: (Context) -> SharedPreferences =
        { it.applicationContext.getSharedPreferences(OLD_PREFS, Context.MODE_PRIVATE) }

    @Volatile private var started = false

    /**
     * False while tests drive passes themselves, so a worker started by an earlier test's
     * application does not send entries in between.
     */
    @Volatile internal var workerEnabled = true

    /** What happened to one entry that was handed to the library. */
    enum class Outcome {
        /** The library confirmed the state for the entry's account. */
        SENT,
        /** The library answered that it does not accept the request. */
        REFUSED,
        /** The library could not be reached (no connection, no token, a time-out, a server or temporary error, a request limit). */
        RETRY,
        /** Another account signed in, so the answer cannot be attributed to the entry's account. */
        NOT_SENT,
    }

    /**
     * Outcome of one pass: the entries [sent] and [refused] for the account, and [left] entries
     * of that account still waiting, the first of them due at [nextAt] (0 when none waits).
     */
    data class PassResult(val sent: List<LikeEntry>, val refused: List<LikeEntry>, val left: Int, val nextAt: Long = 0L)

    /**
     * Moves the entries of earlier test builds into the store and starts the worker. The account
     * signed in now is read here, before anything else can change the session. Safe to call more
     * than once.
     */
    @JvmStatic
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val owner = runCatching { HomeCache.accountOwner(app) }.getOrDefault("")
        startOwner = owner
        activeOwner = owner
        // An account change (sign-in, sign-out, switch) runs the retire listeners.
        HomeCache.addRetireListener(Runnable { accountChanged(app) })
        SpotifySync.start()
        writer.execute {
            runCatching { migrate(app, owner) }.onFailure { Log.w(TAG, "earlier queue not moved", it) }
            noteActive(app, owner, force = true)
        }
        scope.launch { work(app) }
        scope.launch {
            NetworkNoticeStore.state.map { isOffline(it) }.distinctUntilChanged().collect { offline -> if (!offline) wake() }
        }
        wake()
    }

    /**
     * After an account change: the session that was signed in until now was active until now, so
     * its waiting entries are kept for [KEEP_OTHER_MS] from now (M48). Then the worker looks at
     * the store for the session signed in now.
     */
    private fun accountChanged(app: Context) {
        val previous = activeOwner
        activeOwner = runCatching { HomeCache.accountOwner(app) }.getOrDefault("")
        if (previous.isNotBlank() && previous != activeOwner) writer.execute { noteActive(app, previous, force = true) }
        wake()
    }

    /** Asks the worker to look at the store again. */
    fun wake() {
        wakeups.trySend(Unit)
    }

    /** True when the phone has no usable connection; the worker then waits for it. */
    fun offline(): Boolean = isOffline(NetworkNoticeStore.state.value)

    internal fun isOffline(state: NetworkBannerState): Boolean = state.offline || state.state == NetworkState.OFFLINE

    /**
     * Writes the wanted state [liked] of [trackId] for [account] on the writer thread, after the
     * taps before it, and then runs [after] on that thread with whether it was written to disk and
     * the state the store holds for the track afterwards (null when it holds none). A newer tap
     * replaces the entry; a changed state is due at once, while a repeated state keeps the wait of
     * the entry it replaces. [before] is the state the heart showed before this tap; it is kept
     * only when no entry of the track waits, because then this tap starts a new run of taps.
     * [generation] is the account data generation the tap was made under; a tap of a session that
     * is being logged out under that generation is not stored. When the write fails, the store is
     * left as it was.
     */
    fun put(
        context: Context,
        account: String,
        songId: String,
        trackId: String,
        liked: Boolean,
        before: Boolean?,
        generation: Long,
        song: SongsModel? = null,
        after: (stored: Boolean, durable: Boolean?) -> Unit,
    ) {
        writer.execute {
            val (stored, durable) = admit(context, account, songId, trackId, liked, before, generation, song)
            runCatching { after(stored, durable) }.onFailure { Log.w(TAG, "after storing a change", it) }
        }
    }

    /** The part of [put] that runs on the writer thread; see there. */
    internal fun admit(
        context: Context,
        account: String,
        songId: String,
        trackId: String,
        liked: Boolean,
        before: Boolean? = null,
        generation: Long = Long.MAX_VALUE,
        song: SongsModel? = null,
    ): Pair<Boolean, Boolean?> {
        if (account.isBlank() || trackId.isBlank()) return false to null
        val result = synchronized(lock) {
            val entries = read(context)
            val key = key(account, trackId)
            val existing = entries[key]
            val closedAt = closing[account]
            if (closedAt != null && generation <= closedAt) {
                // A tap made before this session's Log out; its entries were removed or are being removed.
                return@synchronized false to existing?.liked
            }
            val entry = when {
                existing != null && existing.liked == liked -> existing.copy(songId = songId, madeAt = clock())
                // A changed choice within the same run of taps keeps the state from before the run.
                existing != null -> LikeEntry(account, trackId, songId, liked, madeAt = clock(), before = existing.before)
                else -> LikeEntry(account, trackId, songId, liked, madeAt = clock(), before = answered[key] ?: before)
            }.copy(song = song?.copy(addedAt = clock()))
            val next = LinkedHashMap(entries).apply {
                remove(key)
                put(key, entry)
            }
            if (write(context, next)) {
                tapNumbers[key] = ++tapCounter
                answered.remove(key)
                true to liked
            } else {
                false to existing?.liked
            }
        }
        if (result.first) wake()
        return result
    }

    /**
     * The number of the latest stored tap of [trackId] for [account], or 0 when none was stored in
     * this process. A result settled with a number that is no longer the latest belongs to an
     * older decision and is not shown.
     */
    fun latestTap(account: String, trackId: String): Long = synchronized(lock) { tapNumbers[key(account, trackId)] ?: 0L }

    /** Forgets the library's answer for [trackId] of [account] once the heart showed it (see [answered]). */
    fun answerShown(account: String, trackId: String, number: Long) {
        synchronized(lock) {
            val key = key(account, trackId)
            if ((tapNumbers[key] ?: 0L) == number) answered.remove(key)
        }
    }

    /** The wanted states of [account]'s entries, by local song id. */
    fun wanted(context: Context, account: String): Map<String, Boolean> = synchronized(lock) {
        read(context).values.filter { it.account == account }.associate { it.songId to it.liked }
    }

    /** Every entry, for every account, in the order they were last changed. */
    fun entries(context: Context): List<LikeEntry> = synchronized(lock) { read(context).values.toList() }

    /** How many entries wait, for every account. */
    @JvmStatic
    fun count(context: Context): Int = synchronized(lock) { read(context).size }

    /**
     * Removes the entries of [account] for a Log out of that session, and returns whether they are
     * gone from disk. Called before the session is cleared and waits for the writer, so a Log out
     * whose removal could not be written can be abandoned with the session and its entries
     * unchanged (M49). A tap of that session under [generation] or an earlier one is not stored
     * from now on, so a tap that reached the writer after the removal does not bring an entry
     * back; taps after the session signed in again run under a later generation.
     */
    fun forgetAccount(context: Context, account: String, generation: Long): Boolean {
        if (account.isBlank()) return true
        closing[account] = generation
        val removal = FutureTask { removeAccount(context, account) }
        writer.execute(removal)
        val removed = runCatching { removal.get() }.getOrDefault(false)
        if (!removed) closing.remove(account, generation)
        return removed
    }

    /** The part of [forgetAccount] that runs on the writer thread. */
    private fun removeAccount(context: Context, account: String): Boolean = synchronized(lock) {
        val entries = read(context)
        val seen = readSeen(context)
        if (entries.values.none { it.account == account } && !seen.containsKey(account)) return@synchronized true
        val kept = LinkedHashMap(entries.filterValues { it.account != account })
        val written = write(context, kept, HashMap(seen).apply { remove(account) })
        if (written) {
            tapNumbers.keys.removeAll { it.startsWith("$account\n") }
            answered.keys.removeAll { it.startsWith("$account\n") }
            Log.i(TAG, "like changes of a session that logs out were removed")
        } else {
            Log.w(TAG, "like changes of a session that logs out could not be removed; the Log out is not made")
        }
        written
    }

    /**
     * Sends the entries of the session [account] through [send], one at a time and oldest first,
     * skipping those whose next try is not due. A pass stops when the phone goes offline,
     * [current] turns false (another account signed in), a send returns [Outcome.RETRY] or
     * [Outcome.NOT_SENT], or no due entry is left. After each send the entry is read again under
     * the store's lock: when its wanted state changed meanwhile, it is left for the next send;
     * otherwise [Outcome.SENT] and [Outcome.REFUSED] remove it and [Outcome.RETRY] makes it wait
     * [FIRST_WAIT_MS], twice as long after each further such try, up to [MAX_WAIT_MS]. Entries
     * of other accounts are left as they are. Each removed entry is handed to [settled] at once,
     * in the order of the sends, with its outcome and the number of the track's latest tap when
     * it was removed (see [latestTap]).
     */
    suspend fun runPass(
        context: Context,
        account: String,
        send: suspend (LikeEntry) -> Outcome,
        current: () -> Boolean = { true },
        settled: (LikeEntry, Outcome, Long) -> Unit = { _, _, _ -> },
    ): PassResult = passing.withLock {
        val sent = ArrayList<LikeEntry>()
        val refused = ArrayList<LikeEntry>()
        if (account.isNotBlank()) {
            while (!offline() && current()) {
                val now = clock()
                val entry = synchronized(lock) {
                    read(context).values.firstOrNull { it.account == account && isDue(it, now) }
                } ?: break
                val outcome = runCatching { send(entry) }.getOrDefault(Outcome.RETRY)
                var finished: Pair<LikeEntry, Long>? = null
                val stop = synchronized(lock) {
                    val entries = read(context)
                    val key = key(entry.account, entry.trackId)
                    val latest = entries[key]
                    when {
                        // Removed meanwhile (a Log out of that session).
                        latest == null -> outcome == Outcome.RETRY || outcome == Outcome.NOT_SENT
                        // The listener chose again while the request ran: the new state is sent next.
                        latest.liked != entry.liked -> outcome == Outcome.NOT_SENT
                        outcome == Outcome.SENT -> {
                            settle(context, LinkedHashMap(entries).apply { remove(key) })
                            answered[key] = latest.liked
                            sent += latest
                            finished = latest to (tapNumbers[key] ?: 0L)
                            false
                        }
                        outcome == Outcome.REFUSED -> {
                            settle(context, LinkedHashMap(entries).apply { remove(key) })
                            if (latest.before != null) answered[key] = latest.before else answered.remove(key)
                            refused += latest
                            finished = latest to (tapNumbers[key] ?: 0L)
                            false
                        }
                        outcome == Outcome.RETRY -> {
                            val waits = latest.waits + 1
                            val wait = (FIRST_WAIT_MS shl minOf(waits - 1, 10)).coerceAtMost(MAX_WAIT_MS)
                            settle(context, LinkedHashMap(entries).apply { put(key, latest.copy(waits = waits, nextAt = now + wait)) })
                            true
                        }
                        else -> true
                    }
                }
                finished?.let { (done, number) ->
                    runCatching { settled(done, outcome, number) }.onFailure { Log.w(TAG, "result of a send not applied", it) }
                }
                if (stop) break
            }
        }
        val mine = synchronized(lock) { read(context).values.filter { it.account == account } }
        PassResult(sent, refused, mine.size, mine.minOfOrNull { it.nextAt } ?: 0L)
    }

    /**
     * Sends the entries of the account signed in now. Each send checks that this account is still
     * the signed-in one, so a sign-in of another account stops the pass and the remaining entries
     * wait until their own account is signed in again. Nothing is sent before the earlier queue
     * was moved (see [ensureImported]). Returns null when no account is signed in.
     */
    internal suspend fun pass(app: Context): PassResult? {
        val account = HomeCache.scope(app)
        if (account.key.isBlank()) return null
        if (!ensureImported(app)) {
            val mine = synchronized(lock) { read(app).values.count { it.account == account.owner } }
            Log.w(TAG, "earlier queue not moved yet; nothing is sent until it is")
            return PassResult(emptyList(), emptyList(), mine.coerceAtLeast(1), clock() + FIRST_WAIT_MS)
        }
        val current = { HomeCache.isCurrent(app, account.key, account.generation) }
        activeOwner = account.owner
        noteActive(app, account.owner, force = false)
        dropOld(app, account.owner)
        SpotifySync.holdPending(app, entries(app).filter { it.account == account.owner }, account)
        val result = runPass(
            app,
            account.owner,
            send = { SpotifySync.sendQueuedLike(app, it, account) },
            current = current,
            settled = { entry, outcome, number -> SpotifySync.settled(app, entry, outcome, number, account) },
        )
        if (result.sent.isNotEmpty() || result.refused.isNotEmpty() || result.left > 0) {
            Log.i(TAG, "sent=${result.sent.size} refused=${result.refused.size} left=${result.left}")
        }
        SpotifySync.afterPass(app, result, account)
        return result
    }

    /**
     * Sends the signed-in account's entries after each wake-up. While entries wait and the phone
     * is online, another pass runs when the first of them is due, or sooner when woken.
     */
    private suspend fun work(app: Context) {
        for (signal in wakeups) {
            while (workerEnabled && !offline()) {
                val result = runCatching { pass(app) }.onFailure { Log.w(TAG, "pass failed", it) }.getOrNull() ?: break
                if (result.left == 0) break
                val wait = (result.nextAt - clock()).coerceIn(MIN_PASS_GAP_MS, MAX_WAIT_MS)
                withTimeoutOrNull(wait) { wakeups.receive() }
            }
        }
    }

    /**
     * Records that the session [account] is active now, when it has waiting entries. While it
     * stays signed in this is written at most once per [SEEN_STEP_MS]; at an account change and
     * at start it is written at once ([force]).
     */
    internal fun noteActive(context: Context, account: String, force: Boolean) {
        if (account.isBlank()) return
        synchronized(lock) {
            val entries = read(context)
            if (entries.values.none { it.account == account }) return
            val seen = readSeen(context)
            val now = clock()
            val last = seen[account]
            if (!force && last != null && now >= last && now - last < SEEN_STEP_MS) return
            write(context, entries, HashMap(seen).apply { put(account, now) })
        }
    }

    /**
     * Drops entries of sessions other than [signedIn] whose session was last active more than
     * [KEEP_OTHER_MS] ago: the later of its last tap and its last activity (M48).
     */
    internal fun dropOld(context: Context, signedIn: String) {
        synchronized(lock) {
            val entries = read(context)
            val seen = readSeen(context)
            val limit = clock() - KEEP_OTHER_MS
            val kept = entries.filterValues {
                it.account == signedIn || maxOf(it.madeAt, seen[it.account] ?: 0L) >= limit
            }
            if (kept.size == entries.size) return
            val accounts = kept.values.mapTo(HashSet()) { it.account }
            val keptSeen = HashMap(seen.filterKeys { it in accounts })
            if (write(context, LinkedHashMap(kept), keptSeen)) {
                Log.i(TAG, "${entries.size - kept.size} like changes of a session not signed in for 30 days were dropped")
            }
        }
    }

    /**
     * Moves the earlier queue in before anything is sent; returns true once it was moved or there
     * was none. A move that could not be written is tried again before the next pass.
     */
    private fun ensureImported(app: Context): Boolean {
        if (importDone) return true
        runCatching { migrate(app, startOwner) }.onFailure { Log.w(TAG, "earlier queue not moved", it) }
        return importDone
    }

    /**
     * Moves the entries of the queue of earlier test builds into the store, once, oldest first so
     * that a later change of a track replaces an earlier one (H36).
     *
     * - The entries and the marker [IMPORTED] are written in one commit, and the marker stays when
     *   the queue is empty later, so the earlier queue is never moved twice.
     * - An entry that this build already stores for the same session and track is newer than any
     *   change of an earlier build and is kept.
     * - A change stored under a session cookie hash keeps it. A change stored under a Spotify user
     *   id goes to the session hash that the old identity record names for that user, preferring
     *   the session the changes without an owner go to; a change without an owner goes to the
     *   session signed in at the first attempt ([startOwner]), which is written to the old file
     *   before that attempt and used by every later attempt. Others are dropped.
     * - The old file is cleared after the marker was written; when that fails it is tried again at
     *   each start on its own.
     */
    internal fun migrate(context: Context, startOwner: String) {
        val old = oldPreferences(context)
        synchronized(lock) {
            if (preferences(context).getBoolean(IMPORTED, false)) {
                importDone = true
            } else {
                val raw = old.getString(OLD_KEY, null)
                if (raw == null) {
                    importDone = true
                    return
                }
                val assigned = old.getString(OLD_ASSIGNED, null) ?: run {
                    if (!runCatching { old.edit().putString(OLD_ASSIGNED, startOwner).commit() }.getOrDefault(false)) {
                        Log.w(TAG, "earlier queue could not be moved; it is tried again before the next send")
                        return
                    }
                    startOwner
                }
                val ids = old.getString(OLD_IDS, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
                val rows = runCatching { JSONArray(raw) }.getOrNull() ?: JSONArray()
                val stored = read(context)
                val next = LinkedHashMap(stored)
                var dropped = 0
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val track = row.optString("track")
                    val song = row.optString("song")
                    if (track.isBlank() || song.isBlank()) continue
                    val owner = row.optString("owner")
                    val account = when {
                        owner.isBlank() -> assigned
                        owner.startsWith("u:") -> {
                            val userId = owner.removePrefix("u:")
                            if (assigned.isNotBlank() && ids.optString(assigned) == userId) assigned
                            else ids.keys().asSequence().lastOrNull { ids.optString(it) == userId }.orEmpty()
                        }
                        else -> owner
                    }
                    if (account.isBlank()) {
                        dropped++
                        continue
                    }
                    val key = key(account, track)
                    if (stored.containsKey(key)) continue
                    next.remove(key)
                    next[key] = LikeEntry(account, track, song, row.optBoolean("liked"), madeAt = clock())
                }
                if (!write(context, next, readSeen(context), imported = true)) {
                    Log.w(TAG, "earlier queue could not be moved; it is tried again before the next send")
                    return
                }
                importDone = true
                Log.i(TAG, "earlier queue moved: ${rows.length() - dropped} kept, $dropped without a known session dropped")
            }
        }
        if (old.contains(OLD_KEY) || old.contains(OLD_IDS) || old.contains(OLD_ASSIGNED)) {
            val cleared = runCatching { old.edit().remove(OLD_KEY).remove(OLD_IDS).remove(OLD_ASSIGNED).commit() }.getOrDefault(false)
            if (!cleared) Log.w(TAG, "earlier queue file could not be cleared; it is tried again at the next start")
        }
        wake()
    }

    private val songJson = Json { ignoreUnknownKeys = true }

    private fun key(account: String, trackId: String) = "$account\n$trackId"

    /**
     * True when [entry] may be tried at [now]: its wait ended, or it ends further ahead than any
     * wait this queue sets, which happens only when the clock was set back (for example after a
     * restart with another time); such an entry is tried at once instead of waiting days.
     */
    private fun isDue(entry: LikeEntry, now: Long): Boolean = entry.nextAt <= now || entry.nextAt - now > MAX_WAIT_MS

    internal fun encode(entries: Collection<LikeEntry>): String = JSONArray().apply {
        for (entry in entries) {
            val item = JSONObject()
                .put("account", entry.account)
                .put("track", entry.trackId)
                .put("song", entry.songId)
                .put("liked", entry.liked)
                .put("waits", entry.waits)
                .put("next", entry.nextAt)
                .put("made", entry.madeAt)
            entry.before?.let { item.put("before", it) }
            entry.song?.let { item.put("row", songJson.encodeToString(it)) }
            put(item)
        }
    }.toString()

    internal fun decode(raw: String?): LinkedHashMap<String, LikeEntry> {
        val result = LinkedHashMap<String, LikeEntry>()
        val array = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return result
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val account = item.optString("account")
            val track = item.optString("track")
            val song = item.optString("song")
            if (account.isBlank() || track.isBlank() || song.isBlank()) continue
            val before = if (item.has("before")) item.optBoolean("before") else null
            val entry = LikeEntry(account, track, song, item.optBoolean("liked"), item.optInt("waits"), item.optLong("next"), item.optLong("made"), before,
                item.optString("row").takeIf { it.isNotEmpty() }?.let { row -> runCatching { songJson.decodeFromString<SongsModel>(row) }.getOrNull() })
            result.remove(key(account, track))
            result[key(account, track)] = entry
        }
        return result
    }

    /**
     * Forgets what is kept in memory, as a new process would start, for tests that change the
     * preference files or simulate a restart.
     */
    internal fun forgetForTest() {
        synchronized(lock) {
            cached = null
            cachedSeen = null
            tapNumbers.clear()
            answered.clear()
        }
        closing.clear()
        importDone = false
    }

    /** The entries; the copy in memory once it was read. Called with [lock] held. */
    private fun read(context: Context): LinkedHashMap<String, LikeEntry> =
        cached ?: decode(preferences(context).getString(KEY, null)).also { cached = it }

    /** The last activity of sessions; the copy in memory once it was read. Called with [lock] held. */
    private fun readSeen(context: Context): HashMap<String, Long> =
        cachedSeen ?: HashMap<String, Long>().also { seen ->
            preferences(context).getString(SEEN, null)?.let { raw ->
                runCatching { JSONObject(raw) }.getOrNull()?.let { json ->
                    for (account in json.keys()) seen[account] = json.optLong(account)
                }
            }
            cachedSeen = seen
        }

    /**
     * Writes [entries] and [seen] to disk in one commit, with the import marker when [imported],
     * and returns whether they were written; the copies in memory follow only a successful write.
     * Called with [lock] held, never on the main thread.
     */
    private fun write(
        context: Context,
        entries: LinkedHashMap<String, LikeEntry>,
        seen: HashMap<String, Long> = readSeen(context),
        imported: Boolean = false,
    ): Boolean {
        val editor = preferences(context).edit()
        if (entries.isEmpty()) editor.remove(KEY) else editor.putString(KEY, encode(entries.values))
        if (seen.isEmpty()) editor.remove(SEEN) else editor.putString(SEEN, JSONObject(seen as Map<*, *>).toString())
        if (imported) editor.putBoolean(IMPORTED, true)
        val written = runCatching { editor.commit() }.getOrDefault(false)
        if (written) {
            cached = entries
            cachedSeen = seen
        }
        return written
    }

    /**
     * Records the result of a send. The copy in memory follows even when the disk write fails: the
     * entry then comes back after a restart and its state is sent once more, which the library
     * treats as no change. Called with [lock] held.
     */
    private fun settle(context: Context, entries: LinkedHashMap<String, LikeEntry>) {
        if (!write(context, entries)) {
            cached = entries
            Log.w(TAG, "result of a send could not be written; it is sent again after a restart")
        }
    }
}
