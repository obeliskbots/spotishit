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

import android.os.ParcelFileDescriptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** When the process of an extension gives memory back, and what. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppExtensionSlotTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val steps = mutableListOf<String>()
    private val waiting = mutableListOf<Pair<Long, Runnable>>()
    private var heap = 0L

    private val memory = object : AppExtensionSlot.Memory {
        override fun share(file: ParcelFileDescriptor): Long {
            steps += "share ${file.statSize}"
            return file.statSize
        }
        override fun javaHeapBytes() = heap
        override fun collectGarbage() {
            steps += "collect"
            heap = 1_000_000L
        }
        override fun purge() { steps += "purge" }
        override fun releaseFiles() { steps += "release" }
    }

    /** Keeps the tasks with their delays until the test runs them. */
    private val worker = object : ScheduledThreadPoolExecutor(1) {
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            waiting += unit.toMillis(delay) to command
            return super.schedule(Callable { }, 1, TimeUnit.DAYS)
        }
    }

    private val slot = ExtensionSlot0().also {
        it.memory = memory
        it.worker = worker
    }

    @After
    fun endWorker() {
        worker.shutdownNow()
    }

    private fun file(size: Int) = ParcelFileDescriptor.open(
        folder.newFile().apply { writeBytes(ByteArray(size)) }, ParcelFileDescriptor.MODE_READ_ONLY,
    )

    /** Calls a protected function of the slot, as the service itself does. */
    private fun call(name: String, vararg arguments: Any) =
        AppExtensionSlot::class.java.declaredMethods.single { it.name == name && !it.isSynthetic }.apply { isAccessible = true }.invoke(slot, *arguments)

    private fun runWaiting() = waiting.toList().also { waiting.clear() }.forEach { it.second.run() }

    @Test
    fun nothingRunsBesideTheStartOfAnExtension() {
        call("onExtensionLoaded", javaClass.classLoader!!, listOf(file(5_000)))
        assertEquals(listOf(AppExtensionSlot.SETTLE_MS), waiting.map { it.first })
        assertEquals(emptyList<String>(), steps)
        runWaiting()
        assertEquals(listOf("share 5000", "release"), steps)
    }

    @Test
    fun aRestCollectsOnlyWhatIsWorthIt() {
        heap = 2_000_000L
        call("onRest")
        runWaiting()
        assertEquals(listOf("collect", "purge", "release"), steps)

        steps.clear()
        heap += AppExtensionSlot.WORTH_COLLECTING_BYTES - 1
        call("onRest")
        runWaiting()
        assertEquals(listOf("purge", "release"), steps)
    }
}
