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

package com.music.spotui.plugin.host.bundle

import android.os.ParcelFileDescriptor
import android.util.Log
import com.music.spotui.plugin.api.sandbox.ExtensionLogger
import com.music.spotui.plugin.api.v1.IExtensionStorage
import com.music.spotui.plugin.host.debug.ExtensionDebug
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [ExtensionLogger] used inside an isolated extension slot. Each line goes to the system log as
 * before and is also appended to [ExtensionDebug.EXTENSION_LOG_FILE] in the extension's brokered
 * storage, because the host process cannot read the log lines of an isolated process. The host
 * shows that file in the extension's debug console and includes it in debug reports.
 *
 * The file is opened once in append mode and started again when it passes
 * [ExtensionDebug.EXTENSION_LOG_MAX_BYTES]. Write failures are ignored so logging never affects
 * the extension.
 */
internal class RecordingExtensionLogger(
    private val delegate: ExtensionLogger,
    private val storage: IExtensionStorage,
) : ExtensionLogger {
    private val lock = Any()
    private var out: OutputStream? = null
    private var written = 0L
    private var failed = false
    private val format = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    override fun d(message: String) {
        delegate.d(message)
        append("D", message, null)
    }

    override fun i(message: String) {
        delegate.i(message)
        append("I", message, null)
    }

    override fun w(message: String, error: Throwable?) {
        delegate.w(message, error)
        append("W", message, error)
    }

    override fun e(message: String, error: Throwable?) {
        delegate.e(message, error)
        append("E", message, error)
    }

    /** Records a line that did not come through the logger, such as text printed to standard output. */
    fun raw(level: String, message: String) {
        append(level, message, null)
    }

    private fun append(level: String, message: String, error: Throwable?) {
        if (failed) return
        val text = buildString {
            append(format.format(Date())).append(' ').append(level).append(' ').append(message)
            if (error != null) {
                append('\n').append(Log.getStackTraceString(error).lineSequence().take(MAX_TRACE_LINES).joinToString("\n"))
            }
            append('\n')
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            try {
                if (out == null || written + bytes.size > ExtensionDebug.EXTENSION_LOG_MAX_BYTES) {
                    reopen(truncate = out != null)
                }
                val stream = out ?: return
                stream.write(bytes)
                stream.flush()
                written += bytes.size
            } catch (_: Throwable) {
                runCatching { out?.close() }
                out = null
                failed = true
            }
        }
    }

    private fun reopen(truncate: Boolean) {
        runCatching { out?.close() }
        out = null
        val fd = storage.openFile(ExtensionDebug.EXTENSION_LOG_FILE, if (truncate) "w" else "wa") ?: run {
            failed = true
            return
        }
        written = if (truncate) 0L else runCatching { storage.fileSize(ExtensionDebug.EXTENSION_LOG_FILE) }.getOrDefault(0L).coerceAtLeast(0L)
        out = ParcelFileDescriptor.AutoCloseOutputStream(fd)
    }

    /** Closes the log file; later lines open it again. */
    fun close() {
        synchronized(lock) {
            runCatching { out?.close() }
            out = null
        }
    }

    private companion object {
        const val MAX_TRACE_LINES = 40
    }
}
