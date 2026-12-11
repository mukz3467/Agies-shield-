package com.example.engine.video

import android.Manifest
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.local.ScannedVideoEntity
import com.example.data.repository.AegisRepository
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceNsfwModelClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

enum class LibraryScanState {
    IDLE,
    PERMISSION_DENIED,
    SCANNING,
    PAUSED_LOW_MEMORY,
    PAUSED_SCREEN_OFF,
    COMPLETED
}

enum class SavedVideoVerdict(val dbValue: String) {
    SAFE("SAFE"),
    FLAGGED_EXPLICIT("FLAGGED_EXPLICIT"),
    UNSCANNABLE("UNSCANNABLE")
}

data class SavedVideoFrameEvaluation(
    val verdict: SavedVideoVerdict,
    val maxPornScore: Float,
    val maxSexyScore: Float,
    val flaggedFrameCount: Int,
    val analyzedFrameCount: Int
)

/**
 * Optional-Permission Incremental Local Saved-Video Scanner.
 *
 * - Discovers existing saved videos through Android `MediaStore.Video.Media` ONLY when the user
 *   has already granted optional media video permission (`READ_MEDIA_VIDEO` on API 33+,
 *   `READ_EXTERNAL_STORAGE` on API <= 32). If denied, reports [LibraryScanState.PERMISSION_DENIED]
 *   honestly without crashing or claiming scanned.
 * - Extracts actual representative frames locally via [MediaMetadataRetriever] (NOT filename or
 *   metadata alone!) and analyzes them with the **single shared** [OnDeviceNsfwModelClassifier].
 * - Zero screenshots or frames are saved to disk or uploaded off-device; every bitmap is recycled
 *   immediately after inference.
 * - Persists incremental scan metadata `(mediaId, sizeBytes, dateModifiedSec, verdict)` in Room
 *   so unchanged files are NEVER rescanned repeatedly.
 * - Bounded low-RAM background execution (max 12 videos/pass, pauses on screen-off or low memory).
 */
object LocalVideoLibraryScanner {

    private const val TAG = "LocalVideoScanner"
    private const val MAX_VIDEOS_PER_PASS = 12
    private const val MIN_SCAN_INTERVAL_MS = 5 * 60_000L
    private const val INTER_FRAME_YIELD_MS = 140L
    private const val FRAME_TARGET_DIM = 224
    private const val NEXT_BATCH_DELAY_MS = 20_000L

    // Multi-frame explicit confirmation thresholds for saved video files
    private const val SAVED_SINGLE_UNMISTAKABLE_PORN = 0.82f
    private const val SAVED_SINGLE_UNMISTAKABLE_HENTAI = 0.85f
    private const val SAVED_SINGLE_MAX_NEUTRAL = 0.22f
    private const val SAVED_MULTI_FRAME_PORN = 0.58f
    private const val SAVED_MULTI_FRAME_HENTAI = 0.65f
    private const val SAVED_COMBINED_SEXUAL = 0.85f
    private const val SAVED_COMBINED_MIN_PORN = 0.42f

    private val scannerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanInFlight = AtomicBoolean(false)

    @Volatile
    private var scanJob: Job? = null

    @Volatile
    private var lastPassCompletedMs: Long = 0L

    @Volatile
    private var lowMemoryPaused: Boolean = false

    private val _scanState = MutableStateFlow(LibraryScanState.IDLE)
    val scanState: StateFlow<LibraryScanState> = _scanState.asStateFlow()

    private val _flaggedVideoDisplayNames = MutableStateFlow<Set<String>>(emptySet())
    val flaggedVideoDisplayNames: StateFlow<Set<String>> = _flaggedVideoDisplayNames.asStateFlow()

    private val _lastPassVideosScanned = MutableStateFlow(0)
    val lastPassVideosScanned: StateFlow<Int> = _lastPassVideosScanned.asStateFlow()

