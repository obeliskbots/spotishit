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

package com.music.spotui.cache

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.spotui.data.AtomicFiles
import com.music.spotui.lossless.AlacReader
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression checks for malformed MP4 box sizes, deferred stream cleanup on mismatch and timeout,
 * and atomic file replacement.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmallDefectsTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun alacReaderHandlesOverflowing64BitBoxLengthWithoutLoopOrThrow() {
        // Construct an MP4 box whose 32-bit size is 1 (64-bit extended size) and whose 64-bit
        // length is Long.MAX_VALUE - 4, which would overflow pos + length if added directly.
        val bytes = ByteBuffer.allocate(32).apply {
            putInt(8)
            put("free".toByteArray(Charsets.ISO_8859_1))
            putInt(1)
            put("moov".toByteArray(Charsets.ISO_8859_1))
            putLong(Long.MAX_VALUE - 4L)
        }.array()

        assertNull(AlacReader.config(bytes, bytes.size))
    }

    @Test
    fun deferredStreamClosesCustomSourceAndCallbackOnLengthMismatch() {
        val sourceClosed = AtomicBoolean(false)
        val callbackClosed = AtomicBoolean(false)
        val mismatchCalled = AtomicBoolean(false)

        val stubSource = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = 0L
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
            override fun getUri(): Uri? = null
            override fun close() { sourceClosed.set(true) }
        }

        val ds = DeferredStreamDataSource(
            label = "test",
            resolver = {
                DeferredStreamDataSource.Resolved(
                    contentLength = 500L,
                    customDataSource = stubSource,
                    onClose = { callbackClosed.set(true) },
                )
            },
            expectedLength = 1_000L,
            onLengthMismatch = { mismatchCalled.set(true) },
        )

        var threw = false
        try {
            ds.open(DataSpec(Uri.parse("https://example.com/a.flac")))
        } catch (_: DeferredStreamDataSource.SourceUnavailableException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(mismatchCalled.get())
        assertTrue(sourceClosed.get())
        assertTrue(callbackClosed.get())
    }

    @Test
    fun earlyLookupClosesLateResolvedStreamAfterTakeTimeout() {
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val sourceClosed = AtomicBoolean(false)

        val stubSource = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long = 0L
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
            override fun getUri(): Uri? = null
            override fun close() { sourceClosed.set(true) }
        }

        val early = DeferredStreamDataSource.EarlyLookup(
            label = "slow-test",
            resolver = {
                started.countDown()
                try {
                    allowFinish.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // Simulate a resolver that finishes right after interruption and returns a stream.
                }
                DeferredStreamDataSource.Resolved(
                    customDataSource = stubSource,
                    onClose = { closed.countDown() },
                )
            },
            startDelayMs = 0L,
            waitMs = 50L,
        )

        // A lookup that is given up before it begins opens nothing, so there would be nothing to close.
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertNull(early.take())
        allowFinish.countDown()
        assertTrue("late resolved stream should be closed after take() timed out", closed.await(3, TimeUnit.SECONDS))
        assertTrue(sourceClosed.get())
    }

    @Test
    fun atomicFilesReplacesExistingFileWithoutLeavingTempFile() {
        val dir = File(context.cacheDir, "atomic-test-${System.nanoTime()}")
        val target = File(dir, "sample.json")
        try {
            AtomicFiles.writeText(target, """{"v":1}""")
            assertEquals("""{"v":1}""", target.readText())
            assertFalse(File(dir, "sample.json.tmp").exists())

            AtomicFiles.writeText(target, """{"v":2}""")
            assertEquals("""{"v":2}""", target.readText())
            assertFalse(File(dir, "sample.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
