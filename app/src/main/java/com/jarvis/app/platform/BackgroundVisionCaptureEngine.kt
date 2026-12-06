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
import kotlin.coroutines.resume

class BackgroundVisionCaptureEngine(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    /**
     * Captures a silent, headless background photo using either FRONT or BACK camera
     * without displaying any preview UI on screen.
     */
    suspend fun captureBackgroundPhoto(facingFront: Boolean): Bitmap? {
        val manager = cameraManager ?: return null
        val cameraId = resolveCameraId(manager, facingFront) ?: return null

        val backgroundThread = HandlerThread("JarvisVisionBackgroundThread").apply { start() }
        val backgroundHandler = Handler(backgroundThread.looper)

        return try {
            suspendCancellableCoroutine { continuation ->
                val imageReader = ImageReader.newInstance(1280, 720, ImageFormat.JPEG, 2)
                var readerListenerInvoked = false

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
                    } finally {
                        runCatching { reader.close() }
                    }
                    if (continuation.isActive) {
                        continuation.resume(bitmap)
                    }
                }, backgroundHandler)

                try {
                    manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                        override fun onOpened(camera: CameraDevice) {
                            try {
                                val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                    addTarget(imageReader.surface)
                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                }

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
                                                runCatching { camera.close() }
                                                if (continuation.isActive) continuation.resume(null)
                                            }
                                        }

                                        override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {
                                            runCatching { camera.close() }
                                            if (continuation.isActive) continuation.resume(null)
                                        }
                                    },
                                    backgroundHandler
                                )
                            } catch (e: Exception) {
                                runCatching { camera.close() }
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }

                        override fun onDisconnected(camera: CameraDevice) {
                            runCatching { camera.close() }
                            if (continuation.isActive) continuation.resume(null)
                        }

                        override fun onError(camera: CameraDevice, error: Int) {
                            runCatching { camera.close() }
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }, backgroundHandler)
                } catch (e: SecurityException) {
                    if (continuation.isActive) continuation.resume(null)
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }

                continuation.invokeOnCancellation {
                    runCatching { backgroundThread.quitSafely() }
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
