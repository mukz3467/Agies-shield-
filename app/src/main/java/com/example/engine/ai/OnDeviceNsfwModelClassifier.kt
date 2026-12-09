package com.example.engine.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Offline on-device 5-class NSFW visual classifier powered by Google AI Edge LiteRT (`CompiledModel`)
 * executing the bundled MIT-licensed MobileNetV2 224x224 NSFW model (`nsfw_mobilenet_v2_224.tflite`).
 *
 * Model attribution & contract:
 * - Upstream weights: GantMan/nsfw_model (Infinite Red / Gant Laborde), MIT License.
 * - Mobile TFLite conversion: tooooshi/CapyGuard, MIT License (see assets/NSFW_MODEL_LICENSE.txt).
 * - Input tensor: `[1, 224, 224, 3]` FLOAT32 RGB normalized to `[0.0f, 1.0f]` (`channel / 255.0f`).
 * - Output tensor: `[1, 5]` FLOAT32 softmax probabilities `[drawings, hentai, neutral, porn, sexy]`.
 *
 * Android 12 / 4 GB RAM Engineering Safeguards:
 * - Strictly confined to a single background thread (`liteRtDispatcher`); never runs on main thread.
 * - Stages the `.tflite` asset once into `noBackupFilesDir` so LiteRT maps it off the Java/native heap.
 * - Uses XNNPACK CPU with `numThreads = 2` (1 on low-RAM devices), `xnnPackFlags = 0x23`
 *   (shared transient indirection buffer), and persistent weight cache in `codeCacheDir`.
 * - Pre-allocates and reuses `TensorBuffer`, pixel, and float arrays to prevent per-frame GC churn.
 * - Releases model workspace cleanly under memory pressure (`releaseForMemoryPressure`) or destroy.
 */
