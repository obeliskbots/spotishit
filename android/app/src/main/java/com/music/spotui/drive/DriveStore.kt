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
package com.music.spotui.drive

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the app knows about its connection with Google Drive and what the listener chose for it
 * (`spotishit_drive`). It holds no access token: Google Play services keep the access.
 */
object DriveStore {

    /** Why nothing is saved at the moment. */
    enum class Problem { SIGNED_OUT, FULL }

    /** The connection as the pages show it. */
    data class State(
        val connected: Boolean = false,
        val name: String = "",
        val email: String = "",
        val photo: String = "",
        /** Bytes used in the account and its limit; 0 when there is none or it is not known. */
        val used: Long = 0L,
        val limit: Long = 0L,
        /** Whether played songs are kept in Drive, and whether they are sent over mobile data as well. */
        val keepsSongs: Boolean = true,
        val mobileData: Boolean = false,
        /** The most bytes that the listener lets songs take in Drive, or 0 for the usual amount. */
        val chosenRoom: Long = 0L,
        val songs: Int = 0,
        val songBytes: Long = 0L,
        val savedAt: Long = 0L,
        val problem: Problem? = null,
    ) {
        /** The most bytes that songs may take in Drive, as far as the account has them free. */
        val room: Long get() = free(allowed)

        /**
         * The same when a song is sent. What lies there already keeps its room, also when it is more
         * than this phone may use: another phone of the listener may use more.
         */
        internal val sendingRoom: Long get() = free(maxOf(allowed, songBytes))

        /** The most bytes the listener allows songs to take. */
        internal val allowed: Long get() = if (chosenRoom > 0L) chosenRoom else USUAL_ROOM

        private fun free(most: Long): Long =
            if (limit > 0L) (limit - used + songBytes - DriveSongs.SPARE).coerceIn(0L, most) else most
    }

    /** A gigabyte as Google Drive counts it. */
    const val GB = 1L shl 30
    const val USUAL_ROOM = 12 * GB

    private const val PREFS = "spotishit_drive"
    private const val DEVICE = "device"
    private const val PHONE = "device_of"
    private const val INTRO = "intro_shown"

    private val states = MutableStateFlow(State())
    private var loaded = false

    fun state(context: Context): StateFlow<State> {
        load(context)
        return states.asStateFlow()
    }

    /** The state right now, without waiting for a file after the first call. */
    fun now(context: Context): State {
        load(context)
        return states.value
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        val p = prefs(context)
        states.value = State(
            connected = p.getBoolean("connected", false),
            name = p.getString("name", "").orEmpty(),
            email = p.getString("email", "").orEmpty(),
            photo = p.getString("photo", "").orEmpty(),
            used = p.getLong("used", 0L),
            limit = p.getLong("limit", 0L),
            keepsSongs = p.getBoolean("songs", true),
            mobileData = p.getBoolean("mobile_data", false),
            chosenRoom = p.getLong("chosen_room", 0L),
            songs = p.getInt("song_count", 0),
            songBytes = p.getLong("song_bytes", 0L),
            savedAt = p.getLong("saved_at", 0L),
            problem = p.getString("problem", null)?.let { name -> Problem.entries.firstOrNull { it.name == name } },
        )
        loaded = true
    }

    /** Changes the state and stores it. */
    @Synchronized
    internal fun update(context: Context, change: (State) -> State) {
        load(context)
        val next = change(states.value)
        if (next == states.value) return
        states.value = next
        prefs(context).edit()
            .putBoolean("connected", next.connected)
            .putString("name", next.name)
            .putString("email", next.email)
            .putString("photo", next.photo)
            .putLong("used", next.used)
            .putLong("limit", next.limit)
            .putBoolean("songs", next.keepsSongs)
            .putBoolean("mobile_data", next.mobileData)
            .putLong("chosen_room", next.chosenRoom)
            .putInt("song_count", next.songs)
            .putLong("song_bytes", next.songBytes)
            .putLong("saved_at", next.savedAt)
            .putString("problem", next.problem?.name)
            .apply()
    }

    /**
     * The number this install names its own backup with. Android can copy the data of the app to
     * another phone, which then gets a number of its own; both would write to one backup otherwise.
     */
    @Synchronized
    internal fun device(context: Context): String {
        val p = prefs(context)
        val known = p.getString(DEVICE, null)
        val phone = phone(context)
        if (known != null && p.getString(PHONE, null) == phone) return known
        val device = known?.takeIf { !p.contains(PHONE) } ?: UUID.randomUUID().toString()
        adoptDevice(context, device)
        return device
    }

    /** Goes on with the backup of an earlier install on this phone. */
    internal fun adoptDevice(context: Context, device: String) =
        prefs(context).edit().putString(DEVICE, device).putString(PHONE, phone(context)).apply()

    /** What Android names this phone with for the app. It stays the same when the app is installed again. */
    private fun phone(context: Context): String =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()

    /** What a part of the backup looked like when it was saved, and when that was. */
    internal class Saved(val fingerprint: String, val at: Long)

    internal fun saved(context: Context, part: String): Saved =
        Saved(prefs(context).getString("saved_$part", "").orEmpty(), prefs(context).getLong("saved_at_$part", 0L))

    internal fun setSaved(context: Context, part: String, fingerprint: String) = prefs(context).edit()
        .putString("saved_$part", fingerprint).putLong("saved_at_$part", System.currentTimeMillis()).apply()

    /** Forgets what was saved, so that the next backup holds everything. */
    internal fun forgetSaved(context: Context) {
        val edit = prefs(context).edit()
        prefs(context).all.keys.filter { it.startsWith("saved_") }.forEach(edit::remove)
        edit.apply()
    }

    /** Whether the page that introduces the connection was shown on this install. */
    internal fun introShown(context: Context): Boolean = prefs(context).getBoolean(INTRO, false)

    internal fun markIntroShown(context: Context) = prefs(context).edit().putBoolean(INTRO, true).apply()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads the stored state again; used by unit tests. */
    @Synchronized
    internal fun resetForTest() {
        loaded = false
        states.value = State()
    }
}
