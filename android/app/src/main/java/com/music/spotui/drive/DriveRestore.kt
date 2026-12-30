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
import android.util.Log
import com.music.spotui.AppUse
import com.music.spotui.data.AtomicFiles
import com.music.spotui.net.SharedHttp
import com.music.spotui.tvsync.ExtensionSetup
import com.music.spotui.tvsync.SyncedExtensions
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/** The parts of a restored backup that wait for the app to start again (`no_backup/drive-restore`). */
internal object DriveRestore {
    private const val TAG = "SpotishitDrive"

    /** How often an extension that could not be installed is tried. The store may not have it any more. */
    private const val TRIES = 3

    /** At how many starts the listening history is put in its place before it is given up. */
    private const val HISTORY_TRIES = 10
    private val json = Json { ignoreUnknownKeys = true }

    private fun folder(context: Context) = File(context.applicationContext.noBackupFilesDir, "drive-restore")

    /** Where the unpacked listening history waits. */
    fun listening(context: Context) = File(folder(context), "files")

    private fun extensions(context: Context) = File(folder(context), "extensions.json")

    /** How often the extensions were tried. */
    private fun tries(context: Context) = File(folder(context), "tries")

    /** Whether something still waits, so what the phone holds now is less than its backup. */
    fun waits(context: Context): Boolean = folder(context).isDirectory

    /** Forgets what waits, before another backup is restored. */
    fun clear(context: Context) {
        folder(context).deleteRecursively()
    }

    /** Installs [wanted] after the next start. A later call adds what the extensions are set to. */
    fun installLater(context: Context, wanted: SyncedExtensions) {
        val file = extensions(context)
        val known = read(file)
        val joined = known?.copy(
            bundles = join(known.bundles, wanted.bundles) { it.id },
            orpheon = join(known.orpheon, wanted.orpheon) { it.id },
        ) ?: wanted
        file.parentFile?.mkdirs()
        AtomicFiles.writeText(file, json.encodeToString(SyncedExtensions.serializer(), joined))
    }

    /** [first] with every entry that [second] has as well taken from there. */
    private fun <T> join(first: List<T>, second: List<T>, id: (T) -> String): List<T> =
        (first.associateBy(id) + second.associateBy(id)).values.toList()

    private fun read(file: File): SyncedExtensions? = runCatching {
        json.decodeFromString(SyncedExtensions.serializer(), file.readText())
    }.getOrNull()

    /** Puts everything in its place; called at the start of the app, before the files are read. */
    fun finish(context: Context) {
        if (!folder(context).isDirectory) return
        val files = listening(context)
        if (files.isDirectory) {
            val taken = runCatching { ListeningPart.take(context, files) }
                .onFailure { Log.w(TAG, "history not restored: ${it.message}") }.isSuccess
            // What could not be put in its place, for example on a full phone, waits for the next
            // start. Until then no backup is made, so the whole history in Drive is not replaced.
            if (!taken && keepsWaiting(context)) return
            files.deleteRecursively()
            File(folder(context), "history-tries").delete()
        }
        if (extensions(context).isFile) AppUse.whenUsed { Drive.worker.execute { install(context) } } else clear(context)
    }

    /** Counts a start at which the history could not be put in its place; false after the last try. */
    private fun keepsWaiting(context: Context): Boolean {
        val counter = File(folder(context), "history-tries")
        val tried = 1 + (runCatching { counter.readText().toInt() }.getOrNull() ?: 0)
        if (tried >= HISTORY_TRIES) return false
        // A count that cannot be written on a full phone leaves one try more, never one less.
        runCatching { AtomicFiles.writeText(counter, tried.toString()) }
        return true
    }

    /** Installs the extensions from the store. Without a connection they wait for another start. */
    private fun install(context: Context) {
        val wanted = read(extensions(context)) ?: return clear(context)
        if (!SharedHttp.internetAllowed()) return
        val installed = runCatching { runBlocking { ExtensionSetup.install(context, wanted) } }
            .onFailure { Log.w(TAG, "extensions not restored: ${it.message}") }.getOrNull() ?: return
        Log.i(TAG, "restored $installed extension(s)")
        settle(context, ExtensionSetup.missing(wanted))
    }

    /**
     * Has the extensions that are still [missing] wait for the next start, for example when the
     * connection was lost between two of them. Without them the next backup would not hold them or
     * their keys any more.
     */
    internal fun settle(context: Context, missing: SyncedExtensions) {
        val tried = 1 + (runCatching { tries(context).readText().toInt() }.getOrNull() ?: 0)
        if (tried >= TRIES || missing.bundles.isEmpty() && missing.orpheon.isEmpty()) return clear(context)
        AtomicFiles.writeText(extensions(context), json.encodeToString(SyncedExtensions.serializer(), missing))
        AtomicFiles.writeText(tries(context), tried.toString())
    }
}
