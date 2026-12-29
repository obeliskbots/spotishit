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

package com.music.spotui.stream

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The phone's public folders (Music, Pictures, Download) on Android 8 and 9.
 *
 * From Android 10 on the media library creates files in these folders for an app, and the app needs
 * no permission for its own files. Older versions have neither folders in library rows nor rows
 * that are being written: there the app writes the file itself, which needs the storage
 * permission, and has the library read it afterwards. The permission is asked for when the first
 * file is to be written, never at the start. When it is refused, downloads stay in the app's own
 * storage.
 *
 * All functions except [ask] read or write the disk and wait; call them off the main thread.
 */
object PublicFiles {

    private const val PREFS = "spotishit_music_folder"
    private const val ASKED = "asked_write_access"
    private const val ANSWER_SECONDS = 120L
    private const val SCAN_SECONDS = 15L

    private val main = Handler(Looper.getMainLooper())

    /** Has the media library read the file at a path, and passes on its row. Replaced by tests. */
    internal var scanner: (Context, String, (Uri?) -> Unit) -> Unit = { context, path, done ->
        MediaScannerConnection.scanFile(context.applicationContext, arrayOf(path), null) { _, uri -> done(uri) }
    }

    /** The request on screen, or null. Changed with the lock of this object. */
    private var question: CompletableFuture<Boolean>? = null

    /** Whether a request waits for its answer. */
    internal val asking: Boolean
        @Synchronized get() = question != null

    /** Whether the app writes files in public folders itself on this version of Android. */
    @JvmStatic
    val direct: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    private fun granted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * Asks for the storage permission when a download starts, so that the answer is there when the
     * file is saved. Asked once; a refusal is not asked again by later downloads. Does nothing on
     * Android 10 and later, when the permission is granted, or without a screen in front.
     */
    @JvmStatic
    fun ask(context: Context) {
        if (!direct || granted(context)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(ASKED, false)) return
        if (request() != null) prefs.edit().putBoolean(ASKED, true).apply()
    }

    /**
     * Whether files may be written into the public folders. Waits for the answer while the request
     * is on screen. With [ask] the request is shown when it is not; that is for actions which only
     * write a public file, such as an export.
     */
    @JvmStatic
    fun allowed(context: Context, ask: Boolean): Boolean {
        if (!direct || granted(context)) return true
        val open = if (ask) request() else synchronized(this) { question }
        if (open != null && Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { open.get(ANSWER_SECONDS, TimeUnit.SECONDS) }
        }
        return granted(context)
    }

    /** Shows the system's permission request over the activity in front, or returns the one already shown. */
    @Synchronized
    private fun request(): CompletableFuture<Boolean>? {
        question?.let { return it }
        val activity = Foreground.current() as? ComponentActivity ?: return null
        val answer = CompletableFuture<Boolean>()
        question = answer
        main.post {
            val key = "spotishit-public-files-" + SystemClock.elapsedRealtimeNanos()
            var launcher: ActivityResultLauncher<String>? = null
            var destroyed: LifecycleEventObserver? = null
            fun finish(ok: Boolean) {
                destroyed?.let(activity.lifecycle::removeObserver)
                launcher?.unregister()
                synchronized(this) { question = null }
                answer.complete(ok)
            }
            runCatching {
                check(activity.lifecycle.currentState != Lifecycle.State.DESTROYED)
                // The answer goes to the activity that asked. When that one is made anew, for
                // example for another text size, no answer comes any more.
                destroyed = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_DESTROY) finish(granted(activity))
                }.also(activity.lifecycle::addObserver)
                launcher = activity.activityResultRegistry
                    .register(key, ActivityResultContracts.RequestPermission()) { ok -> finish(ok) }
                launcher?.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }.onFailure { finish(false) }
        }
        return answer
    }

    /**
     * Writes a new file [name] into [folder], a path such as "Music/Spotishit", and returns its row
     * in the media library. A file that is already there is kept and the new one gets a number, as
     * the library does it on newer versions. The file has a hidden name until it is complete.
     * For [direct] only.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun create(context: Context, folder: String, name: String, write: PublicFileWriter): Uri {
        if (!allowed(context, false)) throw IOException("Storage permission is missing")
        @Suppress("DEPRECATION")
        val directory = File(Environment.getExternalStorageDirectory(), folder)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Public folder is unavailable")
        val unfinished = File.createTempFile(".spotishit-", ".part", directory)
        try {
            unfinished.outputStream().use { output ->
                write.write(output)
                output.flush()
                output.fd.sync()
            }
            require(File(name).name == name && name.isNotBlank())
            var file = freeName(directory, name)
            while (!file.createNewFile()) file = freeName(directory, name)
            try {
                // The destination is our exclusive reservation. File.renameTo cannot
                // replace an existing destination on Windows.
                java.nio.file.Files.move(unfinished.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                return scan(context, file) ?: throw IOException("Public file could not be registered")
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        } finally {
            unfinished.delete()
        }
    }

    /** [name], or "name (1).ext", "name (2).ext" and so on when the folder has a file of that name. */
    internal fun freeName(directory: File, name: String): File {
        val first = File(directory, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        for (number in 1..999) {
            val next = File(directory, name.substring(0, dot) + " ($number)" + name.substring(dot))
            if (!next.exists()) return next
        }
        throw IOException("Public folder has too many files of this name")
    }

    /** Has the media library read [file] again and returns its row, or null when it has none. */
    @JvmStatic
    fun scan(context: Context, file: File): Uri? {
        val row = CompletableFuture<Uri?>()
        scanner(context, file.path) { row.complete(it) }
        return runCatching { row.get(SCAN_SECONDS, TimeUnit.SECONDS) }.getOrNull()
    }

    /**
     * Removes the file behind the media library row [uri] and returns how many files were removed.
     * On Android 8 and 9 the library only forgets a song, so the file is deleted first; when that
     * is not possible the row stays too.
     */
    @JvmStatic
    fun delete(context: Context, uri: Uri): Int {
        val resolver = context.contentResolver
        if (direct) {
            val path = resolver.query(uri, arrayOf("_data"), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            val file = path?.let(::File)
            if (file != null && file.exists() && !file.delete()) return 0
        }
        return resolver.delete(uri, null, null)
    }
}

/** Writes the content of a new public file. */
fun interface PublicFileWriter {
    @Throws(IOException::class)
    fun write(output: OutputStream)
}
