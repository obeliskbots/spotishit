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
package com.music.spotui.accounts

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.metrolist.spotify.SpotifyAuth
import com.music.spotui.data.api.SpotifyTokenProvider
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Additional Spotify accounts that extensions using the host's Spotify session can be given.
 *
 * The primary account keeps the library, playlists and browsing. Accounts added here are offered
 * only to extensions that declare `"hostAccounts": ["spotify"]`. Each extension keeps using one
 * account until that account is rate limited for it; the extension is then moved to another
 * account that is not waiting, and the rate-limited account is left alone for the time the
 * service asked for. The primary account can be left out of this rotation.
 *
 * With the spread setting, tracks are prepared ahead of time with sources that request a licence
 * per track: Sidify, and Direct through [com.music.spotui.stream.DirectPrefetch]. Each account has
 * one budget for this speculative work, shared by both sources ([PREFETCH_MIN_GAP_MS],
 * [PREFETCH_PER_HOUR]). When the account Direct uses has spent its budget, Direct moves to another
 * account that has budget left, so the work is spread across all accounts instead of repeated on
 * one.
 *
 * Session cookies are stored encrypted ([AccountVault]); access tokens are minted from them on
 * demand and kept only in memory.
 *
 * Direct playback follows the same list: it uses the primary session, or an added account while
 * the primary account is left out ([syncDirect]).
 */
object SpotifyAccountPool {
    private const val TAG = "SpotishitAccounts"
    private const val PREFS = "spotishit_account_pool"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_EXCLUDE_MAIN = "exclude_main"
    private const val KEY_SPREAD = "spread_prefetch"
    private const val KEY_COOLDOWNS = "cooldowns"
    private const val KEY_LAST_SUGGESTION = "last_suggestion_ms"
    private const val KEY_INTRO_SEEN = "intro_seen"
    private const val KEY_DIRECT_ACCOUNT = "direct_account"
    private const val KEY_DIRECT_MIGRATED = "direct_migrated"
    private const val DIRECT_PREFIX = "pool:"
    private const val PROFILE_REFRESH_MS = 10L * 60L * 1000L

    /** Account key reported for the primary account. */
    const val MAIN_ID = "main"

    /** Token extra that names the account a host-account token belongs to. */
    const val EXTRA_ACCOUNT_KEY = "spotishit.auth.account_key"

    /** Sidify requests a licence for every track it prepares. */
    const val SIDIFY_ID = "com.music.spotui.plugin.sidify"

    /** Shortest time between two speculative licence requests made with one account. */
    const val PREFETCH_MIN_GAP_MS = 40_000L

    /**
     * Most speculative licence requests one account makes in a rolling hour, counting Sidify and
     * Direct together. About one licence every three minutes, the rate of ordinary listening.
     */
    const val PREFETCH_PER_HOUR = 20

    /**
     * Of [PREFETCH_PER_HOUR], how many one account may spend in a rolling hour on library songs
     * (Liked Songs and frequent playlists) that are not on screen or queued. The rest stays
     * available for the queue and the rows on screen.
     */
    const val LIBRARY_PER_HOUR = 8

    /** Shortest time between two library licence requests made with one account. */
    const val LIBRARY_MIN_GAP_MS = 90_000L

    /** Added accounts needed before the main account can be left out of extension use. */
    const val EXCLUDE_MAIN_MIN_ADDED = 1

    /** Added accounts needed before spread prefetching can be turned on. */
    const val SPREAD_MIN_ADDED = 2

    private const val TICKET_LIFETIME_MS = 15L * 60L * 1000L
    private const val SUGGESTION_INTERVAL_MS = 48L * 60L * 60L * 1000L
    private const val MIN_ACCOUNT_COOLDOWN_MS = 30_000L
    private const val MAX_ACCOUNT_COOLDOWN_MS = 24L * 60L * 60L * 1000L
    private const val TOKEN_MARGIN_MS = 60_000L

    /** How an added account currently stands. */
    enum class Health { CHECKING, READY, SIGNED_OUT }

    /** One account as shown in the accounts screen. */
    data class AccountView(
        val id: String,
        val label: String,
        /** Profile picture address, or blank when the account has none or it is not known yet. */
        val imageUrl: String,
        val addedAtMs: Long,
        val health: Health,
        /** Latest end of any rate-limit wait on this account, or 0. */
        val restingUntilMs: Long,
        /** Extensions currently using this account. */
        val inUseBy: Int,
        /** True when Direct playback uses this account. */
        val direct: Boolean = false,
    )

    /** Everything the accounts screen shows. */
    data class Snapshot(
        val accounts: List<AccountView> = emptyList(),
        val excludeMain: Boolean = false,
        val spreadPrefetch: Boolean = false,
        val mainRestingUntilMs: Long = 0L,
        val mainInUseBy: Int = 0,
        /** True when Direct playback uses the primary account. */
        val directOnMain: Boolean = true,
        /** A short message about the last sign-in, such as a duplicate account. */
        val notice: String? = null,
        val revision: Long = 0L,
    )

    /** Credentials of an added account, ready to hand to an extension. */
    class Credential(val accountKey: String, val bearer: String, val cookieHeader: String)

    /** Which account an extension request should use. */
    sealed interface Pick {
        /** Use the primary account (the existing host session). */
        object Main : Pick

        /** Use the added account [id]. */
        class Added(val id: String) : Pick

        /** The primary account is left out and no added account is usable. */
        object None : Pick
    }

    private class Stored(
        val id: String,
        var label: String,
        var userId: String,
        var imageUrl: String,
        val addedAtMs: Long,
        val spDc: String,
        val spKey: String,
        @Volatile var health: Health,
    )

    /** A token and the end of its use on the clock that runs from the device's start. */
    private class Minted(val bearer: String, val expiresAtMs: Long) {
        val usable: Boolean get() = expiresAtMs - TOKEN_MARGIN_MS > SystemClock.elapsedRealtime()
    }

    private val lock = Any()
    private val accounts = mutableListOf<Stored>()

