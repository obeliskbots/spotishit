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

package com.music.spotui.tvsync.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.music.spotui.tvsync.TvPairingUri
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen Camera2 + ZXing QR code scanner dialog used on Spotishit Mobile to scan the pairing
 * QR displayed on Spotishit TV. Gracefully falls back if camera permission is denied or unavailable.
 */
@Composable
fun QrScannerDialog(
    onScanned: (TvPairingUri) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = false, bottom = Color.Black)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (hasPermission && cameraError == null) {
                CameraQrPreview(
                    onDecoded = { uri -> onScanned(uri) },
                    onError = { err -> cameraError = err },
                )
                // Viewfinder framing overlay
                Box(
                    modifier = Modifier
                        .size(250.dp)
                        .align(Alignment.Center)
                        .border(3.dp, AppPalette, RoundedCornerShape(24.dp)),
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 56.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Scan Spotishit TV QR Code",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Point your camera at the QR code on your TV screen",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(28.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(ZiroSurface)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Camera unavailable",
                        color = ZiroTextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = cameraError ?: "Allow camera access or enter the 6-digit code shown on your TV.",
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppPalette,
                            contentColor = ZiroBackground,
                        ),
                    ) {
                        Text("Enter 6-digit code instead", fontWeight = FontWeight.Bold)
                    }
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 36.dp)
                    .fillMaxWidth(0.5f),
            ) {
                Text("Cancel", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun CameraQrPreview(
    onDecoded: (TvPairingUri) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val delivered = remember { AtomicBoolean(false) }
    val holder = remember { CameraScannerHolder(context, delivered, onDecoded, onError) }

    DisposableEffect(Unit) {
        onDispose { holder.close() }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        holder.start(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        holder.close()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
    )
}

internal class CameraScannerHolder(
    private val context: Context,
    private val delivered: AtomicBoolean,
    private val onDecoded: (TvPairingUri) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var lastDecodeMs = 0L

    // Only QR codes are read, so the QR reader is used directly; MultiFormatReader would also
    // pull every other barcode decoder into the APK.
    private val reader = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
    )

    @SuppressLint("MissingPermission")
    fun start(surfaceTexture: SurfaceTexture) {
        try {
            val bgThread = HandlerThread("SpotishitQrCamera").apply { start() }
            val bgHandler = Handler(bgThread.looper)
            thread = bgThread
            handler = bgHandler

            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
            if (cameraId == null) {
                onError("No camera found on this device.")
                return
            }

            surfaceTexture.setDefaultBufferSize(1280, 720)
            val surface = Surface(surfaceTexture)
            previewSurface = surface

            val readerImg = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
            readerImg.setOnImageAvailableListener({ ir ->
                val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (delivered.get() || now - lastDecodeMs < 160L) return@setOnImageAvailableListener
                    lastDecodeMs = now
                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    val data = ByteArray(buffer.remaining())
                    buffer.get(data)
                    val source = PlanarYUVLuminanceSource(
                        data,
                        plane.rowStride,
                        img.height,
                        0,
                        0,
                        img.width,
                        img.height,
                        false,
                    )
                    val bitmap = BinaryBitmap(HybridBinarizer(source))
                    val result = runCatching { reader.decode(bitmap, hints) }.getOrNull()
                    reader.reset()
                    val parsed = TvPairingUri.parse(result?.text)
                    if (parsed != null && delivered.compareAndSet(false, true)) {
                        Handler(context.mainLooper).post { onDecoded(parsed) }
                    }
                } finally {
                    img.close()
                }
            }, bgHandler)
            imageReader = readerImg

            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        camera = device
                        runCatching {
                            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                addTarget(readerImg.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            @Suppress("DEPRECATION")
                            device.createCaptureSession(
                                listOf(surface, readerImg.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(s: CameraCaptureSession) {
                                        session = s
                                        runCatching { s.setRepeatingRequest(req.build(), null, bgHandler) }
                                    }

                                    override fun onConfigureFailed(s: CameraCaptureSession) {
                                        Handler(context.mainLooper).post { onError("Could not open camera.") }
                                    }
                                },
                                bgHandler,
                            )
                        }.onFailure {
                            Handler(context.mainLooper).post { onError("Could not open camera.") }
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        Handler(context.mainLooper).post { onError("Could not open camera.") }
                    }
                },
                bgHandler,
            )
        } catch (t: Throwable) {
            onError("Could not open camera.")
        }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        // Closing the reader also closes the frame being read, so the worker thread closes it after
        // that frame.
        val frames = imageReader
        imageReader = null
        handler?.post { runCatching { frames?.close() } }
        runCatching { previewSurface?.release() }
        previewSurface = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
    }
}