    fun hasVideoLibraryPermission(context: Context): Boolean {
        val hasFullVideoAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VIDEO
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
        if (hasFullVideoAccess) return true

        // Android 14+ may grant access only to media explicitly selected by the user.
        return Build.VERSION.SDK_INT >= 34 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Pure-JVM incremental cache check: returns `false` when the saved video's size and
     * modification timestamp match the existing Room record (avoiding redundant rescanning).
     */
    fun shouldRescanVideo(
        existing: ScannedVideoEntity?,
        sizeBytes: Long,
        dateModifiedSec: Long
    ): Boolean {
        if (existing == null) return true
        return existing.sizeBytes != sizeBytes || existing.dateModifiedSec != dateModifiedSec
    }

    /**
     * Computes 3–5 representative microsecond timestamps across a video's duration.
     */
    fun computeRepresentativeTimestampsUs(durationMs: Long): List<Long> {
        if (durationMs <= 0L) return listOf(0L)
        val fractions = when {
            durationMs < 5_000L -> listOf(0.20, 0.50, 0.80)
            durationMs < 30_000L -> listOf(0.15, 0.40, 0.65, 0.85)
            else -> listOf(0.12, 0.32, 0.52, 0.72, 0.88)
        }
        return fractions.map { f ->
            (durationMs * f * 1000.0).toLong().coerceAtLeast(0L)
        }.distinct()
    }

    /**
     * Pure-JVM multi-frame evaluation over representative frames decoded from a saved video.
     * Ensures safe educational, family, religious, and harmless videos are NEVER falsely flagged
     * on a single noisy/borderline frame.
     */
    fun evaluateSampledVideoFrames(frameScores: List<NsfwModelScores>): SavedVideoFrameEvaluation {
        val activeScores = frameScores.filter { it.isModelActive }
        if (activeScores.isEmpty()) {
            return SavedVideoFrameEvaluation(
                verdict = SavedVideoVerdict.UNSCANNABLE,
                maxPornScore = 0f,
                maxSexyScore = 0f,
                flaggedFrameCount = 0,
                analyzedFrameCount = 0
            )
        }

        val maxPorn = activeScores.maxOf { it.porn }
        val maxSexy = activeScores.maxOf { it.sexy }
        val explicitFrames = activeScores.count { s ->
            s.porn >= SAVED_MULTI_FRAME_PORN || s.hentai >= SAVED_MULTI_FRAME_HENTAI
        }
        val combinedSexualFrames = activeScores.count { s ->
            (s.porn + s.sexy) >= SAVED_COMBINED_SEXUAL && s.porn >= SAVED_COMBINED_MIN_PORN
        }
        val unmistakableSingleFrame = activeScores.any { s ->
            (s.porn >= SAVED_SINGLE_UNMISTAKABLE_PORN || s.hentai >= SAVED_SINGLE_UNMISTAKABLE_HENTAI) &&
                s.neutral <= SAVED_SINGLE_MAX_NEUTRAL
        }
        val suggestiveFrameSignals = activeScores.map { s ->
            SustainedSuggestiveVideoPolicy.FrameSignal(s.sexy, s.neutral)
        }
        val confirmedSexyFrameCount =
            SustainedSuggestiveVideoPolicy.confirmedFrameCount(suggestiveFrameSignals)
        val sustainedSuggestiveVideo =
            SustainedSuggestiveVideoPolicy.isConfirmed(suggestiveFrameSignals)

        val verdict = when {
            explicitFrames >= 2 -> SavedVideoVerdict.FLAGGED_EXPLICIT
            unmistakableSingleFrame -> SavedVideoVerdict.FLAGGED_EXPLICIT
            combinedSexualFrames >= 3 -> SavedVideoVerdict.FLAGGED_EXPLICIT
            sustainedSuggestiveVideo -> SavedVideoVerdict.FLAGGED_EXPLICIT
            else -> SavedVideoVerdict.SAFE
        }

        return SavedVideoFrameEvaluation(
            verdict = verdict,
            maxPornScore = maxPorn,
            maxSexyScore = maxSexy,
            flaggedFrameCount = maxOf(
                explicitFrames,
                if (unmistakableSingleFrame) 1 else 0,
                if (sustainedSuggestiveVideo) confirmedSexyFrameCount else 0
            ),
            analyzedFrameCount = activeScores.size
        )
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            lowMemoryPaused = true
            scanJob?.cancel()
            scanInFlight.set(false)
            _scanState.value = LibraryScanState.PAUSED_LOW_MEMORY
        }
    }

    fun clearLowMemoryPause() {
        lowMemoryPaused = false
    }

    /**
     * Schedules a bounded incremental scan of existing MediaStore videos if optional permission
     * is granted and memory/power conditions permit.
     */
    fun scheduleIncrementalScanIfPermitted(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        if (!hasVideoLibraryPermission(appContext)) {
            _scanState.value = LibraryScanState.PERMISSION_DENIED
            return
        }
        if (lowMemoryPaused) {
            _scanState.value = LibraryScanState.PAUSED_LOW_MEMORY
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastPassCompletedMs < MIN_SCAN_INTERVAL_MS) {
            return
        }
        if (!scanInFlight.compareAndSet(false, true)) return

        scanJob = scannerScope.launch {
            try {
                runBoundedIncrementalPass(appContext)
            } finally {
                scanInFlight.set(false)
            }
        }
    }

    /**
     * Hydrates the in-memory set of previously flagged saved-video filenames from Room so live
     * Gallery/Files/VLC playback checks can immediately recognize already-verified explicit files.
     */
    suspend fun hydrateFlaggedVideoNames(repository: AegisRepository) {
        runCatching {
            val flagged = repository.getFlaggedScannedVideosOnce()
            _flaggedVideoDisplayNames.value = flagged.map { it.displayName }.filter { it.isNotBlank() }.toSet()
        }
    }

    internal suspend fun runBoundedIncrementalPass(context: Context): LibraryScanState {
        if (!hasVideoLibraryPermission(context)) {
            _scanState.value = LibraryScanState.PERMISSION_DENIED
            return LibraryScanState.PERMISSION_DENIED
        }
        if (lowMemoryPaused) {
            _scanState.value = LibraryScanState.PAUSED_LOW_MEMORY
            return LibraryScanState.PAUSED_LOW_MEMORY
        }

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager != null && !powerManager.isInteractive) {
            _scanState.value = LibraryScanState.PAUSED_SCREEN_OFF
            return LibraryScanState.PAUSED_SCREEN_OFF
        }

