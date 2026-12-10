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

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.music.spotui.plugin.api.sandbox.AndroidExtensionLogger
import com.music.spotui.plugin.api.sandbox.ExtensionHttp
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.api.sandbox.SandboxedExtension
import com.music.spotui.plugin.api.v1.IExtensionNet
import com.music.spotui.plugin.api.v1.IExtensionSlot
import com.music.spotui.plugin.api.v1.IExtensionStorage
import com.music.spotui.plugin.api.v1.ISpotishitPlugin
import dalvik.system.InMemoryDexClassLoader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Base service hosted in an `android:isolatedProcess="true"` slot (`:ext0`..`:ext7`).
 *
 * Receives verified dex file descriptors and broker binders from the host process, loads
 * the dex buffers purely in memory via [InMemoryDexClassLoader] (with the app's plugin API
 * classloader as parent), instantiates the [SandboxedExtension] entry class, and returns
 * its [ISpotishitPlugin] binder.
 */
abstract class ExtensionSlotService : Service() {

    private val lock = Any()
    private var loadedBinder: ISpotishitPlugin.Stub? = null
    private var loadedClassLoader: InMemoryDexClassLoader? = null

    private val slotBinder = object : IExtensionSlot.Stub() {
        override fun loadExtension(
            extensionId: String?,
            entryClass: String?,
            dexFds: MutableList<ParcelFileDescriptor>?,
            net: IExtensionNet?,
            storage: IExtensionStorage?,
        ): ISpotishitPlugin {
            val id = extensionId?.trim().orEmpty()
            val clsName = entryClass?.trim().orEmpty()
            require(id.isNotEmpty()) { "extensionId must not be empty" }
            require(clsName.isNotEmpty()) { "entryClass must not be empty" }
            requireNotNull(net) { "IExtensionNet broker must not be null" }
            requireNotNull(storage) { "IExtensionStorage broker must not be null" }
            val fds = dexFds.orEmpty()
            require(fds.isNotEmpty()) { "At least one dex descriptor is required" }

            val buffers = Array(fds.size) { idx ->
                readToDirectBuffer(fds[idx])
            }
            val hostLoader = SandboxedExtension::class.java.classLoader
                ?: ExtensionSlotService::class.java.classLoader
                ?: ClassLoader.getSystemClassLoader()
            val parentLoader = ApiParentClassLoader(hostLoader)
            val classLoader = InMemoryDexClassLoader(buffers, parentLoader)

            val loadedClass = classLoader.loadClass(clsName)
            if (!SandboxedExtension::class.java.isAssignableFrom(loadedClass)) {
                throw IllegalArgumentException("$clsName does not extend SandboxedExtension")
            }
            val instance = loadedClass.getDeclaredConstructor().newInstance() as SandboxedExtension
            // The host cannot read this isolated process's log, so the extension's log lines,
            // and text it prints to standard output, are also kept in its storage for the
            // host's debug console.
            val logger = RecordingExtensionLogger(AndroidExtensionLogger(id), storage)
            installOutputCapture(logger)
            logger.i("Loaded $id ($clsName) in ${javaClass.simpleName}")
            val rootBinder = instance.attach(
                extensionId = id,
                http = ExtensionHttp(net),
                storage = ExtensionStorage(storage),
                log = logger,
            )
            installCrashRecorder(id, storage)
            synchronized(lock) {
                loadedBinder?.let { prev -> runCatching { prev.shutdown() } }
                loadedBinder = rootBinder
                loadedClassLoader = classLoader
            }
            Log.i(TAG, "Loaded sandboxed extension $id ($clsName) in isolated slot ${javaClass.simpleName}")
            return rootBinder
        }

        override fun unloadExtension() {
            val binder = synchronized(lock) {
                val prev = loadedBinder
                loadedBinder = null
                loadedClassLoader = null
                prev
            }
            if (binder != null) {
                runCatching { binder.shutdown() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = slotBinder

    /**
     * Copies each line written to standard output and standard error into [logger] as well as to
     * the original streams. Extensions that print instead of using their logger are then also
     * visible in the host's debug console.
     */
    private fun installOutputCapture(logger: RecordingExtensionLogger) {
        runCatching {
            val out = System.out
            if (out !is LineCapturingStream) System.setOut(LineCapturingStream(out, "O", logger))
            else out.logger = logger
            val err = System.err
            if (err !is LineCapturingStream) System.setErr(LineCapturingStream(err, "E", logger))
            else err.logger = logger
        }
    }

    /** A [java.io.PrintStream] that forwards to the original stream and records complete lines. */
    private class LineCapturingStream(
        original: java.io.PrintStream,
        level: String,
        @Volatile var logger: RecordingExtensionLogger,
    ) : java.io.PrintStream(LineSink(original), true) {
        init {
            (out as LineSink).onLine = { line -> logger.raw(level, line) }
        }
    }

    /** Forwards bytes to [original], collects them into lines and hands each line to [onLine]. */
    private class LineSink(private val original: java.io.OutputStream) : java.io.OutputStream() {
        @Volatile var onLine: (String) -> Unit = {}
        private val buffer = ByteArrayOutputStream()

        override fun write(b: Int) {
            original.write(b)
            collect(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            original.write(b, off, len)
            for (index in off until off + len) collect(b[index].toInt() and 0xFF)
        }

        override fun flush() {
            original.flush()
        }

        @Synchronized
        private fun collect(b: Int) {
            if (b == NEWLINE) {
                val line = buffer.toString("UTF-8")
                buffer.reset()
                if (line.isNotBlank()) runCatching { onLine(line) }
            } else if (buffer.size() < MAX_LINE_BYTES) {
                buffer.write(b)
            }
        }

        private companion object {
            const val MAX_LINE_BYTES = 4096
            const val NEWLINE = 10
        }
    }

    /**
     * Records an uncaught exception of this isolated process before it ends. The stack trace is
     * written to [CRASH_FILE] in the extension's brokered storage, where the host reads it after
     * the process has ended, and a short summary is attached to the process exit record. The
     * process then ends through the previously installed handler as before.
     */
    private fun installCrashRecorder(extensionId: String, storage: IExtensionStorage) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) {
            previous.extensionId = extensionId
            previous.storage = storage
            return
        }
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(this, extensionId, storage, previous))
    }

    private class CrashRecorder(
        private val service: Service,
        @Volatile var extensionId: String,
        @Volatile var storage: IExtensionStorage,
        private val previous: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            runCatching {
                val trace = android.util.Log.getStackTraceString(error).take(MAX_TRACE_CHARS)
                val text = "extension=$extensionId thread=${thread.name} time=${System.currentTimeMillis()}\n$trace"
                storage.openFile(CRASH_FILE, "w")?.let { fd ->
                    ParcelFileDescriptor.AutoCloseOutputStream(fd).use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }
            runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    val summary = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                        .toByteArray(Charsets.UTF_8).let { it.copyOf(minOf(it.size, 128)) }
                    service.getSystemService(android.app.ActivityManager::class.java)
                        ?.setProcessStateSummary(summary)
                }
            }
            runCatching { Log.e(TAG, "Uncaught exception in sandboxed extension $extensionId", error) }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onDestroy() {
        slotBinder.unloadExtension()
        super.onDestroy()
    }

    private fun readToDirectBuffer(pfd: ParcelFileDescriptor): ByteBuffer {
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        return ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            flip()
        }
    }

    /**
     * Parent classloader for sandboxed `.sxt` dex buffers.
     *
     * Delegates only the shared plugin API contracts (excluding optional third-party library
     * adapters such as `ExtensionNewPipeDownloader`, whose superclass is packaged inside the
     * bundle's own dex) and Kotlin standard library primitives to the host APK classloader.
     * All other libraries bundled by an extension (OkHttp, NewPipeExtractor, JSON, coroutines,
     * desugared `j$` helpers) resolve directly from the bundle's [InMemoryDexClassLoader].
     */
    private class ApiParentClassLoader(
        private val hostLoader: ClassLoader,
    ) : ClassLoader(getSystemClassLoader()) {

        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            val isApiContract = name.startsWith(API_PACKAGE_PREFIX) &&
                name != NEWPIPE_ADAPTER_CLASS &&
                !name.startsWith("$NEWPIPE_ADAPTER_CLASS\$")
            val isKotlinStdlib = name.startsWith("kotlin.")
            if (isApiContract || isKotlinStdlib) {
                return hostLoader.loadClass(name)
            }
            return super.loadClass(name, resolve)
        }
    }

    companion object {
        private const val TAG = "ExtensionSlot"

        /** Storage file (relative to the extension's brokered files) holding the last crash trace. */
        const val CRASH_FILE = "spotishit-diag/last-crash.txt"
        private const val MAX_TRACE_CHARS = 12_000
        private const val API_PACKAGE_PREFIX = "com.music.spotui.plugin.api."
        private const val NEWPIPE_ADAPTER_CLASS =
            "com.music.spotui.plugin.api.sandbox.ExtensionNewPipeDownloader"
    }
}
