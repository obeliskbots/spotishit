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

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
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
import dalvik.system.DexFile
import dalvik.system.InMemoryDexClassLoader
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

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

            try {
                return load(id, clsName, fds, net, storage)
            } finally {
                fds.forEach { runCatching { it.close() } }
            }
        }

        private fun load(
            id: String,
            clsName: String,
            fds: List<ParcelFileDescriptor>,
            net: IExtensionNet,
            storage: IExtensionStorage,
        ): ISpotishitPlugin {
            val buffers = Array(fds.size) { idx -> dexBuffer(fds[idx]) }
            val hostLoader = SandboxedExtension::class.java.classLoader
                ?: ExtensionSlotService::class.java.classLoader
                ?: ClassLoader.getSystemClassLoader()
            val parentLoader = ApiParentClassLoader(hostLoader)
            val classLoader = memoryLoader(buffers, parentLoader)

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
            onExtensionLoaded(classLoader, fds)
            return rootBinder
        }

        /** Takes the host's [HOLDS_APP_CODE], [APP_CODE] and [REST] calls, which concern only the app and are not part of the plugin API. */
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != HOLDS_APP_CODE && code != APP_CODE && code != REST) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(interfaceDescriptor.orEmpty())
            when (code) {
                HOLDS_APP_CODE -> reply?.writeInt(if (holdsAppCode()) 1 else 0)
                APP_CODE -> data.readFileDescriptor()?.use(::onAppCode)
                REST -> onRest()
            }
            return true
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
     * Called on a binder thread each time an extension has been loaded into this process by
     * [loader]. [code] holds the extension's dex files and is closed when this returns.
     */
    protected open fun onExtensionLoaded(loader: ClassLoader, code: List<ParcelFileDescriptor>) = Unit

    /**
     * Whether Android unpacked the app's dex files into the memory of this process. It does so when
     * the process may not read the compiled form of the app, which depends on the version of
     * Android and on how the app was compiled last. Android answers with the same check that it
     * makes when it opens the app.
     */
    @Suppress("DEPRECATION")
    private fun holdsAppCode(): Boolean = runCatching { DexFile.isDexOptNeeded(applicationInfo.sourceDir) }.getOrDefault(true)

    /**
     * Called on a binder thread with the unpacked copy of each compressed dex file of the app
     * ([AppCodeCopy]), if this process holds copies of its own. [code] is closed when this returns.
     */
    protected open fun onAppCode(code: ParcelFileDescriptor) = Unit

    /**
     * Called on a binder thread when the extension had no call for a while. It stays loaded and can
     * be called again at any time.
     */
    protected open fun onRest() = Unit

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

    /**
     * The constructor for several dex files is part of the public API since Android 8.1. Android 8.0
     * has the same one and lets apps call it, but its documentation leaves it out.
     */
    @SuppressLint("NewApi")
    private fun memoryLoader(dex: Array<ByteBuffer>, parent: ClassLoader) = InMemoryDexClassLoader(dex, parent)

    /**
     * Returns the dex bytes behind [pfd] as a buffer for [InMemoryDexClassLoader].
     *
     * ART copies each buffer into its own read-only memory while the class loader is created, so
     * the buffer is needed only for that moment. A read-only mapping of the file is used when the
     * descriptor allows it: it takes no Java heap and only clean, file-backed pages, which the
     * system can drop. Otherwise the file is read once into a buffer of its exact length; a
     * descriptor without a known length (for example a pipe) is read in chunks. The descriptor
     * stays open.
     *
     * Android 8 is given a copy of its own to read, whose format version it knows ([DexVersion]).
     */
    private fun dexBuffer(pfd: ParcelFileDescriptor): ByteBuffer {
        val input = FileInputStream(pfd.fileDescriptor)
        val channel = input.channel
        val size = runCatching { channel.size() }.getOrDefault(-1L)
        if (size !in 1..Int.MAX_VALUE.toLong()) {
            val out = ByteArrayOutputStream()
            input.copyTo(out, 64 * 1024)
            return ByteBuffer.wrap(out.toByteArray()).also(DexVersion::fitToSystem)
        }
        val mapped = if (DexVersion.fitsSystem) runCatching { channel.map(FileChannel.MapMode.READ_ONLY, 0L, size) }.getOrNull() else null
        return mapped ?: ByteBuffer.allocateDirect(size.toInt()).also { buffer ->
            channel.position(0L)
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
            buffer.flip()
            DexVersion.fitToSystem(buffer)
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

        /** The call that hands a slot one file of the app's own code, outside the range [IExtensionSlot] numbers its calls in. */
        internal const val APP_CODE = IBinder.LAST_CALL_TRANSACTION

        /** The call that tells a slot that its extension had no call for a while. */
        internal const val REST = IBinder.LAST_CALL_TRANSACTION - 1

        /** The call that asks a slot whether [APP_CODE] is of use to it. It answers with 1 or 0. */
        internal const val HOLDS_APP_CODE = IBinder.LAST_CALL_TRANSACTION - 2

        /** Storage file (relative to the extension's brokered files) holding the last crash trace. */
        const val CRASH_FILE = "spotishit-diag/last-crash.txt"
        private const val MAX_TRACE_CHARS = 12_000
        private const val API_PACKAGE_PREFIX = "com.music.spotui.plugin.api."
        private const val NEWPIPE_ADAPTER_CLASS =
            "com.music.spotui.plugin.api.sandbox.ExtensionNewPipeDownloader"
    }
}
