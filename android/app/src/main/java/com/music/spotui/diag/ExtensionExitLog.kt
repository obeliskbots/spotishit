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

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.music.spotui.plugin.host.debug.ExtensionDebug
import java.util.concurrent.Executors

/**
 * Writes the recorded exit reasons of the isolated extension processes (`:extN`) to the app log.
 *
 * Extensions run in isolated processes with their own user ID, so their own log lines are not
 * part of the app's exported diagnostic log. Android keeps a record of why each process of the
 * app ended (crash, native crash, low memory, killed by the system, and so on). Reading those
 * records after an extension process ends lets the exported log show the cause.
 */
object ExtensionExitLog {
    private const val TAG = "SpotishitPlugins"
    private const val MAX_RECORDS = 16
    private const val MAX_TRACE_CHARS = 6_000
    private const val MAX_TRACE_LINES = 60
    private const val MAX_JOURNAL_TRACE_LINES = 25

    /** Must match ExtensionSlotService.CRASH_FILE in the plugin host. */
    private const val CRASH_FILE = "spotishit-diag/last-crash.txt"

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ext-exit-log").apply { isDaemon = true }
    }

    @Volatile
    private var lastLoggedTimestamp = 0L

    /** Logs extension process exits recorded since the last call. Runs off the calling thread. */
    fun report(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appContext = context.applicationContext
        worker.execute {
            runCatching { logNewExits(appContext) }
            runCatching { logCrashTraces(appContext) }
        }
    }

    private fun logNewExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val records = manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_RECORDS)
            .filter { it.processName.contains(":ext") && it.timestamp > lastLoggedTimestamp }
            .sortedBy { it.timestamp }
        if (records.isEmpty()) {
            Log.i(TAG, "extension process ended; no exit record is available yet")
            return
        }
        for (info in records) {
            val slot = info.processName.substringAfterLast(":ext", "").takeWhile { it.isDigit() }.toIntOrNull()
            val owner = slot?.let { ExtensionDebug.extensionForSlot(it) }
            if (owner != null) {
                ExtensionDebug.record(
                    owner,
                    ExtensionDebug.Kind.CRASH,
                    if (info.reason == ApplicationExitInfo.REASON_CRASH ||
                        info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                        info.reason == ApplicationExitInfo.REASON_ANR
                    ) ExtensionDebug.Level.ERROR else ExtensionDebug.Level.WARN,
                    "Process ${info.processName} ended: ${reasonName(info.reason)}" +
                        (info.description?.let { " ($it)" } ?: "") +
                        (info.processStateSummary?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }?.let { " - $it" } ?: "") +
                        ", memory ${info.pss / 1024} MB PSS",
                )
            }
            Log.w(
                TAG,
                "extension process exit process=${info.processName} pid=${info.pid} " +
                    "reason=${reasonName(info.reason)} status=${info.status} " +
                    "importance=${info.importance} pssKb=${info.pss} rssKb=${info.rss} " +
                    "time=${info.timestamp} description=${info.description.orEmpty()} " +
                    "summary=${info.processStateSummary?.toString(Charsets.UTF_8).orEmpty()}",
            )
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                info.reason == ApplicationExitInfo.REASON_ANR
            ) {
                val trace = runCatching {
                    info.traceInputStream?.use { stream ->
                        val bytes = stream.readBytes()
                        String(bytes, Charsets.UTF_8).take(MAX_TRACE_CHARS)
                    }
                }.getOrNull()
                if (!trace.isNullOrBlank()) {
                    trace.lineSequence().take(80).forEach { line -> Log.w(TAG, "extension exit trace: $line") }
                    if (owner != null) {
                        trace.lineSequence().filter { it.isNotBlank() }.take(MAX_JOURNAL_TRACE_LINES).forEach { line ->
                            ExtensionDebug.record(owner, ExtensionDebug.Kind.NOTE, ExtensionDebug.Level.ERROR, "trace: $line")
                        }
                    }
                }
            }
            lastLoggedTimestamp = maxOf(lastLoggedTimestamp, info.timestamp)
        }
    }

    /**
     * Logs the stack traces that the extension slot recorded in each extension's storage when its
     * process ended on an uncaught exception, then removes them so each is logged once.
     */
    private fun logCrashTraces(context: Context) {
        val root = java.io.File(context.filesDir, "extensions")
        val dirs = root.listFiles() ?: return
        for (dir in dirs) {
            val file = java.io.File(dir, "data/files/$CRASH_FILE")
            if (!file.isFile) continue
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            text.lineSequence().take(MAX_TRACE_LINES).forEach { line ->
                Log.w(TAG, "extension crash trace: $line")
            }
            // The first line reads "extension=<id> thread=<name> time=<ms>".
            val owner = text.lineSequence().firstOrNull()
                ?.substringAfter("extension=", "")?.substringBefore(' ')?.takeIf { it.isNotBlank() }
            if (owner != null) {
                val lines = text.lineSequence().drop(1).filter { it.isNotBlank() }.toList()
                ExtensionDebug.record(
                    owner,
                    ExtensionDebug.Kind.CRASH,
                    ExtensionDebug.Level.ERROR,
                    "Uncaught exception: ${lines.firstOrNull().orEmpty()}",
                )
                lines.drop(1).take(MAX_JOURNAL_TRACE_LINES).forEach { line ->
                    ExtensionDebug.record(owner, ExtensionDebug.Kind.NOTE, ExtensionDebug.Level.ERROR, "trace: ${line.trim()}")
                }
            }
            file.delete()
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "UNKNOWN($reason)"
    }
}
