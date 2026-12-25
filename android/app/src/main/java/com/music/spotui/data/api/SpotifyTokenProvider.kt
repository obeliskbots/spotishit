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
import android.os.SystemClock
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import com.metrolist.spotify.models.SpotifyInternalToken
import com.music.spotui.threads.BlockingCalls
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps the [Spotify] client supplied with a valid web access token.
 *
 * A token is minted from the stored `sp_dc` cookie (and the optional `sp_key`
 * cookie) through [SpotifyAuth.fetchAccessToken]. The token is reused until
 * one minute before its reported expiry, after which the next call mints a new
 * one. Calls are serialised so that concurrent callers share one request, also when it fails.
 *
 * Each token is bound to the session it was minted for. [SpotifySession.setSpDc] brackets
 * a change of the stored cookie with [beginSessionChange] and [endSessionChange]; the token
 * of the previous session is dropped at once, and a token whose request started before the
 * change is discarded when it arrives instead of being installed for the new session.
 *
 * While the sign-in service fails, a token is asked for after growing pauses ([RetryPause]) that
 * all callers share, and the token held stays in use until it really expires.
 */
object SpotifyTokenProvider {
    private const val TAG = "SpotifyTokenProvider"

    /** Refresh margin before the reported expiry, in milliseconds. */
    private const val EXPIRY_MARGIN_MS = 60_000L

    /**
     * Minimum time a freshly fetched token is reused before another fetch is attempted.
     * Prevents a tight refresh loop when the token endpoint returns a cached token whose
     * remaining lifetime is already inside [EXPIRY_MARGIN_MS].
     */
    private const val MIN_TOKEN_REUSE_MS = 30_000L

    /** The longest a token is issued for. */
    private const val TOKEN_LIFETIME_MS = 60L * 60L * 1000L

    /** How long before its expiry a held token is no longer sent, when no new one could be fetched. */
    private const val LAST_USE_MS = 5_000L

