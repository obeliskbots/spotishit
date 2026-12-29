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
package com.music.spotui.downloads

import com.music.spotui.stream.MusicFolder
import com.music.spotui.data.preferences.indexedDownloadPath
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.bumpRecognitionRevision
import com.music.spotui.data.preferences.removeDownload
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.PublicFiles
import com.music.spotui.threads.Workers
import java.io.File

/**
 * Removes downloaded songs from the phone: the file, its entry in the download index, its source
 * record and its row in the media library.
 *
 * Files this install saved are removed at once. Android does not let an app remove a shared file
 * it did not create (for example one saved by an earlier install of the app), so those files are
 * collected into one system confirmation, the same request the duplicate finder uses. Nothing is
 * removed from a streaming service or a playlist; only the copies on the phone go.
 */
object DownloadDeletion {

    private const val TAG = "SpotishitDownloads"

    private val worker = Workers.single("spotishit-remove-downloads")
    private val main = Handler(Looper.getMainLooper())

    /** One song to remove and the file that holds it. */
    data class Target(val song: SongsModel, val path: String)

    /**
     * The outcome of [delete]: how many songs were removed, and, when some files need the
     * listener's approval, the system request to show and the songs it covers. [failed] counts
     * files that could not be removed and need no request (for example before Android 11, which
     * has no request for several files at once).
     */
    class Outcome(val removed: Int, val approval: IntentSender?, val waiting: List<Target>, val failed: Int)

    /** The saved file of each song in [songs] that has one. Reads the disk; call off the main thread. */
    fun targetsFor(context: Context, songs: List<SongsModel>): List<Target> {
        val app = context.applicationContext
        return songs.mapNotNull { song ->
            // A file that only plays as this song can be the listener's own music elsewhere on the
            // phone. It is removed only when it sits where Spotishit saves.
            val path = runCatching {
                indexedDownloadPath(app, song, song.url)
                    ?: savedPlaybackPath(app, song, song.url)?.takeIf { DownloadFolder.isDocument(it) || inSaveFolder(app, it) }
            }.getOrNull()
            path?.takeIf { it.isNotBlank() && (!it.startsWith("content://") || DownloadFolder.isDocument(it)) }?.let { Target(song, it) }
        }
    }

    private fun inSaveFolder(context: Context, path: String): Boolean {
        val file = File(path).canonicalFile
        if (file.path.startsWith(MusicFolder.directory(context).path + File.separator)) return true
        return DownloadRecognition.isAppPrivatePath(context, file) ||
            DownloadRecognition.isInManagedPublicFolder(context, file)
    }

    /** Removes [targets]. Reads and writes the disk; call off the main thread. */
    fun delete(context: Context, targets: List<Target>): Outcome {
        val app = context.applicationContext
        var removed = 0
        var failed = 0
        val waiting = ArrayList<Target>()
        val uris = ArrayList<Uri>()
        val gone = ArrayList<String>()
        for (target in targets) {
            if (DownloadFolder.isDocument(target.path)) {
                if (DownloadFolder.remove(app, target.path)) {
                    forget(app, target)
                    gone += target.path
                    removed++
                } else {
                    failed++
                }
                continue
            }
            val file = File(target.path)
            if (!file.exists() || runCatching { file.delete() }.getOrDefault(false) || !file.exists()) {
                forget(app, target)
                gone += target.path
                removed++
                continue
            }
            val uri = mediaUri(app, file)
            if (uri == null) {
                failed++
                continue
            }
            // Android 8 and 9 have no request for one file; the storage permission covers all of them.
            PublicFiles.allowed(app, true)
            val deleted = runCatching { PublicFiles.delete(app, uri) > 0 }.getOrDefault(false)
            if (deleted || !file.exists()) {
                forget(app, target)
                gone += target.path
                removed++
            } else {
                uris += uri
                waiting += target
            }
        }
        val approval = if (uris.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { MediaStore.createDeleteRequest(app.contentResolver, uris).intentSender }.getOrNull()
        } else {
            null
        }
        if (approval == null) failed += waiting.size
        if (removed > 0) changed(app, gone)
        Log.i(TAG, "downloads removed=$removed waiting=${if (approval != null) waiting.size else 0} failed=$failed")
        return Outcome(removed, approval, if (approval != null) waiting else emptyList(), failed)
    }

