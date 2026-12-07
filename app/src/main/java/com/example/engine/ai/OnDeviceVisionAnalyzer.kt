package com.example.engine.ai

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import android.view.Display
import androidx.annotation.RequiresApi
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import kotlin.coroutines.resume

data class OnDeviceVisualSignals(
    val ocrText: String,
    val imageLabels: List<Pair<String, Float>>,
    val visualFeatures: VisualFrameFeatures
)

/**
 * 100% On-Device ML Kit + Visual Frame Sampler for permitted Accessibility screen frames (API 30+).
 *
 * Privacy & Low-RAM Guarantees:
 * - Zero screenshots are ever saved to storage or uploaded off-device.
 * - HardwareBuffer is immediately converted to a downscaled software bitmap (max 320px wide)
 *   and recycled immediately after inference.
 * - Perceptual dHash LRU cache (32 frames) skips ML inference on static or repeated frames.
 */
class OnDeviceVisionAnalyzer {

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val imageLabeler by lazy {
        val options = ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.48f)
            .build()
        ImageLabeling.getClient(options)
    }

    private val frameCache = object : LruCache<Long, OnDeviceVisualSignals>(MAX_CACHED_FRAMES) {}

    /**
     * Captures a single permitted on-device display frame on Android 11+ (API 30+),
     * downscales it immediately, runs cached/on-device ML Kit OCR + Image Labeling +
     * skin-cluster analysis, and recycles all bitmap memory before returning.
     */
    suspend fun sampleAndAnalyzeScreen(
        service: AccessibilityService,
        executor: Executor
    ): OnDeviceVisualSignals? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val bitmap = captureDownscaledBitmapApi30(service, executor) ?: return null
        return try {
            analyzeBitmapOnDevice(bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private suspend fun analyzeBitmapOnDevice(bitmap: Bitmap): OnDeviceVisualSignals {
        val features = VisualFrameAnalyzer.analyzeBitmap(bitmap)

        // Fast-path cache hit for unchanged/repeated video frames or recommendation cards
        synchronized(frameCache) {
            frameCache.get(features.frameHash)?.let { cached ->
                return cached
            }
        }

        val inputImage = InputImage.fromBitmap(bitmap, 0)

        val ocrText = runCatching {
            val result = textRecognizer.process(inputImage).awaitOrNull()
            result?.text?.replace(Regex("\\s+"), " ")?.trim()?.take(280).orEmpty()
        }.getOrDefault("")

        val labels = runCatching {
            val result = imageLabeler.process(inputImage).awaitOrNull().orEmpty()
            result.map { it.text to it.confidence }.take(10)
        }.getOrDefault(emptyList())

        val signals = OnDeviceVisualSignals(
            ocrText = ocrText,
            imageLabels = labels,
            visualFeatures = features
        )

        synchronized(frameCache) {
            frameCache.put(features.frameHash, signals)
        }
        return signals
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureDownscaledBitmapApi30(
        service: AccessibilityService,
        executor: Executor
    ): Bitmap? = suspendCancellableCoroutine { cont ->
        runCatching {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val hardwareBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val downscaled = try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                            if (hwBitmap != null) {
                                try {
                                    val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    if (swBitmap != null) {
                                        scaleDownForLowRam(swBitmap)
                                    } else {
                                        null
                                    }
                                } finally {
                                    hwBitmap.recycle()
                                }
                            } else {
                                null
                            }
                        } catch (_: Throwable) {
                            null
                        } finally {
                            runCatching { hardwareBuffer.close() }
                        }
                        if (cont.isActive) {
                            cont.resume(downscaled)
                        } else {
                            downscaled?.recycle()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun scaleDownForLowRam(src: Bitmap): Bitmap {
        if (src.width <= MAX_ANALYSIS_WIDTH) return src
        val ratio = MAX_ANALYSIS_WIDTH.toFloat() / src.width.toFloat()
        val targetHeight = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, MAX_ANALYSIS_WIDTH, targetHeight, true)
        if (scaled !== src) {
            src.recycle()
        }
        return scaled
    }

    fun close() {
        runCatching { textRecognizer.close() }
        runCatching { imageLabeler.close() }
        synchronized(frameCache) { frameCache.evictAll() }
    }

    private suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener {
            if (cont.isActive) cont.resume(null)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resume(null)
        }
    }

    companion object {
        private const val MAX_ANALYSIS_WIDTH = 320
        private const val MAX_CACHED_FRAMES = 32
    }
}