    /** The pauses between requests while the sign-in service fails. The last one repeats. */
    private val FAILURE_PAUSES_MS = longArrayOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)

    /** Cooldown after a 401 primary token failure for the same sp_dc cookie. */
    private const val PRIMARY_401_COOLDOWN_MS = 60_000L

    /** How often [ensureToken] waits for a running session change, and for how long each time. */
    private const val SESSION_WAIT_ATTEMPTS = 50
    private const val SESSION_WAIT_MS = 20L

    /** The longest [readTokenBlocking] waits. */
    private const val BLOCKING_WAIT_MS = 12_000L

    private val mutex = Mutex()
    private val publicMutex = Mutex()

    /** Guards the token, its binding and the session counter against each other. */
    private val bindLock = Any()

    /** Counts session changes. The value is odd while a change is in progress. */
    private val sessionEpoch = AtomicLong()

    /** The primary token installed for the current session, and the session count it belongs to. */
    @Volatile
    private var boundToken: String? = null

    @Volatile
    private var boundEpoch: Long = -1L

    /** Failed requests for the session's token and for the anonymous one; see [mintFor]. */
    private val failures = AtomicInteger()
    private val publicFailures = AtomicInteger()

    private enum class Mint { OK, FAILED, SESSION_CHANGED }

    /** The request that mints a token from the session cookies; tests replace it. */
    @Volatile
    internal var tokenSource: suspend (spDc: String, spKey: String) -> Result<SpotifyInternalToken> =
        { spDc, spKey -> SpotifyAuth.fetchAccessToken(spDc, spKey) }

    /** The request for the anonymous catalog token; tests replace it. */
    @Volatile
    internal var publicTokenSource: suspend () -> Result<SpotifyInternalToken> = { SpotifyAuth.fetchAnonymousToken() }

    @Volatile
    private var expiresAtMs: Long = 0L
    private var primary401AtMs: Long = 0L
    private var failedSpDc: String = ""

    /** The pauses after failures that say nothing about the cookie, for each of the two tokens. */
    private val primaryPause = RetryPause(FAILURE_PAUSES_MS)
    private val publicPause = RetryPause(FAILURE_PAUSES_MS)

    init {
        NetworkNotice.addConnectivityListener { retryNow() }
    }

    @Volatile
    private var publicToken: String? = null

    @Volatile
    private var publicExpiresAtMs: Long = 0L

    /**
     * How long a token that expires at [reportedExpiryMs] is used at [nowMs], the device's date.
     * That date can be wrong by years and be put right later, so the result is never longer than
     * a token lasts, and the end of its use is kept on the clock that runs from the device's start.
     */
    internal fun lifetimeMs(reportedExpiryMs: Long, nowMs: Long): Long =
        (reportedExpiryMs - nowMs).coerceIn(EXPIRY_MARGIN_MS + MIN_TOKEN_REUSE_MS, TOKEN_LIFETIME_MS)

    private fun endOfUse(reportedExpiryMs: Long): Long =
        SystemClock.elapsedRealtime() + lifetimeMs(reportedExpiryMs, System.currentTimeMillis())

    /**
     * Returns true when [Spotify] holds a token that is still valid for the current
     * session or when a new token was minted for it. Returns false when no `sp_dc`
     * cookie is stored or when the token request fails. While the session changes,
     * the call waits for the change to finish and then serves the new session.
     */
    suspend fun ensureToken(context: Context): Boolean {
        repeat(SESSION_WAIT_ATTEMPTS) {
            val epoch = sessionEpoch.get()
            if ((epoch and 1L) == 1L) {
                delay(SESSION_WAIT_MS)
                return@repeat
            }
            when (mintFor(context, epoch)) {
                Mint.OK -> return true
                Mint.FAILED -> return false
                Mint.SESSION_CHANGED -> Unit
            }
        }
        return false
    }

    /**
     * Makes sure a token of the session counted as [epoch] is installed; see [ensureToken]. When a
     * request fails after the call was made ([failedBefore]), its result counts for this call too.
     */
    private suspend fun mintFor(context: Context, epoch: Long, failedBefore: Int = failures.get()): Mint = mutex.withLock {
        val now = SystemClock.elapsedRealtime()
        if (sessionEpoch.get() != epoch) return@withLock Mint.SESSION_CHANGED
        if (holdsValidToken(now)) return@withLock Mint.OK
        val spDc = SpotifySession.spDc(context)
        if (spDc.isBlank()) {
            Log.w(TAG, "No sp_dc cookie set — Spotify data unavailable")
            synchronized(bindLock) {
                if (sessionEpoch.get() == epoch && Spotify.accessToken != null) {
                    dropTokenLocked()
                }
            }
            return@withLock Mint.FAILED
        }
        if (spDc == failedSpDc && now - primary401AtMs < PRIMARY_401_COOLDOWN_MS) {
            return@withLock Mint.FAILED
        }
        // Callers that waited for a request that failed share its answer, and nobody asks again
        // before the pause has passed.
        if (failures.get() != failedBefore || primaryPause.running()) return@withLock if (holdsLivingToken()) Mint.OK else Mint.FAILED
        if (com.music.spotui.net.ActiveNetwork.awaitSilent(context)) return@withLock Mint.FAILED
        val spKey = SpotifySession.spKey(context)
        val res = tokenSource(spDc, spKey)
        com.music.spotui.stream.PlaybackStart.auditNetworkRequest(
            "token_refresh",
            "api/token",
            if (res.isSuccess) 200 else 0,
        )
        res.fold(
            onSuccess = { token ->
                var previousToken: String? = null
                val installed = synchronized(bindLock) {
                    // A token requested before a session change belongs to the previous session.
                    if (sessionEpoch.get() != epoch) return@synchronized false
                    previousToken = Spotify.accessToken
                    failedSpDc = ""
                    primary401AtMs = 0L
                    primaryPause.over()
                    expiresAtMs = endOfUse(token.accessTokenExpirationTimestampMs)
                    Spotify.accessToken = token.accessToken
                    boundToken = token.accessToken
                    boundEpoch = epoch
                    true
                }
                if (!installed) {
                    Log.d(TAG, "Discarded a token minted for a replaced session")
                    return@withLock Mint.SESSION_CHANGED
                }
                Log.d(TAG, "Spotify token refreshed")
                if (token.accessToken != previousToken) {
                    com.music.spotui.connect.ConnectManager.onTokenAvailable()
                }
                Mint.OK
            },
            onFailure = { error ->
                val sameSession = synchronized(bindLock) {
                    val same = sessionEpoch.get() == epoch
                    if (same && (error as? Spotify.SpotifyException)?.statusCode == 401) {
                        failedSpDc = spDc
                        primary401AtMs = SystemClock.elapsedRealtime()
                        primaryPause.over()
                        if (Spotify.accessToken != null) dropTokenLocked()
                    } else if (same && !NetworkNotice.isOffline(context)) {
                        primaryPause.failed()
                    }
                    same
                }
                Log.e(TAG, "Failed to fetch Spotify token", error)
                if (!sameSession) return@withLock Mint.SESSION_CHANGED
                failures.incrementAndGet()
                if (holdsLivingToken()) Mint.OK else Mint.FAILED
            },
        )
    }

    /**
     * True when [Spotify] holds the token installed for the current session and it has not
     * reached the refresh margin. A token placed on [Spotify] by other code is not trusted.
     */
    private fun holdsValidToken(now: Long): Boolean = synchronized(bindLock) { validTokenLocked(now) != null }

    /** True when the token held for the current session has not expired, though a new one is due. */
    private fun holdsLivingToken(): Boolean = synchronized(bindLock) { livingTokenLocked() != null }

    private fun livingTokenLocked(): String? = validTokenLocked(SystemClock.elapsedRealtime(), LAST_USE_MS)

    /**
     * The token installed for the current session, or null when it expires within [marginMs];
     * called with [bindLock] held.
     */
    private fun validTokenLocked(now: Long, marginMs: Long = EXPIRY_MARGIN_MS): String? {
        val epoch = sessionEpoch.get()
        val token = Spotify.accessToken
        val valid = (epoch and 1L) == 0L && token != null && token == boundToken && boundEpoch == epoch &&
            now < expiresAtMs - marginMs
        return if (valid) token else null
    }

    private fun dropTokenLocked() {
        Spotify.accessToken = null
        boundToken = null
        boundEpoch = -1L
        expiresAtMs = 0L
    }

    /**
     * Starts a change of the stored session cookie. The token of the previous session is
     * dropped, token requests that are running are discarded when they finish, and
     * [ensureToken] waits until [endSessionChange] is called. Calls must not overlap;
     * [SpotifySession.setSpDc] serialises them.
     */
    internal fun beginSessionChange() {
        synchronized(bindLock) {
            sessionEpoch.incrementAndGet()
            dropTokenLocked()
            primary401AtMs = 0L
            failedSpDc = ""
            primaryPause.over()
        }
    }

    /**
     * Ends the pauses after failures of the sign-in service, so the next caller asks at once: the
     * listener pressed Play, or the phone's connection changed.
     */
    @JvmStatic
    fun retryNow() {
        primaryPause.over()
        publicPause.over()
    }

    /** Whether the last request for the session's token failed for a reason other than its cookie. */
    fun serviceFails(): Boolean = primaryPause.failing()

    /** Ends the change started by [beginSessionChange]; the next token belongs to the new session. */
    internal fun endSessionChange() {
        synchronized(bindLock) {
            sessionEpoch.incrementAndGet()
        }
    }

    /**
     * Returns a bearer token suitable for read-only public catalog queries
     * (search, artist metadata, album pages). Uses the signed-in primary token
     * when available and falls back to a cached anonymous web-player token when
     * primary authentication is absent or rejected.
     */
    suspend fun ensureReadToken(context: Context): String? {
        if (ensureToken(context)) {
            val primary = synchronized(bindLock) { livingTokenLocked() }
            if (!primary.isNullOrBlank()) return primary
        }
        val failedBefore = publicFailures.get()
        return publicMutex.withLock {
            val now = SystemClock.elapsedRealtime()
            val cached = publicToken
            if (!cached.isNullOrBlank() && now < publicExpiresAtMs - EXPIRY_MARGIN_MS) {
                Spotify.publicAccessToken = cached
                return@withLock cached
            }
            if (publicFailures.get() != failedBefore || publicPause.running()) return@withLock null
            val res = publicTokenSource()
            res.fold(
                onSuccess = { token ->
                    publicPause.over()
                    publicToken = token.accessToken
                    publicExpiresAtMs = endOfUse(token.accessTokenExpirationTimestampMs)
                    Spotify.publicAccessToken = token.accessToken
                    Log.d(TAG, "Anonymous catalog token refreshed")
                    token.accessToken
                },
                onFailure = { error ->
                    publicFailures.incrementAndGet()
                    if (!NetworkNotice.isOffline(context)) publicPause.failed()
                    Log.w(TAG, "Failed to fetch anonymous catalog token", error)
                    null
                },
            )
        }
    }

    /**
     * [ensureReadToken] for Java code on a background thread. Returns null when there is no token
     * within [BLOCKING_WAIT_MS]; the request then still completes, so the next reader has the token.
     */
    fun readTokenBlocking(context: Context): String? =
        BlockingCalls.awaitOrNull(BLOCKING_WAIT_MS) { ensureReadToken(context) }

    /**
     * Returns true when either a valid primary token or a valid anonymous
     * catalog token is ready on [Spotify] for read-only catalog requests.
     */
    suspend fun ensurePublicCatalogToken(context: Context): Boolean =
        !ensureReadToken(context).isNullOrBlank()

    /** Returns true when the primary token of the current session is held and has not reached the refresh margin. */
    fun isTokenValid(): Boolean = holdsValidToken(SystemClock.elapsedRealtime())

    /**
     * Returns the currently valid token for read-only catalog requests without
     * performing network I/O, or null when a refresh is needed.
     */
    fun currentReadToken(): String? {
        val now = SystemClock.elapsedRealtime()
        // The token and its validity are read together, so a session change in between cannot
        // pair one session's check with another session's token.
        val primary = synchronized(bindLock) { validTokenLocked(now) }
        if (!primary.isNullOrBlank()) {
            return primary
        }
        val anon = publicToken
        if (!anon.isNullOrBlank() && now < publicExpiresAtMs - EXPIRY_MARGIN_MS) {
            return anon
        }
        return null
    }

    /**
     * Marks cached tokens as expired so the next read request mints a fresh token.
     */
    fun invalidateReadToken() {
        synchronized(bindLock) {
            expiresAtMs = 0L
            primary401AtMs = 0L
            failedSpDc = ""
        }
        publicToken = null
        publicExpiresAtMs = 0L
        Spotify.publicAccessToken = null
    }

    /** Places [accessToken] as the current session's token; returns the token it replaced. */
    private fun installLocked(accessToken: String, expiresAtMs: Long, epoch: Long): String? {
        val previous = Spotify.accessToken
        failedSpDc = ""
        primary401AtMs = 0L
        this.expiresAtMs = endOfUse(expiresAtMs)
        Spotify.accessToken = accessToken
        boundToken = accessToken
        boundEpoch = epoch
        return previous
    }

    /**
     * Installs a token that the sign-in screen minted for the session cookie [spDc]. It is
     * installed only while [spDc] is still the stored cookie and no session change is in
     * progress; otherwise it is dropped and the next request mints a token for the stored
     * session. Returns true when the token was installed.
     */
    fun installSessionToken(context: Context, spDc: String, accessToken: String, expiresAtMs: Long): Boolean {
        var previousToken: String? = null
        synchronized(bindLock) {
            val epoch = sessionEpoch.get()
            if ((epoch and 1L) == 1L || accessToken.isBlank() || SpotifySession.spDc(context) != spDc.trim()) return false
            previousToken = installLocked(accessToken, expiresAtMs, epoch)
        }
        if (accessToken != previousToken) {
            com.music.spotui.connect.ConnectManager.onTokenAvailable()
        }
        return true
    }
}