    /** Ids of saved accounts that could not be opened. They stay saved and are read again at the next start. */
    private val unopened = mutableSetOf<String>()
    private val minted = ConcurrentHashMap<String, Minted>()
    private val assigned = ConcurrentHashMap<String, String>()
    private val lastIssued = ConcurrentHashMap<String, String>()
    private val lastPickedAt = ConcurrentHashMap<String, Long>()
    private val cooldowns = ConcurrentHashMap<String, Long>()
    private val speculative = ConcurrentHashMap<String, MutableList<Long>>()
    private val prefetchInFlight = ConcurrentHashMap<String, String>()
    private val libraryUses = ConcurrentHashMap<String, MutableList<Long>>()
    private val tickets = ConcurrentHashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var mainUserId: String = ""

    /** The session of the main account that [mainUserId] was read with. */
    @Volatile
    private var mainUserSession: String = ""

    private val mutableState = MutableStateFlow(Snapshot())

    /** Live view for the accounts screen. */
    val state: StateFlow<Snapshot> = mutableState.asStateFlow()

    /** Called from suggestions; set by the app shell to show a prompt. */
    @Volatile
    var onSuggestMoreAccounts: ((extensionName: String, retryAfterMs: Long) -> Unit)? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Loads the saved accounts once per process. */
    @JvmStatic
    fun install(context: Context) {
        if (appContext != null) return
        synchronized(lock) {
            if (appContext != null) return
            val app = context.applicationContext
            val saved = prefs(app)
            runCatching {
                val array = JSONArray(saved.getString(KEY_ACCOUNTS, "[]"))
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val id = item.optString("id")
                    if (id.isBlank()) continue
                    val spDc = AccountVault.open(item.optString("sp_dc"), "$id:sp_dc")
                    val spKey = AccountVault.open(item.optString("sp_key"), "$id:sp_key")
                    if (spDc == null || spKey == null) {
                        unopened += id
                        continue
                    }
                    if (spDc.isBlank()) continue
                    accounts += Stored(
                        id = id,
                        label = item.optString("label", "Spotify account"),
                        userId = item.optString("user_id"),
                        imageUrl = item.optString("image"),
                        addedAtMs = item.optLong("added_at"),
                        spDc = spDc,
                        spKey = spKey,
                        health = runCatching { Health.valueOf(item.optString("health", "READY")) }
                            .getOrDefault(Health.READY),
                    )
                }
            }.onFailure { Log.w(TAG, "Saved accounts could not be read: ${it.javaClass.simpleName}") }
            if (unopened.isNotEmpty()) Log.w(TAG, "${unopened.size} saved account(s) could not be opened now")
            runCatching {
                val now = System.currentTimeMillis()
                val waits = JSONObject(saved.getString(KEY_COOLDOWNS, null) ?: "{}")
                for (key in waits.keys()) {
                    val until = waits.optLong(key)
                    if (waitEnd(until, now) > 0L) cooldowns[key] = until
                }
            }
            appContext = app
        }
        publish()
    }

    /** Number of added accounts. */
    @JvmStatic
    fun addedCount(): Int = synchronized(lock) { accounts.size }

    /** True when the primary account is left out of extension use (only with added accounts). */
    @JvmStatic
    fun excludeMain(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXCLUDE_MAIN, false) && addedCount() >= EXCLUDE_MAIN_MIN_ADDED

    fun setExcludeMain(context: Context, value: Boolean) {
        if (value && addedCount() < EXCLUDE_MAIN_MIN_ADDED) return
        prefs(context).edit().putBoolean(KEY_EXCLUDE_MAIN, value).apply()
        assigned.clear()
        publish()
        com.music.spotui.plugins.SpotishitPlugins.accountsChanged()
        syncDirectAsync(context)
    }

    /**
     * True when the experimental spread prefetch is on. It needs at least [SPREAD_MIN_ADDED]
     * added accounts, so speculative work always has more than one account besides the main one
     * to rotate across.
     */
    @JvmStatic
    fun spreadPrefetch(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPREAD, false) && addedCount() >= SPREAD_MIN_ADDED

    fun setSpreadPrefetch(context: Context, value: Boolean) {
        if (value && addedCount() < SPREAD_MIN_ADDED) return
        prefs(context).edit().putBoolean(KEY_SPREAD, value).apply()
        publish()
    }

    fun markIntroSeen(context: Context) {
        prefs(context).edit().putBoolean(KEY_INTRO_SEEN, true).apply()
    }

    /** Clears the sign-in notice shown on the accounts screen. */
    fun clearNotice() {
        mutableState.value = mutableState.value.copy(notice = null)
    }

    // ------------------------------------------------------------------------------------
    // Adding and removing accounts
    // ------------------------------------------------------------------------------------

    /** Creates a one-time ticket that lets the sign-in screen hand one account back. */
    fun beginSignIn(context: Context): String {
        install(context)
        val now = System.currentTimeMillis()
        tickets.entries.removeIf { now - it.value > TICKET_LIFETIME_MS }
        val ticket = UUID.randomUUID().toString()
        tickets[ticket] = now
        clearNotice()
        return ticket
    }

    /** What happened to a captured sign-in. */
    class SignInOutcome(
        /** A short message for the listener when the account was not added, otherwise null. */
        val message: String?,
        /** The account's display name when Spotify answered the profile request. */
        val name: String? = null,
        /** Number of added accounts after this sign-in. */
        val count: Int = 0,
    )

    /**
     * Stores the session the sign-in screen captured for [ticket]. The session is checked before
     * it is stored: Spotify must issue a token for it, and its user must differ from the main
     * account and from every added account. When Spotify cannot be reached the account is stored
     * and checked again in the background. Runs off the main thread.
     */
    fun completeSignIn(context: Context, ticket: String, spDc: String, spKey: String): SignInOutcome {
        install(context)
        // The ticket stays valid until an account is stored, so the same screen can retry with
        // another account after a duplicate.
        val issued = tickets[ticket] ?: return SignInOutcome("This sign-in expired. Please try again.")
        if (System.currentTimeMillis() - issued > TICKET_LIFETIME_MS) {
            tickets.remove(ticket)
            return SignInOutcome("This sign-in expired. Please try again.")
        }
        val cleanDc = spDc.trim()
        if (cleanDc.isBlank() || cleanDc.length > 4096) return SignInOutcome("Spotify did not finish the sign-in.")
        val primaryDc = mainSession(context)
        if (cleanDc == primaryDc) return SignInOutcome(notice("That's already your main account."))
        synchronized(lock) {
            if (accounts.any { it.spDc == cleanDc }) return SignInOutcome(notice("That account is already connected."))
        }
        val entry = Stored(
            id = UUID.randomUUID().toString(),
            label = "Spotify account",
            userId = "",
            imageUrl = "",
            addedAtMs = System.currentTimeMillis(),
            spDc = cleanDc,
            spKey = spKey.trim().take(4096),
            health = Health.CHECKING,
        )
        // The account is identified by its Spotify user id before it is kept: a Google or email
        // sign-in of an account that is already here gives a new session value for the same user,
        // so only the user id shows a copy. An account that cannot be identified is not stored.
        val checked = runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(20_000L) {
                val token = mint(entry, force = true) ?: return@withTimeoutOrNull null
                profile(token.bearer) ?: run {
                    kotlinx.coroutines.delay(800L)
                    profile(token.bearer)
                }
            }
        }
        if (entry.health == Health.SIGNED_OUT) {
            minted.remove(entry.id)
            return SignInOutcome("Spotify didn't accept this sign-in. Please try again.")
        }
        if (checked == null) {
            minted.remove(entry.id)
            return SignInOutcome("Couldn't check this account with Spotify. Please try again in a moment.")
        }
        val (userId, name, image) = checked
        if (!resolveMainUserId(context)) {
            minted.remove(entry.id)
            return SignInOutcome("Couldn't check this account with Spotify. Please try again in a moment.")
        }
        val duplicate = synchronized(lock) {
            when {
                userId == mainUserId -> "That's already your main account."
                accounts.any { it.userId == userId } -> "That account is already connected."
                else -> null
            }
        }
        if (duplicate != null) {
            minted.remove(entry.id)
            return SignInOutcome(notice(duplicate))
        }
        entry.userId = userId
        if (name.isNotBlank()) entry.label = name
        entry.imageUrl = image
        entry.health = Health.READY
        val count = synchronized(lock) {
            if (accounts.any { it.spDc == cleanDc || it.userId == userId }) {
                return SignInOutcome(notice("That account is already connected."))
            }
            accounts += entry
            accounts.size
        }
        tickets.remove(ticket)
        save(context)
        publish()
        com.music.spotui.plugins.SpotishitPlugins.accountsChanged()
        syncDirectAsync(context)
        Log.i(TAG, "Added a Spotify account; $count added in total")
        return SignInOutcome(message = null, name = entry.label, count = count)
    }

    private fun mainSession(context: Context): String =
        runCatching { com.music.spotui.data.api.SpotifySession.spDc(context) }.getOrDefault("")

    /**
     * Reads the main account's user id once for each main session, using the session's token.
     * Returns false only when there is a main session whose profile could not be read, so a new
     * account cannot be compared with it.
     */
    private fun resolveMainUserId(context: Context): Boolean {
        val session = mainSession(context)
        if (session != mainUserSession) {
            mainUserId = ""
            mainUserSession = session
        }
        if (mainUserId.isNotBlank()) return true
        val primary = runCatching { com.metrolist.spotify.Spotify.accessToken.orEmpty() }.getOrDefault("")
        if (primary.isBlank()) return true
        mainUserId = profile(primary)?.id.orEmpty()
        return mainUserId.isNotBlank()
    }

    private fun notice(message: String): String {
        mutableState.value = mutableState.value.copy(notice = message)
        return message
    }

    /** Removes the added account [id] and forgets its tokens and cooldowns. */
    fun remove(context: Context, id: String) {
        install(context)
        synchronized(lock) { accounts.removeAll { it.id == id } }
        minted.remove(id)
        assigned.entries.removeIf { it.value == id }
        lastIssued.entries.removeIf { it.value == id }
        cooldowns.keys.removeIf { it.endsWith("|$id") }
        speculative.remove(id)
        // Settings that need more accounts than remain switch off, so they are off again when the
        // listener adds accounts later.
        val remaining = addedCount()
        prefs(context).edit().apply {
            if (remaining < EXCLUDE_MAIN_MIN_ADDED) putBoolean(KEY_EXCLUDE_MAIN, false)
            if (remaining < SPREAD_MIN_ADDED) putBoolean(KEY_SPREAD, false)
        }.apply()
        save(context)
        publish()
        syncDirectAsync(context)
        Log.i(TAG, "Removed an added Spotify account; ${addedCount()} remain")
    }

    /** Checks the account [id] again, for example after it was marked as signed out. */
    fun recheck(context: Context, id: String) {
        val stored = synchronized(lock) { accounts.firstOrNull { it.id == id } } ?: return
        // A failed network check must not turn a signed-out account into a ready one.
        val fallback = if (stored.health == Health.SIGNED_OUT) Health.SIGNED_OUT else Health.READY
        stored.health = Health.CHECKING
        minted.remove(id)
        publish()
        scope.launch { verify(context, stored, fallback) }
    }

    private suspend fun verify(context: Context, stored: Stored, fallback: Health = Health.READY) {
        val token = mint(stored, force = true)
        if (token == null) {
            if (stored.health == Health.CHECKING) stored.health = fallback
            save(context)
            publish()
            return
        }
        val profile = profile(token.bearer)
        if (profile != null) {
            val (userId, name, image) = profile
            resolveMainUserId(context)
            val duplicate = synchronized(lock) {
                userId.isNotBlank() && (userId == mainUserId || accounts.any { it !== stored && it.userId == userId })
            }
            if (duplicate) {
                remove(context, stored.id)
                notice(if (userId == mainUserId) "That's already your main account." else "That account is already connected.")
                return
            }
            stored.userId = userId
            if (name.isNotBlank()) stored.label = name
            stored.imageUrl = image
        }
        val wasSignedOut = stored.health == Health.SIGNED_OUT
        stored.health = Health.READY
        save(context)
        publish()
        if (wasSignedOut) syncDirectAsync(context)
    }

    // ------------------------------------------------------------------------------------
    // Choosing an account for an extension
    // ------------------------------------------------------------------------------------

    private fun cooldownKey(pluginId: String, accountId: String) = "$pluginId|$accountId"

    /**
     * The end of the wait noted as [until], or 0 when it is over at [now]. A wait longer than the
     * longest one was noted while the device had a wrong date, and does not count.
     */
    internal fun waitEnd(until: Long?, now: Long): Long =
        until?.takeIf { it - now in 1..MAX_ACCOUNT_COOLDOWN_MS } ?: 0L

    private fun waitsUntil(pluginId: String, accountId: String, now: Long): Long =
        waitEnd(cooldowns[cooldownKey(pluginId, accountId)], now)

    private fun coolingFor(pluginId: String, accountId: String, now: Long): Boolean =
        waitsUntil(pluginId, accountId, now) > 0L

    private fun candidates(context: Context): List<String> = buildList {
        if (!excludeMain(context)) add(MAIN_ID)
        synchronized(lock) {
            accounts.filter { it.health != Health.SIGNED_OUT }.forEach { add(it.id) }
        }
    }

    /** Accounts Direct may use: the primary account unless it is left out, then added accounts. */
    private fun directCandidates(context: Context): List<String> = candidates(context)

    /**
     * The account Direct uses now: the one it was last pointed at when that account is still
     * usable, otherwise the account [directAccount] chooses.
     */
    private fun currentDirectAccount(context: Context): String {
        val saved = prefs(context).getString(KEY_DIRECT_ACCOUNT, null)
        return if (saved != null && saved in directCandidates(context)) saved else directAccount(context)
    }

    /**
     * The account the next request of [pluginId] should use. An extension keeps its account
     * until that account is rate limited for it; otherwise the least recently chosen account
     * that is not waiting is used.
     */
    @JvmStatic
    fun pick(context: Context, pluginId: String): Pick {
        install(context)
        val all = candidates(context)
        if (all.isEmpty()) return Pick.None
        val now = System.currentTimeMillis()
        val ready = all.filter { !coolingFor(pluginId, it, now) }
        val current = assigned[pluginId]
        val chosen = when {
            current != null && current in ready -> current
            ready.isNotEmpty() -> ready.minByOrNull { lastPickedAt[it] ?: 0L }!!
            // Every account is waiting; the one whose wait ends first is used, and the extension
            // reports its own remaining wait.
            else -> all.minByOrNull { waitsUntil(pluginId, it, now) }!!
        }
        if (assigned[pluginId] != chosen) {
            assigned[pluginId] = chosen
            lastPickedAt[chosen] = now
            publish()
        }
        return if (chosen == MAIN_ID) Pick.Main else Pick.Added(chosen)
    }

    /**
     * Credentials of the added account [id] for [pluginId]. Mints a token when needed, which
     * waits for the network, so it is only done off the main thread.
     */
    fun credential(context: Context, pluginId: String, id: String, forceRefresh: Boolean): Credential? {
        val stored = synchronized(lock) { accounts.firstOrNull { it.id == id } } ?: return null
        val token = if (Looper.myLooper() == Looper.getMainLooper()) {
            minted[id]?.takeIf { !forceRefresh && it.usable }
                ?: run {
                    scope.launch { mint(stored, force = forceRefresh) }
                    null
                }
        } else {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(8_000L) { mint(stored, force = forceRefresh) }
            }
        } ?: return null
        noteIssued(pluginId, id)
        val cookies = buildList {
            add("sp_dc=${stored.spDc}")
            if (stored.spKey.isNotBlank()) add("sp_key=${stored.spKey}")
        }.joinToString("; ")
        return Credential(accountKey = id, bearer = token.bearer, cookieHeader = cookies)
    }

    /** Records that [pluginId] was handed the account [accountKey]. */
    @JvmStatic
    fun noteIssued(pluginId: String, accountKey: String) {
        if (lastIssued.put(pluginId, accountKey) != accountKey) publish()
    }

    private suspend fun mint(stored: Stored, force: Boolean): Minted? {
        if (!force) minted[stored.id]?.takeIf { it.usable }?.let { return it }
        val result = runCatching { SpotifyAuth.fetchAccessToken(stored.spDc, stored.spKey) }.getOrElse { Result.failure(it) }
        return result.fold(
            onSuccess = { token ->
                val value = Minted(
                    token.accessToken,
                    SystemClock.elapsedRealtime() +
                        SpotifyTokenProvider.lifetimeMs(token.accessTokenExpirationTimestampMs, System.currentTimeMillis()),
                )
                minted[stored.id] = value
                if (stored.health == Health.SIGNED_OUT) {
                    stored.health = Health.READY
                    appContext?.let { save(it) }
                    publish()
                }
                value
            },
            onFailure = { error ->
                val status = (error as? com.metrolist.spotify.Spotify.SpotifyException)?.statusCode ?: 0
                if (status == 401) {
                    stored.health = Health.SIGNED_OUT
                    minted.remove(stored.id)
                    assigned.entries.removeIf { it.value == stored.id }
                    appContext?.let { save(it) }
                    publish()
                    Log.i(TAG, "An added Spotify account needs to sign in again")
                }
                null
            },
        )
    }

    // ------------------------------------------------------------------------------------
    // Rate limits
    // ------------------------------------------------------------------------------------

    /**
     * Called when [pluginId] reports a rate limit with [retryAfterMs]. The account it last used
     * waits that long for this extension. When another account is free, the extension moves to
     * it and the returned host cooldown is short; null means the host keeps the full wait.
     */
    @JvmStatic
    fun onRateLimited(pluginId: String, extensionName: String, retryAfterMs: Long): Long? {
        val context = appContext ?: return null
        val account = lastIssued[pluginId] ?: return null
        val now = System.currentTimeMillis()
        val wait = retryAfterMs.coerceIn(MIN_ACCOUNT_COOLDOWN_MS, MAX_ACCOUNT_COOLDOWN_MS)
        val key = cooldownKey(pluginId, account)
        cooldowns[key] = maxOf(waitEnd(cooldowns[key], now), now + wait)
        saveCooldowns(context)
        val next = candidates(context).firstOrNull { it != account && !coolingFor(pluginId, it, now) }
        publish()
        if (next != null) {
            assigned[pluginId] = next
            lastPickedAt[next] = now
            Log.i(TAG, "$extensionName was rate limited on one account for ${wait / 1000} s; moved to another account")
            return SWITCH_COOLDOWN_MS
        }
        maybeSuggest(context, pluginId, extensionName, wait)
        return null
    }

    /** Host cooldown after an extension moved to another account. */
    private const val SWITCH_COOLDOWN_MS = 5_000L

    /**
     * Called on a tap when [pluginId] was refused on the account it last used. That account is
     * added to [tried]; when another account that is not in [tried] and not waiting after a rate
     * limit exists, the extension moves to it and true is returned, so the host asks again.
     */
    @JvmStatic
    fun moveAfterRefusal(pluginId: String, tried: MutableSet<String>): Boolean {
        val context = appContext ?: return false
        val refused = lastIssued[pluginId] ?: return false
        tried += refused
        val now = System.currentTimeMillis()
        val next = candidates(context).firstOrNull { it !in tried && !coolingFor(pluginId, it, now) }
            ?: return false
        assigned[pluginId] = next
        lastPickedAt[next] = now
        publish()
        Log.i(TAG, "$pluginId was refused on one account; moved to another account for this song")
        return true
    }

    private fun maybeSuggest(context: Context, pluginId: String, extensionName: String, waitMs: Long) {
        // A limit reached by background work is not worth a notice; only an extension in use suggests it.
        if (!com.music.spotui.extensions.ExtensionAttention.allowsWarning(pluginId)) return
        val saved = prefs(context)
        val now = System.currentTimeMillis()
        if (now - saved.getLong(KEY_LAST_SUGGESTION, 0L) in 0 until SUGGESTION_INTERVAL_MS) return
        saved.edit().putLong(KEY_LAST_SUGGESTION, now).apply()
        onSuggestMoreAccounts?.invoke(extensionName, waitMs)
    }

    // ------------------------------------------------------------------------------------
    // Speculative work
    // ------------------------------------------------------------------------------------

    /**
     * True when [pluginId] may be asked to prepare a track that is not about to play. Extensions
     * other than those that request a licence per track are always allowed here; for those,
     * the experimental spread setting must be on and some account must have budget left.
     */
    @JvmStatic
    fun prefetchAllowed(context: Context, pluginId: String): Boolean {
        if (pluginId != SIDIFY_ID) return true
        if (!spreadPrefetch(context)) return false
        return accountWithBudget(context, pluginId, System.currentTimeMillis()) != null
    }

    /**
     * Reserves one speculative request of [pluginId] on an account with budget left and moves
     * the extension to that account. Returns false when none is available or another speculative
     * request of the extension is still running. A [library] request also needs the account's
     * library allowance ([LIBRARY_PER_HOUR], [LIBRARY_MIN_GAP_MS]). Pair with [releasePrefetch].
     */
    @JvmStatic
    @JvmOverloads
    fun reservePrefetch(context: Context, pluginId: String, library: Boolean = false): Boolean {
        if (pluginId != SIDIFY_ID) return true
        if (!spreadPrefetch(context)) return false
        val now = System.currentTimeMillis()
        synchronized(speculative) {
            if (prefetchInFlight.containsKey(pluginId)) return false
            val account = if (library) {
                accountWithLibraryBudget(context, pluginId, now)
            } else {
                accountWithBudget(context, pluginId, now)
            } ?: return false
            recordSpeculative(account, now)
            if (library) {
                val list = libraryUses.getOrPut(account) { mutableListOf() }
                synchronized(list) { list.add(now) }
            }
            prefetchInFlight[pluginId] = account
            assigned[pluginId] = account
            lastPickedAt[account] = now
        }
        return true
    }

    /** Ends the speculative request reserved by [reservePrefetch]. */
    @JvmStatic
    fun releasePrefetch(pluginId: String) {
        prefetchInFlight.remove(pluginId)
    }

    /**
     * Milliseconds until [pluginId] may make its next library licence request on some account,
     * 0 when it may now, or -1 when library prefetching does not apply (spread off or no
     * account). The library lane of the predictive cache sleeps for this long.
     */
    @JvmStatic
    fun libraryWaitMs(context: Context, pluginId: String): Long {
        if (pluginId != SIDIFY_ID || !spreadPrefetch(context)) return -1L
        val now = System.currentTimeMillis()
        val all = candidates(context)
        if (all.isEmpty()) return -1L
        if (prefetchInFlight.containsKey(pluginId)) return 2_000L
        return all.minOf { account ->
            val cooling = waitsUntil(pluginId, account, now) - now
            maxOf(cooling, budgetWaitMs(account, now), libraryWaitFor(account, now), 0L)
        }
    }

    private fun accountWithLibraryBudget(context: Context, pluginId: String, now: Long): String? =
        candidates(context)
            .filter { !coolingFor(pluginId, it, now) && hasBudget(it, now) && libraryWaitFor(it, now) == 0L }
            .minByOrNull { lastSpeculative(it) }

    /** Milliseconds until [account] may make another library licence request, or 0. */
    private fun libraryWaitFor(account: String, now: Long): Long {
        val list = libraryUses[account] ?: return 0L
        val used = synchronized(list) {
            list.removeAll { now - it !in 0..60L * 60L * 1000L }
            list.sorted()
        }
        val gap = used.lastOrNull()?.let { (it + LIBRARY_MIN_GAP_MS - now).coerceAtLeast(0L) } ?: 0L
        val hourly = if (used.size >= LIBRARY_PER_HOUR) {
            (used[used.size - LIBRARY_PER_HOUR] + 60L * 60L * 1000L - now).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(gap, hourly)
    }

    private fun accountWithBudget(context: Context, pluginId: String, now: Long): String? =
        candidates(context)
            .filter { !coolingFor(pluginId, it, now) }
            .filter { hasBudget(it, now) }
            .minByOrNull { lastSpeculative(it) }

    /** Speculative licence requests made with [account] in the last hour. */
    private fun speculativeUses(account: String, now: Long): List<Long> =
        speculative[account]?.let { list ->
            synchronized(list) {
                list.removeAll { now - it !in 0..60L * 60L * 1000L }
                list.toList()
            }
        }.orEmpty()

    private fun lastSpeculative(account: String): Long =
        speculative[account]?.let { list -> synchronized(list) { list.maxOrNull() } } ?: 0L

    /** True when [account] may make another speculative licence request at [now]. */
    private fun hasBudget(account: String, now: Long): Boolean {
        val used = speculativeUses(account, now)
        return used.size < PREFETCH_PER_HOUR && (used.maxOrNull()?.let { now - it >= PREFETCH_MIN_GAP_MS } ?: true)
    }

    private fun recordSpeculative(account: String, now: Long) {
        val list = speculative.getOrPut(account) { mutableListOf() }
        synchronized(list) { list.add(now) }
    }

    /** Milliseconds until [account] may make another speculative licence request, or 0. */
    private fun budgetWaitMs(account: String, now: Long): Long {
        val used = speculativeUses(account, now)
        val gap = used.maxOrNull()?.let { (it + PREFETCH_MIN_GAP_MS - now).coerceAtLeast(0L) } ?: 0L
        val hourly = if (used.size >= PREFETCH_PER_HOUR) {
            (used.sorted()[used.size - PREFETCH_PER_HOUR] + 60L * 60L * 1000L - now).coerceAtLeast(0L)
        } else {
            0L
        }
        return maxOf(gap, hourly)
    }

    /** What [reserveDirectPrefetch] decided. */
    sealed interface DirectSlot {
        /** One speculative Direct licence was reserved on the account Direct now uses. */
        object Granted : DirectSlot

        /** No account may make a request now; the earliest one may in [waitMs]. */
        class Wait(val waitMs: Long) : DirectSlot

        /** Spread prefetching is off or there is no account Direct can use. */
        object Off : DirectSlot
    }

    /**
     * Reserves one speculative Direct licence request. The account Direct uses now is kept while
     * it has budget. When it has spent its budget, Direct moves to another account that has
     * budget and is not waiting after a rate limit, provided [mayMove] confirms that no Direct
     * playback is being prepared at that moment. Runs off the main thread.
     */
    @JvmStatic
    fun reserveDirectPrefetch(context: Context, mayMove: () -> Boolean): DirectSlot {
        install(context)
        val app = context.applicationContext
        if (!spreadPrefetch(app)) return DirectSlot.Off
        val now = System.currentTimeMillis()
        synchronized(directSync) {
            val usable = directCandidates(app)
            if (usable.isEmpty()) return DirectSlot.Off
            val current = currentDirectAccount(app)
            if (current in usable && !coolingFor(DIRECT_COOLDOWN_ID, current, now) && hasBudget(current, now)) {
                recordSpeculative(current, now)
                return DirectSlot.Granted
            }
            val next = usable
                .filter { it != current && !coolingFor(DIRECT_COOLDOWN_ID, it, now) && hasBudget(it, now) }
                .minByOrNull { lastSpeculative(it) }
            if (next != null && mayMove() && moveDirectTo(app, next, "spread")) {
                recordSpeculative(next, now)
                publish()
                return DirectSlot.Granted
            }
            val waits = usable.map { account ->
                val cooling = waitsUntil(DIRECT_COOLDOWN_ID, account, now) - now
                maxOf(cooling, budgetWaitMs(account, now), 0L)
            }
            return DirectSlot.Wait(waits.minOrNull()?.coerceAtLeast(1_000L) ?: 60_000L)
        }
    }

    // ------------------------------------------------------------------------------------
    // Persistence and view
    // ------------------------------------------------------------------------------------

    private fun save(context: Context) {
        val array = JSONArray()
        // What cannot be sealed or opened now stays as it was saved before.
        val before by lazy { savedEntries(context) }
        synchronized(lock) {
            for (account in accounts) {
                runCatching {
                    array.put(
                        JSONObject()
                            .put("id", account.id)
                            .put("label", account.label)
                            .put("user_id", account.userId)
                            .put("image", account.imageUrl)
                            .put("added_at", account.addedAtMs)
                            .put("health", account.health.name)
                            .put("sp_dc", AccountVault.encrypt(account.spDc, "${account.id}:sp_dc"))
                            .put("sp_key", AccountVault.encrypt(account.spKey, "${account.id}:sp_key")),
                    )
                }.onFailure {
                    Log.w(TAG, "An account could not be saved: ${it.javaClass.simpleName}")
                    before[account.id]?.let(array::put)
                }
            }
            for (id in unopened) before[id]?.let(array::put)
        }
        prefs(context).edit().putString(KEY_ACCOUNTS, array.toString()).apply()
        saveCooldowns(context)
    }

    /** The saved accounts by id, sealed as they are. */
    private fun savedEntries(context: Context): Map<String, JSONObject> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_ACCOUNTS, "[]"))
        (0 until array.length()).map(array::getJSONObject).associateBy { it.optString("id") }
    }.getOrDefault(emptyMap())

    private fun saveCooldowns(context: Context) {
        val now = System.currentTimeMillis()
        val json = JSONObject()
        cooldowns.entries.removeIf { waitEnd(it.value, now) == 0L }
        for ((key, until) in cooldowns) json.put(key, until)
        prefs(context).edit().putString(KEY_COOLDOWNS, json.toString()).apply()
    }

    /** Recomputes the screen state, for example after a cooldown ends. */
    fun publish() {
        val context = appContext ?: return
        val now = System.currentTimeMillis()
        fun resting(id: String): Long =
            cooldowns.filter { it.key.endsWith("|$id") }.values.maxOfOrNull { waitEnd(it, now) } ?: 0L
        fun users(id: String): Int = assigned.values.count { it == id }
        val direct = currentDirectAccount(context)
        val views = synchronized(lock) {
            accounts.map {
                AccountView(
                    id = it.id,
                    label = it.label,
                    imageUrl = it.imageUrl,
                    direct = it.id == direct,
                    addedAtMs = it.addedAtMs,
                    health = it.health,
                    restingUntilMs = resting(it.id),
                    inUseBy = users(it.id),
                )
            }
        }
        val prior = mutableState.value
        mutableState.value = Snapshot(
            accounts = views,
            excludeMain = excludeMain(context),
            spreadPrefetch = spreadPrefetch(context),
            mainRestingUntilMs = resting(MAIN_ID),
            mainInUseBy = users(MAIN_ID),
            directOnMain = direct == MAIN_ID,
            notice = prior.notice,
            revision = prior.revision + 1,
        )
    }

    /** Spotify profile of an account: user id, display name and picture address. */
    private data class Profile(val id: String, val name: String, val image: String)

    private const val BROWSER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    /**
     * Reads the profile of the account that owns [bearer], or null when Spotify does not answer.
     * This is the catalog (GraphQL) profile query the app uses for the main account.
     */
    private fun profile(bearer: String): Profile? {
        var connection: HttpURLConnection? = null
        return try {
            val hash = com.metrolist.spotify.SpotifyHashProvider.getHash("profileAttributes")
            val body = JSONObject()
                .put("variables", JSONObject())
                .put("operationName", "profileAttributes")
                .put(
                    "extensions",
                    JSONObject().put("persistedQuery", JSONObject().put("version", 1).put("sha256Hash", hash)),
                )
                .toString()
            connection = (URL("https://api-partner.spotify.com/pathfinder/v2/query").openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 8_000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $bearer")
                setRequestProperty("Content-Type", "application/json;charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("app-platform", "WebPlayer")
                setRequestProperty("Origin", "https://open.spotify.com")
                setRequestProperty("Referer", "https://open.spotify.com/")
                setRequestProperty("User-Agent", BROWSER_AGENT)
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode != 200) {
                Log.i(TAG, "Catalog profile request answered HTTP ${connection.responseCode}")
                return null
            }
            val json = JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            val profile = json.optJSONObject("data")?.optJSONObject("me")?.optJSONObject("profile") ?: return null
            val id = profile.optString("uri").substringAfterLast(':')
            if (id.isBlank()) return null
            val sources = profile.optJSONObject("avatar")?.optJSONArray("sources")
            Profile(id, profile.optString("name").ifBlank { id }, largestImage(sources))
        } catch (error: Throwable) {
            Log.i(TAG, "Catalog profile request failed: ${error.javaClass.simpleName}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Address of the widest picture in [images], or blank. */
    private fun largestImage(images: JSONArray?): String {
        if (images == null) return ""
        var best = ""
        var bestWidth = -1
        for (i in 0 until images.length()) {
            val image = images.optJSONObject(i) ?: continue
            val url = image.optString("url")
            val width = image.optInt("width", 0)
            if (url.isNotBlank() && width > bestWidth) {
                best = url
                bestWidth = width
            }
        }
        return best
    }

    @Volatile
    private var profilesRefreshedAt = 0L

    /**
     * Reads names and pictures again for added accounts, at most once every ten minutes, so the
     * accounts screen shows each account as Spotify does. After a change of the main account they
     * are read at once, because it may be one of the added accounts.
     */
    fun refreshProfiles(context: Context) {
        install(context)
        val now = System.currentTimeMillis()
        if (now - profilesRefreshedAt in 0 until PROFILE_REFRESH_MS && mainSession(context) == mainUserSession) return
        profilesRefreshedAt = now
        val list = synchronized(lock) { accounts.filter { it.health != Health.SIGNED_OUT }.toList() }
        if (list.isEmpty()) return
        scope.launch {
            var changed = false
            for (stored in list) {
                val token = mint(stored, force = false)
                if (token == null) {
                    Log.i(TAG, "No token for an added account; its profile was not refreshed")
                    continue
                }
                val found = profile(token.bearer) ?: continue
                if (found.name.isNotBlank() && found.name != stored.label) {
                    stored.label = found.name
                    changed = true
                }
                if (found.image != stored.imageUrl) {
                    stored.imageUrl = found.image
                    changed = true
                }
                if (stored.userId != found.id) {
                    stored.userId = found.id
                    changed = true
                }
            }
            if (changed) {
                save(context)
                publish()
            }
            removeCopies(context)
        }
    }

    /**
     * Removes added accounts that are the main account or another added account under a second
     * sign-in, found by comparing Spotify user ids, and says so on the accounts screen.
     */
    private fun removeCopies(context: Context) {
        resolveMainUserId(context)
        val copies = synchronized(lock) {
            val seen = HashSet<String>()
            if (mainUserId.isNotBlank()) seen += mainUserId
            accounts.filter { it.userId.isNotBlank() && !seen.add(it.userId) }.map { it.id to it.label }
        }
        if (copies.isEmpty()) return
        for ((id, _) in copies) remove(context, id)
        val name = copies.first().second
        notice(
            if (copies.size == 1) {
                "Removed $name: it was a second sign-in of an account you already have."
            } else {
                "Removed ${copies.size} copies of accounts you already have."
            },
        )
        Log.i(TAG, "Removed ${copies.size} added account(s) that repeated an existing account")
    }

    // ------------------------------------------------------------------------------------
    // Direct playback
    // ------------------------------------------------------------------------------------

    private val directSync = Any()

    /** Cooldown key under which Direct licence rate limits are kept, per account. */
    private const val DIRECT_COOLDOWN_ID = "direct"

    /**
     * Id of the account Direct playback should use: [MAIN_ID] or an added account. The primary
     * account comes first unless it is left out; otherwise the account Direct used last is kept.
     * An account whose Direct licence requests were rate limited is passed over until its wait
     * ends; when every account is waiting, the one whose wait ends first is used.
     */
    private fun directAccount(context: Context): String {
        val saved = prefs(context).getString(KEY_DIRECT_ACCOUNT, null)
        val usable = synchronized(lock) { accounts.filter { it.health != Health.SIGNED_OUT }.map { it.id } }
        val ordered = buildList {
            if (!excludeMain(context)) add(MAIN_ID)
            if (saved != null && saved in usable) add(saved)
            usable.forEach { if (it !in this) add(it) }
        }
        if (ordered.isEmpty()) return MAIN_ID
        val now = System.currentTimeMillis()
        return ordered.firstOrNull { !coolingFor(DIRECT_COOLDOWN_ID, it, now) }
            ?: ordered.minByOrNull { waitsUntil(DIRECT_COOLDOWN_ID, it, now) }!!
    }

    /**
     * Called when Spotify answered a Direct licence request with HTTP 429. The account Direct
     * used waits [retryAfterMs] for Direct, and Direct moves to the next account in the list
     * that is not waiting, without stopping what is playing. Returns true when Direct moved to
     * another account, so the caller can retry with it instead of waiting.
     */
    @JvmStatic
    fun onDirectRateLimited(context: Context, retryAfterMs: Long): Boolean {
        install(context)
        val app = context.applicationContext
        val current = prefs(app).getString(KEY_DIRECT_ACCOUNT, null) ?: directAccount(app)
        val now = System.currentTimeMillis()
        val wait = retryAfterMs.coerceIn(DIRECT_MIN_COOLDOWN_MS, MAX_ACCOUNT_COOLDOWN_MS)
        val key = cooldownKey(DIRECT_COOLDOWN_ID, current)
        cooldowns[key] = maxOf(waitEnd(cooldowns[key], now), now + wait)
        saveCooldowns(app)
        val next = directAccount(app)
        publish()
        if (next == current || coolingFor(DIRECT_COOLDOWN_ID, next, now)) {
            Log.i(TAG, "Direct was rate limited for ${wait / 1000} s and no other account is free")
            return false
        }
        val moved = synchronized(directSync) { moveDirectTo(app, next, "rate limit") }
        publish()
        Log.i(TAG, "Direct was rate limited for ${wait / 1000} s on one account; moved=$moved")
        return moved
    }

    /**
     * Points Direct at the account [target] without stopping what is playing, and remembers it.
     * The caller holds [directSync]. Returns false when the account could not be applied.
     */
    private fun moveDirectTo(app: Context, target: String, reason: String): Boolean {
        val moved = if (target == MAIN_ID) {
            com.music.spotui.stream.PlaybackAccounts.switchQuietly(app, "", null, null, null)
        } else {
            val stored = synchronized(lock) { accounts.firstOrNull { it.id == target } } ?: return false
            com.music.spotui.stream.PlaybackAccounts.switchQuietly(
                app, DIRECT_PREFIX + stored.id, stored.spDc, stored.spKey, stored.label,
            )
        }
        if (moved) {
            prefs(app).edit().putString(KEY_DIRECT_ACCOUNT, target).apply()
            Log.i(TAG, "Direct now uses ${if (target == MAIN_ID) "the main account" else "an added account"} ($reason)")
        }
        return moved
    }

    /** Shortest wait applied to an account after Direct was rate limited on it. */
    private const val DIRECT_MIN_COOLDOWN_MS = 2L * 60L * 1000L

    /** Runs [syncDirect] in the background. */
    @JvmStatic
    fun syncDirectAsync(context: Context) {
        val app = context.applicationContext
        scope.launch { syncDirect(app) }
    }

    /**
     * Points Direct playback at the account the accounts list chooses for it. Direct uses the
     * primary session unless the primary account is left out; it then keeps one added account
     * until that account is removed or signed out. An account set up with the earlier separate
     * playback account screen is moved into this list once, with the primary account left out,
     * so Direct keeps the account it used before. Runs off the main thread.
     */
    @JvmStatic
    fun syncDirect(context: Context) {
        install(context)
        synchronized(directSync) {
            runCatching { migrateDirectAccount(context) }
                .onFailure { Log.w(TAG, "Direct account could not be moved: ${it.javaClass.simpleName}") }
            val target = directAccount(context)
            prefs(context).edit().putString(KEY_DIRECT_ACCOUNT, target).apply()
            if (target == MAIN_ID) {
                com.music.spotui.stream.PlaybackAccounts.usePrimary(context)
            } else {
                val stored = synchronized(lock) { accounts.firstOrNull { it.id == target } } ?: return
                com.music.spotui.stream.PlaybackAccounts.usePoolAccount(
                    context, DIRECT_PREFIX + stored.id, stored.spDc, stored.spKey, stored.label,
                )
            }
            publish()
        }
    }

    private fun migrateDirectAccount(context: Context) {
        val saved = prefs(context)
        if (saved.getBoolean(KEY_DIRECT_MIGRATED, false)) return
        val current = com.music.spotui.stream.PlaybackAccounts.account(context)
        if (current.isBlank() || current.startsWith(DIRECT_PREFIX) ||
            !com.music.spotui.stream.PlaybackAccounts.configured()
        ) {
            saved.edit().putBoolean(KEY_DIRECT_MIGRATED, true).apply()
            return
        }
        val spDc = com.music.spotui.stream.PlaybackAccounts.cookie(context).orEmpty().trim()
        val spKey = com.music.spotui.stream.PlaybackAccounts.keyCookie(context).orEmpty().trim()
        if (spDc.isBlank()) {
            saved.edit().putBoolean(KEY_DIRECT_MIGRATED, true).apply()
            return
        }
        val existing = synchronized(lock) { accounts.firstOrNull { it.spDc == spDc } }
        val entry = existing ?: Stored(
            id = UUID.randomUUID().toString(),
            label = "Spotify account",
            userId = "",
            imageUrl = "",
            addedAtMs = System.currentTimeMillis(),
            spDc = spDc,
            spKey = spKey,
            health = Health.CHECKING,
        ).also { created -> synchronized(lock) { accounts += created } }
        com.music.spotui.stream.PlaybackAccounts.adopt(context, DIRECT_PREFIX + entry.id)
        saved.edit()
            .putString(KEY_DIRECT_ACCOUNT, entry.id)
            .putBoolean(KEY_EXCLUDE_MAIN, true)
            .putBoolean(KEY_DIRECT_MIGRATED, true)
            .apply()
        save(context)
        if (existing == null) scope.launch { verify(context, entry) }
        Log.i(TAG, "Moved the separate playback account into the Spotify accounts list")
    }
}
