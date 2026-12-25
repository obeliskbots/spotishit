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

package com.music.spotui.codes

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowCameraManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** The scanner's camera when the scanner is left again at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [CodeCameraTest.SlowCameras::class])
class CodeCameraTest {

    /** Cameras that report that they are open only when the test says so. */
    @Implements(CameraManager::class)
    class SlowCameras : ShadowCameraManager() {
        @RealObject private lateinit var manager: CameraManager

        @Implementation
        fun openCamera(id: String, callback: CameraDevice.StateCallback, handler: Handler?) {
            val opened = CountDownLatch(1)
            val waiting = object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    SlowCameras.device = device
                    report = { callback.onOpened(device) }
                    opened.countDown()
                }

                override fun onDisconnected(device: CameraDevice) = Unit

                override fun onError(device: CameraDevice, error: Int) = Unit
            }
            Shadow.directlyOn<Any?, CameraManager>(
                manager, CameraManager::class.java, "openCamera",
                ClassParameter.from(String::class.java, id),
                ClassParameter.from(CameraDevice.StateCallback::class.java, waiting),
                ClassParameter.from(Handler::class.java, handler),
            )
            assertTrue(opened.await(5, TimeUnit.SECONDS))
        }

        companion object {
            lateinit var device: CameraDevice
            lateinit var report: () -> Unit
        }
    }

    private fun closed() = ReflectionHelpers.getField<Boolean>(Shadow.extract(SlowCameras.device), "closed")

    private fun scanner(): CodeCamera {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val back = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(back).set(CameraCharacteristics.LENS_FACING, CameraCharacteristics.LENS_FACING_BACK)
        shadowOf(manager).addCamera("0", back)
        return CodeCamera(app, AtomicBoolean(), {}, {}).also { it.start(SurfaceTexture(0)) }
    }

    @Test
    fun aCameraThatOpensAfterTheScannerWasLeftIsClosed() {
        val scanner = scanner()
        scanner.close()
        assertEquals(false, closed())
        SlowCameras.report()
        assertEquals(true, closed())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aCameraInUseIsClosedWithTheScanner() {
        val scanner = scanner()
        SlowCameras.report()
        assertEquals(false, closed())
        scanner.close()
        assertEquals(true, closed())
    }
}