class OnDeviceNsfwModelClassifier(
    context: Context,
    @Volatile private var lowRamMode: Boolean = false
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val liteRtExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "aegis-litert-nsfw").apply {
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val liteRtDispatcher = liteRtExecutor.asCoroutineDispatcher()

    // Owned exclusively by liteRtDispatcher thread
    private var compiledModel: CompiledModel? = null
    private val inputBuffers = mutableListOf<TensorBuffer>()
    private val outputBuffers = mutableListOf<TensorBuffer>()
    private val pixelScratch = IntArray(INPUT_WIDTH * INPUT_HEIGHT)
    private val floatScratch = FloatArray(INPUT_ELEMENT_COUNT)
    private var permanentlyFailed = false

    fun setLowRamMode(enabled: Boolean) {
        lowRamMode = enabled
    }

    /**
     * Classifies a cropped media viewport or feed card [bitmap] completely offline.
     * Returns `null` if the model failed to load or inference failed (never fabricates scores).
     */
    suspend fun classifyBitmap(bitmap: Bitmap): NsfwModelScores? {
        if (bitmap.isRecycled || bitmap.width < 16 || bitmap.height < 16) return null
        return withContext(liteRtDispatcher) {
            if (permanentlyFailed) return@withContext null
            val model = ensureModelLoadedLocked() ?: return@withContext null
            runCatching {
                val startMs = SystemClock.elapsedRealtime()
                preprocessCenterSquareRgbNormalized(bitmap, pixelScratch, floatScratch)
                inputBuffers[0].writeFloat(floatScratch)
                model.run(inputBuffers, outputBuffers)
                val rawProbs = outputBuffers[0].readFloat()
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val scores = parseOutputVector(rawProbs, elapsedMs)
                _lastInferenceTimeMs.value = elapsedMs
                _isLoaded.value = true
                _lastLoadError.value = null
                scores
            }.onFailure { err ->
                Log.w(TAG, "LiteRT NSFW inference error", err)
                _lastLoadError.value = err.message ?: err.javaClass.simpleName
            }.getOrNull()
        }
    }

    /**
     * Releases the compiled LiteRT workspace under system memory pressure; reloads automatically
     * from the warm XNNPACK weight cache when needed again.
     */
    suspend fun releaseForMemoryPressure() {
        withContext(liteRtDispatcher) {
            closeModelResourcesLocked()
        }
    }

    /**
     * Non-blocking release suitable for main-thread [android.content.ComponentCallbacks2.onTrimMemory].
     */
    fun releaseForMemoryPressureAsync() {
        runCatching {
            if (!liteRtExecutor.isShutdown) {
                liteRtExecutor.execute {
                    closeModelResourcesLocked()
                }
            }
        }
    }

    override fun close() {
        runCatching {
            liteRtExecutor.execute {
                closeModelResourcesLocked()
            }
            liteRtExecutor.shutdown()
        }
    }

    private fun ensureModelLoadedLocked(): CompiledModel? {
        compiledModel?.let { return it }
        if (permanentlyFailed) return null

        return try {
            val stagedFile = stageModelAsset(appContext)
            val options = buildLowMemoryCpuOptions(appContext, lowRamMode)
            val model = CompiledModel.create(stagedFile.path, options, sharedEnvironment)
            try {
                inputBuffers.clear()
                outputBuffers.clear()
                inputBuffers += model.createInputBuffers()
                outputBuffers += model.createOutputBuffers()

                // One warm-up inference so first user reel doesn't pay initialization latency
                floatScratch.fill(0f)
                inputBuffers[0].writeFloat(floatScratch)
                model.run(inputBuffers, outputBuffers)
                outputBuffers[0].readFloat()
            } catch (e: Throwable) {
                inputBuffers.forEach { runCatching { it.close() } }
                outputBuffers.forEach { runCatching { it.close() } }
                inputBuffers.clear()
                outputBuffers.clear()
                runCatching { model.close() }
                throw e
            }

            compiledModel = model
            _isLoaded.value = true
            _lastLoadError.value = null
            Log.d(TAG, "Loaded offline LiteRT NSFW MobileNetV2 model from ${stagedFile.name}")
            model
        } catch (e: LiteRtException) {
            Log.e(TAG, "LiteRT NSFW model failed to initialize", e)
            permanentlyFailed = true
            _isLoaded.value = false
            _lastLoadError.value = "LiteRT initialization failed: ${e.message ?: "unknown"}"
            null
        } catch (t: Throwable) {
            Log.e(TAG, "Offline NSFW model unavailable", t)
            permanentlyFailed = true
            _isLoaded.value = false
            _lastLoadError.value = "NSFW model unavailable: ${t.message ?: t.javaClass.simpleName}"
            null
        }
    }

    private fun closeModelResourcesLocked() {
        inputBuffers.forEach { runCatching { it.close() } }
        outputBuffers.forEach { runCatching { it.close() } }
        inputBuffers.clear()
        outputBuffers.clear()
        compiledModel?.let { runCatching { it.close() } }
        compiledModel = null
        _isLoaded.value = false
    }

    companion object {
        private const val TAG = "OnDeviceNsfwModel"
        const val MODEL_ASSET_NAME = "nsfw_mobilenet_v2_224.tflite"
        const val MODEL_VERSION_TAG = "v1"
        const val INPUT_WIDTH = 224
        const val INPUT_HEIGHT = 224
        const val INPUT_CHANNELS = 3
        const val INPUT_ELEMENT_COUNT = INPUT_WIDTH * INPUT_HEIGHT * INPUT_CHANNELS
        const val OUTPUT_CLASS_COUNT = 5

        private val sharedEnvironment: Environment by lazy {
            Environment.create()
        }

        private val _isLoaded = MutableStateFlow(false)
        val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

        private val _lastLoadError = MutableStateFlow<String?>(null)
        val lastLoadError: StateFlow<String?> = _lastLoadError.asStateFlow()

        private val _lastInferenceTimeMs = MutableStateFlow(0L)
        val lastInferenceTimeMs: StateFlow<Long> = _lastInferenceTimeMs.asStateFlow()

        /**
         * Parses GantMan MobileNetV2's 5-class output vector strictly in index order:
         * `[0: drawings, 1: hentai, 2: neutral, 3: porn, 4: sexy]`.
         */
        internal fun parseOutputVector(raw: FloatArray, inferenceTimeMs: Long): NsfwModelScores {
            if (raw.size < OUTPUT_CLASS_COUNT) {
                return NsfwModelScores(
                    drawings = 0f,
                    hentai = 0f,
                    neutral = 1f,
                    porn = 0f,
                    sexy = 0f,
                    inferenceTimeMs = inferenceTimeMs,
                    isModelActive = false
                )
            }
            return NsfwModelScores(
                drawings = raw[0].coerceIn(0f, 1f),
                hentai = raw[1].coerceIn(0f, 1f),
                neutral = raw[2].coerceIn(0f, 1f),
                porn = raw[3].coerceIn(0f, 1f),
                sexy = raw[4].coerceIn(0f, 1f),
                inferenceTimeMs = inferenceTimeMs,
                isModelActive = true
            )
        }

        /**
         * Center-crops the bitmap to a balanced aspect ratio before scaling to 224x224 so tall
         * 9:16 Reels/Shorts are not horizontally distorted, then writes normalized RGB `[0..1]`.
         */
        internal fun preprocessCenterSquareRgbNormalized(
            source: Bitmap,
            pixelScratch: IntArray,
            floatOut: FloatArray
        ) {
            val w = source.width
            val h = source.height
            val cropBitmap: Bitmap
            val ownsCrop: Boolean

            // If aspect ratio is noticeably tall/wide (e.g. 9:16 Reel), center-crop around the subject
            val aspect = w.toFloat() / h.toFloat()
            if (aspect < 0.78f || aspect > 1.28f) {
                val side = minOf(w, h)
                val cropX = ((w - side) / 2).coerceIn(0, (w - side).coerceAtLeast(0))
                // Slightly bias vertical crop toward upper-middle torso/subject (44% from top)
                val cropY = (((h - side) * 0.44f).toInt()).coerceIn(0, (h - side).coerceAtLeast(0))
                cropBitmap = Bitmap.createBitmap(source, cropX, cropY, side, side)
                ownsCrop = true
            } else {
                cropBitmap = source
                ownsCrop = false
            }

            val scaled = if (cropBitmap.width != INPUT_WIDTH || cropBitmap.height != INPUT_HEIGHT) {
                Bitmap.createScaledBitmap(cropBitmap, INPUT_WIDTH, INPUT_HEIGHT, true)
            } else {
                cropBitmap
            }
            val software = if (scaled.config == Bitmap.Config.ARGB_8888) {
                scaled
            } else {
                scaled.copy(Bitmap.Config.ARGB_8888, false)
            }

            try {
                software.getPixels(pixelScratch, 0, INPUT_WIDTH, 0, 0, INPUT_WIDTH, INPUT_HEIGHT)
                fillNormalizedFloatTensor(pixelScratch, floatOut)
            } finally {
                if (software !== scaled && !software.isRecycled) software.recycle()
                if (scaled !== cropBitmap && !scaled.isRecycled) scaled.recycle()
                if (ownsCrop && !cropBitmap.isRecycled) cropBitmap.recycle()
            }
        }

        /**
         * Pure-JVM testable ARGB_8888 -> RGB `[0.0f, 1.0f]` tensor conversion.
         */
        internal fun fillNormalizedFloatTensor(pixels: IntArray, out: FloatArray) {
            val count = minOf(pixels.size, out.size / 3)
            val inv255 = 1.0f / 255.0f
            var outIdx = 0
            for (i in 0 until count) {
                val argb = pixels[i]
                out[outIdx++] = ((argb ushr 16) and 0xFF) * inv255
                out[outIdx++] = ((argb ushr 8) and 0xFF) * inv255
                out[outIdx++] = (argb and 0xFF) * inv255
            }
        }

        private fun stageModelAsset(context: Context): File {
            val target = File(context.noBackupFilesDir, "$MODEL_VERSION_TAG-$MODEL_ASSET_NAME")
            if (target.isFile && target.length() > 1_000_000L) {
                return target
            }
            context.noBackupFilesDir.listFiles()?.forEach { file ->
                if (file.name.endsWith("-$MODEL_ASSET_NAME") && file != target) {
                    runCatching { file.delete() }
                }
            }
            val tmp = File("${target.path}.tmp")
            context.assets.open(MODEL_ASSET_NAME).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            check(tmp.renameTo(target)) { "Failed to stage LiteRT model asset into noBackupFilesDir" }
            return target
        }

        private fun buildLowMemoryCpuOptions(
            context: Context,
            lowRamMode: Boolean
        ): CompiledModel.Options {
            return CompiledModel.Options(Accelerator.CPU).apply {
                val prefix = "$MODEL_ASSET_NAME-"
                val cacheFile = File(context.codeCacheDir, "$prefix$MODEL_VERSION_TAG.xnnpack_cache")
                context.codeCacheDir.listFiles()?.forEach { file ->
                    if (file.name.startsWith(prefix) &&
                        file.name.endsWith(".xnnpack_cache") &&
                        file != cacheFile
                    ) {
                        runCatching { file.delete() }
                    }
                }
                cpuOptions = CompiledModel.CpuOptions(
                    numThreads = if (lowRamMode) 1 else 2,
                    xnnPackFlags = 0x23,
                    xnnPackWeightCachePath = cacheFile.path
                )
            }
        }
    }
}
