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
package com.music.spotui.ui

import android.app.Application
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import com.music.spotui.codes.CodeCamera
import com.music.spotui.tvsync.ui.CameraScannerHolder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks that a camera scanner closes its image reader after the frame its worker thread is
 * reading. Closing the reader also closes that frame, and reading a closed frame throws on the
 * worker thread, which ends the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CameraScannerCloseTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        val back = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(back).set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
        shadowOf(context.getSystemService(CameraManager::class.java)).addCamera("0", back)
    }

    @Test
    fun theCodeScannerClosesItsReaderAfterTheFrameInHand() {
        val camera = CodeCamera(context, AtomicBoolean(true), {}, { error(it) })
        readerClosesAfterTheFrame(camera, camera::start, camera::close)
    }

    @Test
    fun theTvScannerClosesItsReaderAfterTheFrameInHand() {
        val camera = CameraScannerHolder(context, AtomicBoolean(true), {}, { error(it) })
        readerClosesAfterTheFrame(camera, camera::start, camera::close)
    }

    private fun readerClosesAfterTheFrame(camera: Any, start: (SurfaceTexture) -> Unit, close: () -> Unit) {
        start(SurfaceTexture(0))
        val worker = Handler(ReflectionHelpers.getField<HandlerThread>(camera, "thread").looper)
        val reader = ReflectionHelpers.getField<ImageReader>(camera, "imageReader")
        val reading = CountDownLatch(1)
        val read = CountDownLatch(1)
        worker.post {
            reading.countDown()
            read.await(10, TimeUnit.SECONDS)
        }
        reading.await(10, TimeUnit.SECONDS)
        try {
            close()
            assertTrue("the reader was closed during a frame", isOpen(reader))
        } finally {
            read.countDown()
        }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (isOpen(reader) && System.nanoTime() < end) Thread.sleep(5)
        assertFalse("the reader was never closed", isOpen(reader))
    }

    private fun isOpen(reader: ImageReader): Boolean = try {
        reader.acquireLatestImage()?.close()
        true
    } catch (_: IllegalStateException) {
        false
    }
}
