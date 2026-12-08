package com.example.engine.ai

import android.accessibilityservice.AccessibilityService
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import android.util.LruCache
import android.view.Display
import androidx.annotation.RequiresApi
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

enum class VisionRuntimeState {
    /** Supported on this OS and initialized, awaiting next sampled frame. */
    READY,

    /** Actively completing on-device frame sampling + OCR + image labeling. */
    ACTIVE,

    /** Unavailable on this device (Android < 11 or screenshot permission denied/unavailable). */
    UNAVAILABLE,

    /** Runtime ML Kit or screen capture failures exceeded threshold. */
    FAILED
}

data class OnDeviceVisualSignals(
    val ocrText: String,
    val imageLabels: List<Pair<String, Float>>,
    val visualFeatures: VisualFrameFeatures,
    val ocrSucceeded: Boolean = true,
    val labelerSucceeded: Boolean = true,
    val wasCachedDuplicateFrame: Boolean = false
)

/**
 * On-Device ML Kit + Visual Frame Sampler for permitted Accessibility screen frames (API 30+).
 *
 * Honest Capabilities & Resource Safety:
 * - Zero screenshots are saved to disk or uploaded off-device.
 * - Uses adaptive throttled frame sampling (not continuous frame-by-frame capture) to minimize
 *   battery, CPU, RAM, and thermal usage across normal and low-RAM devices.
 * - Deduplicates nearly identical consecutive frames using 64-bit perceptual dHash Hamming distance
 *   so paused or slowly changing videos skip redundant ML Kit OCR/Image Labeling inference.
 * - HardwareBuffer is immediately converted to a downscaled software bitmap (max 320px normal /
 *   224px low-RAM) and recycled immediately after inference.
 * - Explicitly tracks runtime failures via [runtimeState] and [lastError].
 */
