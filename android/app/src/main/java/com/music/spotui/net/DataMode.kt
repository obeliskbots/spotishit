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

package com.music.spotui.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How much mobile data Spotishit may use, chosen by the listener.
 *
 * - [NORMAL]: everything works as usual.
 * - [SAVER]: on a metered connection (mobile data, or a hotspot Android marks as metered) a song
 *   plays from any whole copy on the phone and otherwise streams at the smallest size its sources
 *   have. Only the start of the next song is fetched ahead, so it begins at once. Canvas videos,
 *   saving songs by itself and other extras wait for Wi-Fi, and the hidden "Count plays on
 *   Spotify" page runs only on Wi-Fi, where it catches up on the plays it missed. On Wi-Fi
 *   Spotishit works as usual.
 * - [OFFLINE]: Spotishit uses no internet connection at all, even when one is available. Saved
 *   songs, cached pages and everything on the phone keep working. Requests fail at once instead
 *   of being sent: [com.music.spotui.update.NetworkNotice.isOffline] reports offline, so every
 *   feature that already handles a lost connection behaves as it does without one, and the
 *   shared HTTP clients refuse requests to the internet.
 *
 * "Start offline" makes every start of the app begin in [OFFLINE]; the listener can go online
 * from Home for the rest of that run. The choice is kept in `spotishit_data_mode`.
 */
object DataMode {
    const val NORMAL = 0
    const val SAVER = 1
    const val OFFLINE = 2

    private const val PREFS = "spotishit_data_mode"
    private const val KEY_MODE = "mode"
    private const val KEY_START_OFFLINE = "start_offline"
    private const val KEY_PROMPTED = "metered_prompted_at"
    private const val KEY_PROMPT_COUNT = "metered_prompts"

    /** How long after the mobile data suggestion was answered it may be shown again. */
    private const val PROMPT_AGAIN_MS = 21L * 24 * 60 * 60 * 1000

    /** The suggestion is shown at most this many times in all. */
    private const val MAX_PROMPTS = 2

    private val modeFlow = MutableStateFlow(NORMAL)

    /** The mode for this run of the app. */
    val state: StateFlow<Int> = modeFlow.asStateFlow()

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Runnable>()

    @Volatile
    private var started = false

    @Volatile
    private var app: Context? = null

    /**
     * Reads the stored mode once per process. With "Start offline" on, this run begins offline
     * whatever mode was stored. Safe to call more than once.
     */
    @JvmStatic
    fun init(context: Context) {
        if (started) return
        synchronized(this) {
            if (started) return
            val appContext = context.applicationContext
            app = appContext
            val prefs = prefs(appContext)
            val stored = prefs.getInt(KEY_MODE, NORMAL).coerceIn(NORMAL, OFFLINE)
            modeFlow.value = if (prefs.getBoolean(KEY_START_OFFLINE, false)) OFFLINE else stored
            started = true
        }
    }

    /** The mode for this run. */
    @JvmStatic
    fun mode(): Int {
        if (!started) app?.let { init(it) } ?: runCatching { com.music.spotui.MyApplication.instance }.getOrNull()?.let { init(it) }
        return modeFlow.value
    }

    /** True while the listener has put Spotishit offline. Cheap; read on any thread. */
    @JvmStatic
    fun offlineNow(): Boolean = started && modeFlow.value == OFFLINE

    /**
     * True when Spotishit should spend as little data as it can right now: in [OFFLINE], and in
     * [SAVER] while the connection is metered.
     */
    @JvmStatic
    fun savingNow(context: Context?): Boolean = when (mode()) {
        OFFLINE -> true
        SAVER -> context?.let { MeteredNetwork.isMetered(it) } ?: true
        else -> false
    }

    /** True in [SAVER] while the connection is metered. Cheap; read while the screen is drawn. */
    @JvmStatic
    fun saverNow(context: Context): Boolean = mode() == SAVER && MeteredNetwork.isMetered(context)

    /** Chooses [value] for this run and as the stored mode. */
    @JvmStatic
    fun set(context: Context, value: Int) {
        init(context)
        val mode = value.coerceIn(NORMAL, OFFLINE)
        prefs(context).edit().putInt(KEY_MODE, mode).apply()
        if (modeFlow.value == mode) return
        modeFlow.value = mode
        for (listener in listeners) runCatching { listener.run() }
    }

    /** Whether every start of the app begins offline. */
    @JvmStatic
    fun startOffline(context: Context): Boolean = prefs(context).getBoolean(KEY_START_OFFLINE, false)

    @JvmStatic
    fun setStartOffline(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_START_OFFLINE, on).apply()
    }

    /** Runs [listener] after each change of mode, on the thread that made it. */
    @JvmStatic
    fun addListener(listener: Runnable) {
        listeners.addIfAbsent(listener)
    }

    /** True when the active connection is metered (mobile data, or a metered hotspot or Wi-Fi). */
    @JvmStatic
    fun metered(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = ActiveNetwork.capabilities(manager) ?: return@runCatching false
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED) ||
            MeteredNetwork.isBuiltIn(context)
    }.getOrDefault(false)

    private fun vpnAlone(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        manager.getNetworkCapabilities(manager.activeNetwork)?.let(ActiveNetwork::isVpnAlone) ?: false
    }.getOrDefault(false)

    /** True when Android's own Data Saver is on and limits this app on metered connections. */
    @JvmStatic
    fun androidDataSaver(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        manager.isActiveNetworkMetered &&
            manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }.getOrDefault(false)

    /**
     * Whether to suggest Data saver now: the app is in [NORMAL], the connection is metered, and
     * the suggestion was not answered in the last three weeks or shown twice already. A VPN that
     * no network carries is reported as metered too, but it says nothing about mobile data.
     */
    @JvmStatic
    fun shouldSuggest(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (mode() != NORMAL || !metered(context) || vpnAlone(context)) return false
        val prefs = prefs(context)
        return suggestionDue(prefs.getLong(KEY_PROMPTED, 0L), prefs.getInt(KEY_PROMPT_COUNT, 0), now)
    }

    /** Records that the suggestion was shown and answered. */
    @JvmStatic
    fun suggestionAnswered(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        prefs.edit()
            .putLong(KEY_PROMPTED, now)
            .putInt(KEY_PROMPT_COUNT, prefs.getInt(KEY_PROMPT_COUNT, 0) + 1)
            .apply()
    }

    /** The suggestion rule on its own, for tests. */
    internal fun suggestionDue(lastAnswered: Long, count: Int, now: Long): Boolean =
        count < MAX_PROMPTS && (lastAnswered == 0L || now - lastAnswered >= PROMPT_AGAIN_MS)

    /** Short name of [mode] for chips and settings rows. */
    @JvmStatic
    fun name(mode: Int): String = when (mode) {
        SAVER -> "Data saver"
        OFFLINE -> "Offline"
        else -> "Online"
    }

    /** What the "Data saver" rows of Settings and the profile panel say about [mode]. */
    @JvmStatic
    fun saverState(mode: Int): String = when (mode) {
        SAVER -> "On"
        OFFLINE -> "Offline"
        else -> "Off"
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
