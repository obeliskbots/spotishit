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

package com.music.spotui.diag

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PublicFiles
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Keeps a rolling copy of this app's own log output on the device so a user can send it for
 * troubleshooting without a computer. Android only lets an app read its own log lines. The copy is
 * limited to four files of 2 MiB in the app's private storage, and nothing leaves the device unless
 * the user shares it from Settings > About.
 *
 * From Android 11 on, each process of the app writes its lines to the copy itself. Android 10 has a
 * `logcat` process do it, for which the system's log has to look through the lines of all apps
 * whenever one of them writes a line.
 */
object DiagnosticLog {
    private const val TAG = "DiagnosticLog"
    private const val DIR = "logs"
    private const val FILE = "app.log"
    private const val ROTATE_KIB = 2048
    private const val ROTATE_COUNT = 3

    /** Frequent messages of the framework's drawing are left out, so playback lines stay longer. */
    private val QUIET_TAGS = listOf("View", "InsetsController", "ImeTracker", "AidlBufferPool", "Kumiho-Kumiho")

    private val started = AtomicBoolean()

    /**
     * Starts the background log recorder once per process. Safe to call more than once. Starting it
     * takes time, so it happens on its own thread; the main process begins with the lines the
     * system still holds, which include those written before the recorder runs.
     */
    @JvmStatic
    fun start(context: Context, mainProcess: Boolean) {
        if (!started.compareAndSet(false, true)) return
        thread(name = "spotishit-log", isDaemon = true) {
            try {
                val file = File(File(context.filesDir, DIR).apply { mkdirs() }, FILE).absolutePath
                val own = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                if (mainProcess) {
                    stopLeftovers(file)
                    if (own) logcat("-d", "-f", file).waitFor() else logcat("-f", file)
                }
                if (own) {
                    System.loadLibrary("spotmemory")
                    record(file, QUIET_TAGS.joinToString(" ", " ", " "), ROTATE_KIB * 1024, ROTATE_COUNT)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "log recorder did not start", error)
            }
        }
    }

    private fun logcat(vararg options: String): Process = ProcessBuilder(
        listOf("logcat", "-v", "threadtime", "-r", "$ROTATE_KIB", "-n", "$ROTATE_COUNT") + options + QUIET_TAGS.map { "$it:S" },
    ).redirectErrorStream(true).start()

    /**
     * Writes each line that this process logs from now on to [file] as well, except those of
     * [quietTags], which stand between spaces. A file of [bytes] is renamed, and [older] of these are
     * kept. Android 11 or newer is needed.
     */
    @JvmStatic
    private external fun record(file: String, quietTags: String, bytes: Int, older: Int)

    /**
     * Stops recorders that outlived an earlier process of this app. Some systems end the app
     * without its child processes; each of those recorders would keep running and write every
     * line to [file] once more. Only processes of this app's own user can be seen and stopped.
     */
    private fun stopLeftovers(file: String) {
        val processes = File("/proc").listFiles { entry -> entry.name.all(Char::isDigit) } ?: return
        for (process in processes) {
            val command = runCatching { File(process, "cmdline").readText() }.getOrNull() ?: continue
            if (isRecorder(command, file)) android.os.Process.killProcess(process.name.toInt())
        }
    }

    /** Whether [command], the arguments of a process separated by NUL, records to [file]. */
    internal fun isRecorder(command: String, file: String): Boolean {
        val arguments = command.split('\u0000')
        return arguments.first().substringAfterLast('/') == "logcat" && file in arguments
    }

    /**
     * Writes the recorded log, oldest part first, to Downloads/Spotishit and opens the share sheet.
     * Values that look like credentials or e-mail addresses are replaced before writing.
     */
    @JvmStatic
    fun share(context: Context) {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            val uri = try {
                save(app)
            } catch (error: Throwable) {
                Log.w(TAG, "saving the log failed", error)
                null
            }
            main.post {
                if (uri == null) {
                    com.music.spotui.update.AppNotice.error(Lang.t("Couldn't save the log"))
                    return@post
                }
                com.music.spotui.update.AppNotice.success(Lang.t("Log saved to Downloads"))
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "Spotishit log")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val chooser = Intent.createChooser(send, Lang.t("Share log"))
                if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(chooser)
                } catch (error: Throwable) {
                    Log.w(TAG, "opening the share sheet failed", error)
                }
            }
        }, "spotishit-log-share").start()
    }

    private fun save(app: Context): android.net.Uri? {
        val text = redact(collect(app))
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "spotishit-log-$stamp.txt"
        val folder = Environment.DIRECTORY_DOWNLOADS + "/Spotishit"
        if (PublicFiles.direct) {
            if (!PublicFiles.allowed(app, ask = true)) return null
            return PublicFiles.create(app, folder, name) { it.write(text.toByteArray(Charsets.UTF_8)) }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: return null
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }

    private fun collect(app: Context): String {
        val out = StringBuilder()
        val version = try {
            app.assets.open("spotishit-release").bufferedReader().use { it.readLine() }
        } catch (_: Throwable) {
            "?"
        }
        out.append("Spotishit ").append(version)
            .append(" | Android ").append(Build.VERSION.RELEASE)
            .append(" | ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" | saved ").append(Date()).append('\n')
        val dir = File(app.filesDir, DIR)
        // Rotated parts are named app.log.1 (newest) to app.log.N (oldest).
        val parts = (ROTATE_COUNT downTo 1).map { File(dir, "$FILE.$it") } + File(dir, FILE)
        var recorded = false
        for (part in parts) {
            if (!part.isFile) continue
            recorded = true
            out.append("\n----- ").append(part.name).append(" -----\n")
            out.append(part.readText(Charsets.UTF_8))
        }
        if (!recorded) {
            // The recorder was not running; include what the system buffer still holds for this app.
            out.append("\n----- logcat buffer -----\n")
            val dump = ProcessBuilder("logcat", "-d", "-v", "threadtime").redirectErrorStream(true).start()
            out.append(dump.inputStream.bufferedReader().use { it.readText() })
        }
        return out.toString()
    }

    private val secretPatterns = listOf(
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+") to "$1[hidden]",
        Regex("(?i)\\b(sp_dc|sp_key|sp_t|access_?token|refresh_?token|client_?token|authorization|cookie|password|secret|api_?key|token)(\"?\\s*[:=]\\s*\"?)[^\\s\"',;&}]{6,}") to "$1$2[hidden]",
        Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}") to "[email]",
        Regex("[A-Za-z0-9_\\-]{120,}") to "[long value hidden]",
    )

    private fun redact(text: String): String =
        secretPatterns.fold(text) { acc, (pattern, replacement) -> pattern.replace(acc, replacement) }
}
