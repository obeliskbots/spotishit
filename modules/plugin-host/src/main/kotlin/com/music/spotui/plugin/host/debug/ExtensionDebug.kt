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

package com.music.spotui.plugin.host.debug

import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.RandomAccessFile
import java.io.StringWriter
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Per-extension debug journal kept by the plugin host.
 *
 * Every extension, whatever its kind (sandboxed bundle, separate app, built-in provider), is
 * recorded under its provider ID: each host call with its duration and outcome, the playback
 * decision for each track (which source was asked, which was skipped and why, which one played),
 * each network request a sandboxed extension made through the host, binding and process events,
 * and crashes. Sandboxed extensions run in isolated processes whose own log lines are not part of
 * this app's log; their slot writes those lines to a file in the extension's storage, and
 * [extensionLog] reads it back.
 *
 * Events are kept in memory (the newest [MAX_EVENTS] per extension), written to the app log under
 * the tag [TAG], and, when [init] was given a folder, written as a plain-text report per extension
 * so a developer can read them with `adb pull` without a debuggable build. Request bodies, header
 * values and query values are never recorded.
 */
object ExtensionDebug {
    /** Log tag for every journal line, so `adb logcat -s SpotishitExt` shows the journal live. */
    const val TAG = "SpotishitExt"

    /** Path, relative to an extension's brokered files, of the log its isolated slot writes. */
    const val EXTENSION_LOG_FILE = "spotishit-diag/log.txt"

    /** Size at which the slot starts the extension log file again. */
    const val EXTENSION_LOG_MAX_BYTES = 256 * 1024

    private const val MAX_EVENTS = 400
    private const val MAX_MESSAGE_CHARS = 600
    private const val REPORT_DELAY_MS = 1_500L

    /** Lines of an extension's own log that a report ends with. */
    private const val REPORTED_LOG_LINES = 300

    /**
     * Delay for a report after routine events (calls, playback decisions and requests that
     * succeeded). Streaming produces a request every few seconds, and each report reads the
     * extension log and rewrites the whole file, so routine changes are written at most once a
     * minute. Warnings, errors, crashes and lifecycle events are still written after
     * [REPORT_DELAY_MS].
     */
    private const val ROUTINE_REPORT_DELAY_MS = 60_000L

    /** What part of the extension's life an [Event] describes. */
    enum class Kind { CALL, PLAYBACK, NETWORK, LIFECYCLE, CRASH, NOTE }

    /** Severity of an [Event]. */
    enum class Level { DEBUG, INFO, WARN, ERROR }

    /** One journal entry. [durationMs] is -1 when the event has no duration. */
    data class Event(
        val timeMs: Long,
        val extensionId: String,
        val kind: Kind,
        val level: Level,
        val message: String,
        val durationMs: Long = -1L,
    )

    /** Running counters for one extension since the app started or the journal was cleared. */
    data class Stats(
        val calls: Int = 0,
        val callFailures: Int = 0,
        val timeouts: Int = 0,
        val totalCallMs: Long = 0L,
        val playbackWins: Int = 0,
        val playbackMisses: Int = 0,
        val playbackSkips: Int = 0,
        val requests: Int = 0,
        val requestFailures: Int = 0,
        val crashes: Int = 0,
        val lastError: String? = null,
        val lastErrorAtMs: Long = 0L,
        val lastActivityMs: Long = 0L,
    ) {
        /** Average duration of host calls in milliseconds, or 0 when there were none. */
        val averageCallMs: Long get() = if (calls == 0) 0L else totalCallMs / calls
    }

    private class Journal {
        val events = ArrayDeque<Event>()
        var stats = Stats()
    }

    private val journals = ConcurrentHashMap<String, Journal>()
    private val logFiles = ConcurrentHashMap<String, File>()
    private val slotOwners = ConcurrentHashMap<Int, String>()
    private val _changes = MutableStateFlow(0L)