    /**
     * Finishes removing [waiting] after the listener approved the system request: the files are
     * gone by then, so only the records are cleared. Returns how many were removed. Call off the
     * main thread.
     */
    fun approved(context: Context, waiting: List<Target>): Int {
        val app = context.applicationContext
        var removed = 0
        val gone = ArrayList<String>()
        for (target in waiting) {
            if (!File(target.path).exists()) {
                forget(app, target)
                gone += target.path
                removed++
            }
        }
        if (removed > 0) changed(app, gone)
        return removed
    }

    /**
     * Shows Android's request to remove files the app may not remove by itself, and reports whether
     * the listener approved it. The launcher is registered for this one request and released after.
     */
    fun ask(activity: ComponentActivity, sender: IntentSender, onResult: (Boolean) -> Unit) {
        val key = "spotishit-remove-downloads-" + SystemClock.elapsedRealtimeNanos()
        var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
        launcher = activity.activityResultRegistry.register(key, ActivityResultContracts.StartIntentSenderForResult()) { result ->
            launcher?.unregister()
            onResult(result.resultCode == Activity.RESULT_OK)
        }
        runCatching { launcher.launch(IntentSenderRequest.Builder(sender).build()) }.onFailure {
            launcher.unregister()
            onResult(false)
        }
    }

    /**
     * Removes the files [targets] lists and calls [done] on the main thread with the number of
     * songs removed. [targets] runs on a background thread, so it may read the disk. Files the app
     * may not remove by itself are removed only after the listener approves Android's request,
     * which is shown through the activity of [context]; without one those files stay.
     */
    fun remove(context: Context, targets: () -> List<Target>, done: (Int) -> Unit) {
        val app = context.applicationContext
        val activity = activityOf(context)
        worker.execute {
            val outcome = runCatching { delete(app, targets()) }
                .onFailure { Log.w(TAG, "Removing downloads failed", it) }
                .getOrNull()
            main.post {
                val sender = outcome?.approval
                if (outcome == null || sender == null || activity == null) {
                    done(outcome?.removed ?: 0)
                    return@post
                }
                ask(activity, sender) { ok ->
                    if (!ok) {
                        done(outcome.removed)
                        return@ask
                    }
                    worker.execute {
                        val more = runCatching { approved(app, outcome.waiting) }.getOrDefault(0)
                        main.post { done(outcome.removed + more) }
                    }
                }
            }
        }
    }

    /** Removes the saved file of [song] and calls [onRemoved] on the main thread once it is gone. */
    fun remove(context: Context, song: SongsModel, onRemoved: () -> Unit) {
        remove(context, { targetsFor(context, listOf(song)) }) { removed ->
            if (removed > 0) onRemoved()
        }
    }

    /** The activity that [context] belongs to, or null when it belongs to none. */
    fun activityOf(context: Context): ComponentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is ComponentActivity) return current
            current = current.baseContext
        }
        return null
    }

    /** Clears every record of a removed download and asks the media library to drop its row. */
    private fun forget(app: Context, target: Target) {
        runCatching { removeDownload(app, target.song.id.toString()) }
        DownloadSources.remove(app, target.song.url)
        KeptDownloads.removed(app, target.song.url)
        main.post {
            // A new copy of the song that is still on its way would bring it back.
            SongPlayer.cancelDownloads(listOf(target.song.url))
            SongPlayer.downloadCalledOff(target.song.url)
        }
        runCatching { MediaScannerConnection.scanFile(app, arrayOf(target.path), null, null) }
    }

    private fun changed(app: Context, gone: List<String>) {
        DownloadRecognition.forgetFiles(app, gone)
        DownloadRecognition.scheduleRefresh(app)
        bumpRecognitionRevision()
    }

    /** The media library row of [file], found by its path, or null when it has none. */
    private fun mediaUri(app: Context, file: File): Uri? = runCatching {
        val path = file.canonicalPath
        val table = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        app.contentResolver.query(table, arrayOf(MediaStore.Audio.Media._ID), "${MediaStore.MediaColumns.DATA} = ?", arrayOf(path), null)
            ?.use { cursor -> if (cursor.moveToFirst()) ContentUris.withAppendedId(table, cursor.getLong(0)) else null }
    }.getOrNull()
}
