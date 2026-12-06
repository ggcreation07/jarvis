package com.jarvis.app.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class BackgroundVisionCaptureEngine(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    /**
     * Captures a silent, headless background photo using either FRONT or BACK camera
     * without displaying any preview UI on screen.
     */
    suspend fun captureBackgroundPhoto(facingFront: Boolean, timeoutMs: Long = 8_000L): Bitmap? {
        val manager = cameraManager ?: return null
        val cameraId = resolveCameraId(manager, facingFront) ?: return null

        val backgroundThread = HandlerThread("JarvisVisionBackgroundThread").apply { start() }
        val backgroundHandler = Handler(backgroundThread.looper)

        return try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { continuation ->
                    val imageReader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 2)
                    var readerListenerInvoked = false
                    var activeCamera: CameraDevice? = null

                    fun finish(result: Bitmap?) {
                        runCatching { activeCamera?.close() }
                        runCatching { imageReader.close() }
                        if (continuation.isActive) {
                            continuation.resume(result)
                        }
                    }

                    imageReader.setOnImageAvailableListener({ reader ->
                        if (readerListenerInvoked) return@setOnImageAvailableListener
                        readerListenerInvoked = true
                        var bitmap: Bitmap? = null
                        try {
                            val image = reader.acquireLatestImage()
                            if (image != null) {
                                val buffer = image.planes[0].buffer
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                image.close()
                                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }
                        } catch (e: Exception) {
                            Log.e("JarvisVision", "Failed to decode background capture", e)
                        }
                        finish(bitmap)
                    }, backgroundHandler)

                    try {
                        manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                            override fun onOpened(camera: CameraDevice) {
                                activeCamera = camera
                                try {
                                    val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(imageReader.surface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    }

                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(
                                        listOf(imageReader.surface),
                                        object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                            override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                                                try {
                                                    session.capture(
                                                        captureBuilder.build(),
                                                        object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                                                            override fun onCaptureCompleted(
                                                                session: android.hardware.camera2.CameraCaptureSession,
                                                                request: CaptureRequest,
                                                                result: android.hardware.camera2.TotalCaptureResult
                                                            ) {
                                                                runCatching { camera.close() }
                                                            }
                                                        },
                                                        backgroundHandler
                                                    )
                                                } catch (e: Exception) {
                                                    Log.e("JarvisVision", "Capture failed", e)
                                                    finish(null)
                                                }
                                            }

                                            override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {
                                                finish(null)
                                            }
                                        },
                                        backgroundHandler
                                    )
                                } catch (e: Exception) {
                                    Log.e("JarvisVision", "Session setup failed", e)
                                    finish(null)
                                }
                            }

                            override fun onDisconnected(camera: CameraDevice) {
                                activeCamera = camera
                                finish(null)
                            }

                            override fun onError(camera: CameraDevice, error: Int) {
                                activeCamera = camera
                                finish(null)
                            }
                        }, backgroundHandler)
                    } catch (e: SecurityException) {
                        Log.w("JarvisVision", "Camera permission denied for background capture", e)
                        finish(null)
                    } catch (e: Exception) {
                        Log.e("JarvisVision", "openCamera failed", e)
                        finish(null)
                    }

                    continuation.invokeOnCancellation {
                        runCatching { activeCamera?.close() }
                        runCatching { imageReader.close() }
                        runCatching { backgroundThread.quitSafely() }
                    }
                }
            }
        } finally {
            runCatching { backgroundThread.quitSafely() }
        }
    }

    private fun resolveCameraId(manager: CameraManager, facingFront: Boolean): String? {
        val targetLensFacing = if (facingFront) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        return runCatching {
            manager.cameraIdList.firstOrNull { id ->
                val chars = manager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == targetLensFacing
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull()
    }
}