class OnDeviceVisionAnalyzer(
    @Volatile private var lowRamMode: Boolean = false
) {

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val imageLabeler by lazy {
        val options = ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.50f)
            .build()
        ImageLabeling.getClient(options)
    }

    private val frameCache = object : LruCache<Long, OnDeviceVisualSignals>(MAX_CACHED_FRAMES) {}

    @Volatile
    private var lastProcessedHash: Long = 0L

    @Volatile
    private var lastProcessedSignals: OnDeviceVisualSignals? = null

    init {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            _runtimeState.value = VisionRuntimeState.UNAVAILABLE
            _lastError.value = "Android 11+ (API 30) is required for on-device screen frame sampling"
        }
    }

    fun setLowRamMode(enabled: Boolean) {
        lowRamMode = enabled
    }

    fun isLowRamMode(): Boolean = lowRamMode

    /**
     * Responds to Android memory-pressure callbacks by clearing cached frame entries
     * and stepping down bitmap resolution to protect device responsiveness.
     */
    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            lowRamMode = true
            synchronized(frameCache) {
                frameCache.evictAll()
            }
            lastProcessedSignals = null
            lastProcessedHash = 0L
        }
    }

    /**
     * Captures a single permitted on-device display frame on Android 11+ (API 30+),
     * downscales it immediately, runs cached/on-device ML Kit OCR + Image Labeling +
     * low-RAM frame heuristics, and recycles all bitmap memory before returning.
     */
    suspend fun sampleAndAnalyzeScreen(
        service: AccessibilityService,
        executor: Executor
    ): OnDeviceVisualSignals? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            _runtimeState.value = VisionRuntimeState.UNAVAILABLE
            _lastError.value = "Android 11+ (API 30) is required for on-device screen frame sampling"
            return null
        }

        val captureOutcome = captureDownscaledBitmapApi30(service, executor)
        val bitmap = when (captureOutcome) {
            is CaptureOutcome.Success -> captureOutcome.bitmap
            CaptureOutcome.SecureOrProtectedWindow -> {
                // Normal on DRM/banking/secure screens — do not mark visual engine permanently failed
                return null
            }
            is CaptureOutcome.Failed -> {
                recordRuntimeFailure(captureOutcome.reason, isPermanentUnavailable = captureOutcome.unavailable)
                return null
            }
        }

        return try {
            analyzeBitmapOnDevice(bitmap)
        } catch (t: Throwable) {
            Log.w(TAG, "On-device visual frame analysis failed", t)
            recordRuntimeFailure("Visual analysis error: ${t.message ?: t.javaClass.simpleName}", isPermanentUnavailable = false)
            null
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private suspend fun analyzeBitmapOnDevice(bitmap: Bitmap): OnDeviceVisualSignals {
        val features = VisualFrameAnalyzer.analyzeBitmap(bitmap)

        // Fast-path 1: Exact LRU cache hit for identical frame
        synchronized(frameCache) {
            frameCache.get(features.frameHash)?.let { cached ->
                _runtimeState.value = VisionRuntimeState.ACTIVE
                _lastError.value = null
                consecutiveFailures.set(0)
                return cached.copy(wasCachedDuplicateFrame = true)
            }
        }

        // Fast-path 2: Perceptually near-identical consecutive frame (Hamming distance <= 3 bits)
        // avoids re-running ML Kit OCR and Image Labeling on paused or static video scenes.
        val prevSignals = lastProcessedSignals
        if (prevSignals != null &&
            features.frameHash != 0L &&
            hammingDistance64(features.frameHash, lastProcessedHash) <= NEAR_DUPLICATE_HAMMING_THRESHOLD
        ) {
            _runtimeState.value = VisionRuntimeState.ACTIVE
            _lastError.value = null
            consecutiveFailures.set(0)
            return prevSignals.copy(
                visualFeatures = features,
                wasCachedDuplicateFrame = true
            )
        }

        val inputImage = InputImage.fromBitmap(bitmap, 0)

        var ocrOk = false
        val ocrText = runCatching {
            val result = textRecognizer.process(inputImage).awaitOrThrow()
            ocrOk = true
            result.text.replace(Regex("\\s+"), " ").trim().take(280)
        }.onFailure { e ->
            Log.w(TAG, "On-device ML Kit OCR inference failed", e)
        }.getOrDefault("")

        var labelerOk = false
        val labels = runCatching {
            val result = imageLabeler.process(inputImage).awaitOrThrow()
            labelerOk = true
            result.map { it.text to it.confidence }.take(10)
        }.onFailure { e ->
            Log.w(TAG, "On-device ML Kit Image Labeling inference failed", e)
        }.getOrDefault(emptyList())

        if (!ocrOk && !labelerOk) {
            recordRuntimeFailure("On-device ML Kit OCR and Image Labeling failed", isPermanentUnavailable = false)
        } else {
            consecutiveFailures.set(0)
            _runtimeState.value = VisionRuntimeState.ACTIVE
            _lastError.value = null
            _framesAnalyzedCount.value = _framesAnalyzedCount.value + 1L
        }

        val signals = OnDeviceVisualSignals(
            ocrText = ocrText,
            imageLabels = labels,
            visualFeatures = features,
            ocrSucceeded = ocrOk,
            labelerSucceeded = labelerOk,
            wasCachedDuplicateFrame = false
        )

        lastProcessedHash = features.frameHash
        lastProcessedSignals = signals
        synchronized(frameCache) {
            frameCache.put(features.frameHash, signals)
        }
        return signals
    }

    private fun recordRuntimeFailure(reason: String, isPermanentUnavailable: Boolean) {
        Log.w(TAG, "Visual sampling health issue: $reason")
        _lastError.value = reason
        if (isPermanentUnavailable) {
            _runtimeState.value = VisionRuntimeState.UNAVAILABLE
            return
        }
        val fails = consecutiveFailures.incrementAndGet()
        if (fails >= FAILURE_THRESHOLD) {
            _runtimeState.value = VisionRuntimeState.FAILED
        }
    }

    private sealed interface CaptureOutcome {
        data class Success(val bitmap: Bitmap) : CaptureOutcome
        data object SecureOrProtectedWindow : CaptureOutcome
        data class Failed(val reason: String, val unavailable: Boolean) : CaptureOutcome
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureDownscaledBitmapApi30(
        service: AccessibilityService,
        executor: Executor
    ): CaptureOutcome = suspendCancellableCoroutine { cont ->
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
                            if (downscaled != null) {
                                cont.resume(CaptureOutcome.Success(downscaled))
                            } else {
                                cont.resume(
                                    CaptureOutcome.Failed(
                                        reason = "Failed to decode sampled screen buffer",
                                        unavailable = false
                                    )
                                )
                            }
                        } else {
                            downscaled?.recycle()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (!cont.isActive) return
                        val outcome = when (errorCode) {
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                                CaptureOutcome.Failed(
                                    reason = "Accessibility service lacks screenshot capability on this device",
                                    unavailable = true
                                )
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                                CaptureOutcome.SecureOrProtectedWindow
                            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                                CaptureOutcome.SecureOrProtectedWindow
                            else ->
                                CaptureOutcome.Failed(
                                    reason = "Screen sampling failed (Android error code $errorCode)",
                                    unavailable = false
                                )
                        }
                        cont.resume(outcome)
                    }
                }
            )
        }.onFailure { e ->
            if (cont.isActive) {
                cont.resume(
                    CaptureOutcome.Failed(
                        reason = "Screen capture unsupported: ${e.message ?: e.javaClass.simpleName}",
                        unavailable = e is SecurityException || e is UnsupportedOperationException
                    )
                )
            }
        }
    }

    private fun scaleDownForLowRam(src: Bitmap): Bitmap {
        val targetWidth = if (lowRamMode) MAX_ANALYSIS_WIDTH_LOW_RAM else MAX_ANALYSIS_WIDTH
        if (src.width <= targetWidth) return src
        val ratio = targetWidth.toFloat() / src.width.toFloat()
        val targetHeight = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, targetWidth, targetHeight, true)
        if (scaled !== src) {
            src.recycle()
        }
        return scaled
    }

    fun close() {
        runCatching { textRecognizer.close() }
        runCatching { imageLabeler.close() }
        synchronized(frameCache) { frameCache.evictAll() }
        lastProcessedSignals = null
        lastProcessedHash = 0L
    }

    private suspend fun <T> Task<T>.awaitOrThrow(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { ex ->
            if (cont.isActive) cont.resumeWith(Result.failure(ex))
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("ML Kit task cancelled")))
        }
    }

    companion object {
        private const val TAG = "OnDeviceVisionAnalyzer"
        private const val MAX_ANALYSIS_WIDTH = 320
        private const val MAX_ANALYSIS_WIDTH_LOW_RAM = 224
        private const val MAX_CACHED_FRAMES = 28
        private const val FAILURE_THRESHOLD = 3
        private const val NEAR_DUPLICATE_HAMMING_THRESHOLD = 3

        private val consecutiveFailures = AtomicInteger(0)

        private val _runtimeState = MutableStateFlow(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                VisionRuntimeState.READY
            } else {
                VisionRuntimeState.UNAVAILABLE
            }
        )
        val runtimeState: StateFlow<VisionRuntimeState> = _runtimeState.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                null
            } else {
                "Android 11+ (API 30) is required for on-device screen frame sampling"
            }
        )
        val lastError: StateFlow<String?> = _lastError.asStateFlow()

        private val _framesAnalyzedCount = MutableStateFlow(0L)
        val framesAnalyzedCount: StateFlow<Long> = _framesAnalyzedCount.asStateFlow()

        internal fun hammingDistance64(a: Long, b: Long): Int {
            return java.lang.Long.bitCount(a xor b)
        }

        /**
         * Resolves the honest internal [VideoMonitoringStatus] from live permission and service state.
         */
        fun resolveMonitoringStatus(
            accessibilitySettingEnabled: Boolean,
            accessibilityServiceConnected: Boolean,
            visualSamplingEnabled: Boolean,
            visionState: VisionRuntimeState
        ): VideoMonitoringStatus {
            return when {
                !accessibilitySettingEnabled -> VideoMonitoringStatus.PERMISSION_MISSING
                !accessibilityServiceConnected -> VideoMonitoringStatus.SERVICE_FAILED
                visionState == VisionRuntimeState.FAILED -> VideoMonitoringStatus.SERVICE_FAILED
                !visualSamplingEnabled || visionState == VisionRuntimeState.UNAVAILABLE ->
                    VideoMonitoringStatus.PARTIALLY_AVAILABLE
                else -> VideoMonitoringStatus.ACTIVE
            }
        }

        internal fun resetRuntimeHealth(supportedSdk: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            consecutiveFailures.set(0)
            _runtimeState.value = if (supportedSdk) VisionRuntimeState.READY else VisionRuntimeState.UNAVAILABLE
            _lastError.value = if (supportedSdk) null else "Android 11+ (API 30) is required for on-device screen frame sampling"
            _framesAnalyzedCount.value = 0L
        }
    }
}
