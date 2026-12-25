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
package com.music.spotui.extensions

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.music.spotui.lyrics.NativeMemory
import com.music.spotui.plugin.host.bundle.ExtensionSlotService
import com.music.spotui.threads.Workers
import java.lang.ref.Reference
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * An isolated process for one sandboxed extension.
 *
 * Android copies the extension's dex files into the memory of this process. Where an isolated
 * process may not read the app's compiled code, Android also opens all of the app's dex files when
 * it starts one, and unpacks compressed ones into memory. The files themselves take the place of
 * these copies here, and app code that the extension does not need is released once the extension
 * is loaded: together 6 to 30 MB per process.
 *
 * An extension works for a few seconds per song and then waits. Once it waits, the process gives
 * back what the work left behind: garbage in the Java heap, free pages of the native heap, and
 * code pages, which the system keeps in its file cache for the next call.
 *
 * One thread does all of this, and nothing of it runs while an extension starts: several threads
 * took a quarter of the processor time of a start and held up the extension's own first steps.
 */
abstract class AppExtensionSlot : ExtensionSlotService() {
    /** What the class does with the memory of its process; tests replace it. */
    internal interface Memory {
        /** Puts [file] in the place of this process's copy of it and returns the size of the copy in bytes. */
        fun share(file: ParcelFileDescriptor): Long

        fun javaHeapBytes(): Long

        fun collectGarbage()

        /** Gives the free pages of the native heap back. */
        fun purge()

        /** Releases the pages of all files, the one with the app's classes included. */
        fun releaseFiles()
    }

    internal var memory: Memory = ProcessMemory
    internal var worker: ScheduledExecutorService = Workers.timer("Spotishit-memory")

    /** The size of the Java heap after the last collection of [onRest]. Only the worker uses it. */
    private var restedBytes = 0L

    override fun onAppCode(code: ParcelFileDescriptor) {
        val file = code.dup()
        inBackground { share(file) }
    }

    override fun onExtensionLoaded(loader: ClassLoader, code: List<ParcelFileDescriptor>) {
        val files = code.map { it.dup() }
        // The first calls into the extension use what they need before the rest is released.
        inBackground(afterMs = SETTLE_MS) {
            files.forEach(::share)
            // The copies belong to the class loader, so it has to live until they are replaced.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Reference.reachabilityFence(loader) else loader.hashCode()
            memory.releaseFiles()
        }
    }

    override fun onRest() = inBackground {
        // A collection costs the same however little a short call left behind.
        if (memory.javaHeapBytes() - restedBytes >= WORTH_COLLECTING_BYTES) {
            memory.collectGarbage()
            restedBytes = memory.javaHeapBytes()
        }
        memory.purge()
        memory.releaseFiles()
    }

    private fun share(file: ParcelFileDescriptor) {
        val bytes = file.use(memory::share)
        Log.d(TAG, "${bytes / 1024} KB of code is shared")
    }

    private fun inBackground(afterMs: Long = 0L, work: () -> Unit) {
        worker.schedule({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCatching(work).onFailure { Log.w(TAG, "Memory was not released", it) }
        }, afterMs, TimeUnit.MILLISECONDS)
    }

    private object ProcessMemory : Memory {
        override fun share(file: ParcelFileDescriptor): Long = NativeMemory.shareFile(file.fd)
        override fun javaHeapBytes(): Long = Runtime.getRuntime().run { totalMemory() - freeMemory() }
        override fun collectGarbage() = Runtime.getRuntime().gc()
        override fun purge() {
            NativeMemory.purge()
        }
        override fun releaseFiles() {
            NativeMemory.dropClean(NativeMemory.ALL_FILES_AND_CLASSES)
        }
    }

    internal companion object {
        private const val TAG = "ExtensionSlot"
        const val SETTLE_MS = 1_500L
        const val WORTH_COLLECTING_BYTES = 256 * 1024L
    }
}

/** Isolated process slot 0 (`:ext0`) for sandboxed extensions. */
class ExtensionSlot0 : AppExtensionSlot()

/** Isolated process slot 1 (`:ext1`) for sandboxed extensions. */
class ExtensionSlot1 : AppExtensionSlot()

/** Isolated process slot 2 (`:ext2`) for sandboxed extensions. */
class ExtensionSlot2 : AppExtensionSlot()

/** Isolated process slot 3 (`:ext3`) for sandboxed extensions. */
class ExtensionSlot3 : AppExtensionSlot()

/** Isolated process slot 4 (`:ext4`) for sandboxed extensions. */
class ExtensionSlot4 : AppExtensionSlot()

/** Isolated process slot 5 (`:ext5`) for sandboxed extensions. */
class ExtensionSlot5 : AppExtensionSlot()

/** Isolated process slot 6 (`:ext6`) for sandboxed extensions. */
class ExtensionSlot6 : AppExtensionSlot()

/** Isolated process slot 7 (`:ext7`) for sandboxed extensions. */
class ExtensionSlot7 : AppExtensionSlot()