    /** Increments whenever any journal changes; screens collect it to refresh. */
    val changes: StateFlow<Long> = _changes

    @Volatile
    private var reportDir: File? = null
    private val pendingReports = HashMap<String, ScheduledFuture<*>>()
    private val writer = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "ext-debug-report").apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(30, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }

    /**
     * Sets the folder for per-extension report files (normally the app's external files folder,
     * which `adb pull` can read). Optional; without it the journal stays in memory and the log.
     */
    @JvmStatic
    fun init(reportFolder: File?) {
        reportDir = reportFolder
    }

    /** The folder that holds the report files, or null when [init] was not called. */
    @JvmStatic
    fun reportFolder(): File? = reportDir

    /**
     * Called (on the thread that noticed it) when an extension's process ended or its connection
     * was lost. The app uses it to read the system's exit record and any crash trace.
     */
    @Volatile
    @JvmStatic
    var onProcessLost: ((extensionId: String) -> Unit)? = null

    /** Reports that the process of [extensionId] ended, as a journal event and to [onProcessLost]. */
    @JvmStatic
    fun processLost(extensionId: String, detail: String) {
        record(extensionId, Kind.LIFECYCLE, Level.ERROR, detail)
        runCatching { onProcessLost?.invoke(extensionId) }
    }

    /** Records where the isolated slot of [extensionId] writes the extension's own log lines. */
    @JvmStatic
    fun registerExtensionLog(extensionId: String, file: File) {
        logFiles[extensionId] = file
    }

    /** Remembers which extension occupies isolated slot [slot], so process exits can be named. */
    @JvmStatic
    fun noteSlot(slot: Int, extensionId: String) {
        slotOwners[slot] = extensionId
    }

    /** The extension that last occupied isolated slot [slot], or null when unknown. */
    @JvmStatic
    fun extensionForSlot(slot: Int): String? = slotOwners[slot]

    /** Adds one event to the journal of [extensionId]. */
    @JvmStatic
    @JvmOverloads
    fun record(
        extensionId: String,
        kind: Kind,
        level: Level,
        message: String,
        durationMs: Long = -1L,
    ) {
        if (extensionId.isBlank()) return
        val clean = message.replace('\n', ' ').take(MAX_MESSAGE_CHARS)
        val now = System.currentTimeMillis()
        val event = Event(now, extensionId, kind, level, clean, durationMs)
        val journal = journals.getOrPut(extensionId) { Journal() }
        synchronized(journal) {
            journal.events.addLast(event)
            while (journal.events.size > MAX_EVENTS) journal.events.removeFirst()
            journal.stats = update(journal.stats, event)
        }
        runCatching {
            val line = "[$extensionId] ${kind.name} $clean" + if (durationMs >= 0) " (${durationMs}ms)" else ""
            when (level) {
                Level.DEBUG -> Log.d(TAG, line)
                Level.INFO -> Log.i(TAG, line)
                Level.WARN -> Log.w(TAG, line)
                Level.ERROR -> Log.e(TAG, line)
            }
        }
        _changes.value = _changes.value + 1
        val urgent = level == Level.WARN || level == Level.ERROR || kind == Kind.CRASH || kind == Kind.LIFECYCLE
        scheduleReport(extensionId, urgent)
    }

    private fun update(stats: Stats, event: Event): Stats {
        var s = stats.copy(lastActivityMs = event.timeMs)
        val failed = event.level == Level.ERROR || event.level == Level.WARN
        when (event.kind) {
            Kind.CALL -> {
                s = s.copy(
                    calls = s.calls + 1,
                    callFailures = s.callFailures + if (failed) 1 else 0,
                    timeouts = s.timeouts + if (event.message.contains("timed out")) 1 else 0,
                    totalCallMs = s.totalCallMs + maxOf(0L, event.durationMs),
                )
            }
            Kind.PLAYBACK -> {
                s = when {
                    event.message.startsWith(PLAYED) -> s.copy(playbackWins = s.playbackWins + 1)
                    event.message.startsWith(SKIPPED) -> s.copy(playbackSkips = s.playbackSkips + 1)
                    else -> s.copy(playbackMisses = s.playbackMisses + 1)
                }
            }
            Kind.NETWORK -> {
                s = s.copy(requests = s.requests + 1, requestFailures = s.requestFailures + if (failed) 1 else 0)
            }
            Kind.CRASH -> s = s.copy(crashes = s.crashes + 1)
            Kind.LIFECYCLE, Kind.NOTE -> Unit
        }
        if (event.level == Level.ERROR || (event.level == Level.WARN && event.kind != Kind.PLAYBACK)) {
            s = s.copy(lastError = event.message, lastErrorAtMs = event.timeMs)
        }
        return s
    }

    /** Prefix of a playback event for the source that played the track. */
    const val PLAYED = "Played"

    /** Prefix of a playback event for a source that was passed over without being asked. */
    const val SKIPPED = "Skipped"

    /** Newest-last copy of the journal of [extensionId]. */
    @JvmStatic
    fun events(extensionId: String): List<Event> {
        val journal = journals[extensionId] ?: return emptyList()
        return synchronized(journal) { journal.events.toList() }
    }

    /** Counters of [extensionId]. */
    @JvmStatic
    fun stats(extensionId: String): Stats {
        val journal = journals[extensionId] ?: return Stats()
        return synchronized(journal) { journal.stats }
    }

    /** Empties the journal of [extensionId] and the log file its slot writes. */
    @JvmStatic
    fun clear(extensionId: String) {
        journals.remove(extensionId)
        logFiles[extensionId]?.let { file -> runCatching { RandomAccessFile(file, "rw").use { it.setLength(0) } } }
        _changes.value = _changes.value + 1
        scheduleReport(extensionId)
    }

    /**
     * The newest [maxLines] lines the extension wrote through its logger, read from the file its
     * isolated slot keeps, or an empty list when the extension has not logged anything.
     */
    @JvmStatic
    @JvmOverloads
    fun extensionLog(extensionId: String, maxLines: Int = REPORTED_LOG_LINES): List<String> {
        return runCatching { endOfLog(extensionId, maxLines)?.use { log -> log.lineSequence().filter { it.isNotBlank() }.toList() } }
            .getOrNull().orEmpty()
    }

    /** The last [maxLines] lines of the log of [extensionId], or null when it has none. */
    private fun endOfLog(extensionId: String, maxLines: Int): BufferedReader? {
        val file = logFiles[extensionId]?.takeIf { it.isFile } ?: return null
        val start = RandomAccessFile(file, "r").use { it.startOfEnd(maxLines) }
        return file.inputStream().apply { skip(start) }.bufferedReader()
    }

    /** Where the last [maxLines] lines of this file begin. Nothing before the last [EXTENSION_LOG_MAX_BYTES] is looked at. */
    private fun RandomAccessFile.startOfEnd(maxLines: Int): Long {
        val first = maxOf(0L, length() - EXTENSION_LOG_MAX_BYTES)
        // The last byte ends the last line and does not begin another one.
        var end = length() - 1
        var left = maxLines
        val block = ByteArray(4 * 1024)
        while (end > first) {
            val size = minOf(block.size.toLong(), end - first).toInt()
            seek(end - size)
            readFully(block, 0, size)
            for (i in size - 1 downTo 0) if (block[i] == '\n'.code.toByte() && --left == 0) return end - size + i + 1
            end -= size
        }
        return first
    }

    /** A plain-text report of [extensionId]: counters, journal and the extension's own log. */
    @JvmStatic
    @JvmOverloads
    fun report(extensionId: String, header: String = ""): String =
        StringWriter().also { it.writeLines(extensionId, header) }.toString()

    /** Writes the report line by line, because the file is written again after each burst of events. */
    private fun Writer.writeLines(extensionId: String, header: String = "") {
        val stats = stats(extensionId)
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        append("Spotishit extension debug report\n")
        append("Extension: ").append(extensionId).append('\n')
        append("Written: ").append(format.format(Date())).append('\n')
        if (header.isNotBlank()) append(header.trimEnd()).append('\n')
        append('\n')
        append("Calls: ${stats.calls} (failed ${stats.callFailures}, timed out ${stats.timeouts}, average ${stats.averageCallMs} ms)\n")
        append("Playback: played ${stats.playbackWins}, could not play ${stats.playbackMisses}, skipped ${stats.playbackSkips}\n")
        append("Network requests: ${stats.requests} (failed ${stats.requestFailures})\n")
        append("Crashes: ${stats.crashes}\n")
        stats.lastError?.let { append("Last error: ").append(format.format(Date(stats.lastErrorAtMs))).append(' ').append(it).append('\n') }
        append("\n----- Host journal (oldest first) -----\n")
        for (event in events(extensionId)) {
            append(format.format(Date(event.timeMs))).append(' ')
                .append(event.level.name.padEnd(5)).append(' ')
                .append(event.kind.name.padEnd(9)).append(' ')
                .append(event.message)
            if (event.durationMs >= 0) append(" (${event.durationMs} ms)")
            append('\n')
        }
        append("\n----- Extension log (written by the extension) -----\n")
        val copied = runCatching { endOfLog(extensionId, REPORTED_LOG_LINES)?.use { it.copyTo(this) } }.getOrNull()
        if (copied == null || copied == 0L) append("(nothing logged)\n")
    }

    private fun scheduleReport(extensionId: String, urgent: Boolean = true) {
        if (reportDir == null) return
        val delayMs = if (urgent) REPORT_DELAY_MS else ROUTINE_REPORT_DELAY_MS
        synchronized(pendingReports) {
            val pending = pendingReports[extensionId]
            // A report that is already due no later than this one covers the change.
            if (pending != null && !pending.isDone && pending.getDelay(TimeUnit.MILLISECONDS) <= delayMs) return
            pending?.cancel(false)
            runCatching {
                pendingReports[extensionId] = writer.schedule({
                    synchronized(pendingReports) {
                        // Keep the entry when a newer report replaced this one while it waited.
                        val current = pendingReports[extensionId]
                        if (current == null || current.getDelay(TimeUnit.MILLISECONDS) <= 0L) {
                            pendingReports.remove(extensionId)
                        }
                    }
                    writeReport(extensionId)
                }, delayMs, TimeUnit.MILLISECONDS)
            }.onFailure { pendingReports.remove(extensionId) }
        }
    }

    /** Writes the report of [extensionId] to the report folder now and returns the file. */
    @JvmStatic
    fun writeReport(extensionId: String): File? {
        val dir = reportDir ?: return null
        return runCatching {
            dir.mkdirs()
            val file = File(dir, safeName(extensionId) + ".txt")
            file.bufferedWriter().use { it.writeLines(extensionId) }
            file
        }.getOrNull()
    }

    private fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)

    /**
     * Shortens [url] for the journal: scheme, host and path are kept, query values are replaced
     * by `…` so tokens and signatures passed as parameters are not recorded.
     */
    @JvmStatic
    fun describeUrl(url: String): String {
        val trimmed = url.trim()
        val q = trimmed.indexOf('?')
        val base = if (q < 0) trimmed else trimmed.substring(0, q)
        val query = if (q < 0) "" else trimmed.substring(q + 1).substringBefore('#')
        // Some services sign addresses with a token in the parameter name itself, so only short,
        // plain parameter names are kept.
        val keys = query.split('&').filter { it.isNotBlank() }.map { part ->
            val key = part.substringBefore('=')
            if (key.length <= 24 && key.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) "$key=…" else "…"
        }
        val shortBase = if (base.length > 160) base.take(157) + "…" else base
        return if (keys.isEmpty()) shortBase else shortBase + "?" + keys.joinToString("&").take(160)
    }
}