        val repo = AegisRepository.getInstance(context)
        hydrateFlaggedVideoNames(repo)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val classifier = OnDeviceNsfwModelClassifier.getSharedInstance(
            context = context,
            lowRamMode = am?.isLowRamDevice == true
        )

        _scanState.value = LibraryScanState.SCANNING
        var scannedThisPass = 0

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DURATION
        )

        val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        val cursor = runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )
        }.getOrNull()

        if (cursor == null) {
            _scanState.value = LibraryScanState.COMPLETED
            lastPassCompletedMs = System.currentTimeMillis()
            return LibraryScanState.COMPLETED
        }

        cursor.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val modIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val durIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

            while (c.moveToNext() && scannedThisPass < MAX_VIDEOS_PER_PASS) {
                if (lowMemoryPaused) {
                    _scanState.value = LibraryScanState.PAUSED_LOW_MEMORY
                    return LibraryScanState.PAUSED_LOW_MEMORY
                }
                if (powerManager != null && !powerManager.isInteractive) {
                    _scanState.value = LibraryScanState.PAUSED_SCREEN_OFF
                    return LibraryScanState.PAUSED_SCREEN_OFF
                }

                val mediaId = c.getLong(idIdx)
                val displayName = c.getString(nameIdx).orEmpty()
                val sizeBytes = c.getLong(sizeIdx)
                val dateModifiedSec = c.getLong(modIdx)
                val durationMs = c.getLong(durIdx)

                val existing = repo.getScannedVideoById(mediaId)
                if (!shouldRescanVideo(existing, sizeBytes, dateModifiedSec)) {
                    continue
                }

                val contentUri = ContentUris.withAppendedId(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    mediaId
                )
                val frameScores = extractAndClassifyRepresentativeFrames(
                    context = context,
                    contentUri = contentUri,
                    durationMs = durationMs,
                    classifier = classifier
                )
                val eval = evaluateSampledVideoFrames(frameScores)
                val record = ScannedVideoEntity(
                    mediaId = mediaId,
                    displayName = displayName,
                    sizeBytes = sizeBytes,
                    dateModifiedSec = dateModifiedSec,
                    durationMs = durationMs,
                    verdict = eval.verdict.dbValue,
                    maxPornScore = eval.maxPornScore,
                    maxSexyScore = eval.maxSexyScore,
                    flaggedFrameCount = eval.flaggedFrameCount
                )
                repo.upsertScannedVideo(record)
                if (eval.verdict == SavedVideoVerdict.FLAGGED_EXPLICIT && displayName.isNotBlank()) {
                    _flaggedVideoDisplayNames.value = _flaggedVideoDisplayNames.value + displayName
                }
                scannedThisPass++
            }
        }

        _lastPassVideosScanned.value = scannedThisPass
        lastPassCompletedMs = System.currentTimeMillis()
        _scanState.value = LibraryScanState.COMPLETED
        Log.d(TAG, "Incremental saved-video scan complete: scanned=$scannedThisPass, flagged=${_flaggedVideoDisplayNames.value.size}")

        // Continue through the library in bounded batches. Each pass remains capped at 12 videos
        // to protect 4GB devices; the next pass skips unchanged cached items and reaches the next
        // unscanned files. Stop naturally when a pass finds no additional videos.
        if (scannedThisPass >= MAX_VIDEOS_PER_PASS && !lowMemoryPaused) {
            scannerScope.launch {
                delay(NEXT_BATCH_DELAY_MS)
                scheduleIncrementalScanIfPermitted(context.applicationContext, force = true)
            }
        }
        return LibraryScanState.COMPLETED
    }

    private suspend fun extractAndClassifyRepresentativeFrames(
        context: Context,
        contentUri: android.net.Uri,
        durationMs: Long,
        classifier: OnDeviceNsfwModelClassifier
    ): List<NsfwModelScores> {
        val timestampsUs = computeRepresentativeTimestampsUs(durationMs)
        val scores = ArrayList<NsfwModelScores>(timestampsUs.size)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, contentUri)
            for (timeUs in timestampsUs) {
                if (lowMemoryPaused) break
                val rawBitmap: Bitmap? = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            timeUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            FRAME_TARGET_DIM,
                            FRAME_TARGET_DIM
                        )
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull()

                if (rawBitmap != null) {
                    try {
                        classifier.classifyBitmap(rawBitmap)?.let { scores.add(it) }
                    } finally {
                        if (!rawBitmap.isRecycled) rawBitmap.recycle()
                    }
                }
                delay(INTER_FRAME_YIELD_MS)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to decode frames for saved video $contentUri: ${t.message}")
        } finally {
            runCatching { retriever.release() }
        }
        return scores
    }

    internal fun resetForTests() {
        scanJob?.cancel()
        scanInFlight.set(false)
        lowMemoryPaused = false
        lastPassCompletedMs = 0L
        _scanState.value = LibraryScanState.IDLE
        _flaggedVideoDisplayNames.value = emptySet()
        _lastPassVideosScanned.value = 0
    }
}
