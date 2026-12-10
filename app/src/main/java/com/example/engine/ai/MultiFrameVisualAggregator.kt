package com.example.engine.ai

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-JVM multi-frame visual & temporal-motion evidence aggregator for moving social-media videos
 * (Instagram Reels, Facebook Reels/Watch, TikTok For You, YouTube Shorts, Spotlight).
 *
 * Responsibilities:
 * - Collects genuinely distinct sampled frames (deduplicated via 64-bit perceptual dHash so paused
 *   or static frames are NEVER double-counted as separate video frames) over a bounded 6.5s window.
 * - Tracks temporal consistency of NSFW probabilities, body-focused camera framing, suggestive poses,
 *   ordinary upright/athletic poses, and rhythmic hip-vs-shoulder oscillation across frames.
 * - Detects fast-changing scenes (high consecutive perceptual Hamming distance) so the service can
 *   adaptively tighten sampling cadence without wasting battery on static/slow scenes.
 * - Requests rapid follow-up borderline re-analysis ([needsRapidFollowUpSample]) before allowing
 *   any single borderline frame to trigger a skip/block decision.
 */
object MultiFrameVisualAggregator {

    private const val WINDOW_TTL_MS = 6_500L
    private const val MAX_FRAMES_PER_STREAM = 6
    private const val DUPLICATE_HAMMING_THRESHOLD = 3
    private const val FAST_SCENE_HAMMING_THRESHOLD = 18f

    private data class FrameObservation(
        val timestampMs: Long,
        val frameHash: Long,
        val scores: NsfwModelScores,
        val poseFraming: PoseFramingSignals?
    )

    private data class StreamWindowState(
        val frames: ArrayDeque<FrameObservation> = ArrayDeque(),
        var duplicateFramesSkipped: Int = 0
    )

    private val lock = Any()
    private val streamWindows = HashMap<String, StreamWindowState>()

    /**
     * Records a new frame's [NsfwModelScores] and optional [PoseFramingSignals] for the active
     * `(platformKey, surfaceType)` video stream and returns the aggregated [MultiFrameVisualEvidence]
     * across all distinct recent frames.
     */
    fun recordFrame(
        platformKey: String,
        surfaceType: String,
        frameHash: Long,
        scores: NsfwModelScores?,
        nowMs: Long = System.currentTimeMillis(),
        poseFraming: PoseFramingSignals? = null
    ): MultiFrameVisualEvidence? {
        if (scores == null || !scores.isModelActive) return null
        val key = "$platformKey|$surfaceType"

        synchronized(lock) {
            val state = streamWindows.getOrPut(key) { StreamWindowState() }
            val window = state.frames
            while (window.isNotEmpty() && nowMs - window.first().timestampMs > WINDOW_TTL_MS) {
                window.removeFirst()
            }

            // Deduplicate identical / near-identical paused frames so a static image doesn't
            // artificially count as 2 distinct video frames.
            val isDuplicateOfRecent = frameHash != 0L && window.any { obs ->
                obs.frameHash != 0L &&
                    OnDeviceVisionAnalyzer.hammingDistance64(obs.frameHash, frameHash) <= DUPLICATE_HAMMING_THRESHOLD
            }

            if (isDuplicateOfRecent) {
                state.duplicateFramesSkipped++
            } else {
                window.addLast(
                    FrameObservation(
                        timestampMs = nowMs,
                        frameHash = frameHash,
                        scores = scores,
                        poseFraming = poseFraming
                    )
                )
                while (window.size > MAX_FRAMES_PER_STREAM) {
                    window.removeFirst()
                }
            }

            return summarizeLocked(state)
        }
    }

    /**
     * Returns `true` when the active frame is borderline (moderate/high `sexy` without explicit
     * nudity, moderate `porn`/`hentai`, body-focused/suggestive framing on Frame 1, or fast-changing
     * scene) so the service should re-analyze a rapid confirmation frame (~600ms later) before
     * making a final skip/block decision.
     */
    fun needsRapidFollowUpSample(
        scores: NsfwModelScores?,
        poseFraming: PoseFramingSignals? = null,
        fastChangingScene: Boolean = false
    ): Boolean {
        if (scores == null || !scores.isModelActive) {
            return poseFraming != null &&
                (poseFraming.bodyFocusedFramingScore >= 0.60f || poseFraming.suggestivePoseScore >= 0.60f)
        }
        val borderlineNsfw = scores.sexy >= 0.45f ||
            scores.porn in 0.30f..0.71f ||
            scores.hentai in 0.38f..0.77f
        val suggestiveVisualFraming = poseFraming != null &&
            !poseFraming.isUprightNeutralOrAthletic &&
            (poseFraming.bodyFocusedFramingScore >= 0.55f || poseFraming.suggestivePoseScore >= 0.55f)
        return borderlineNsfw || suggestiveVisualFraming || (fastChangingScene && scores.sexy >= 0.32f)
    }

    /**
     * Returns `true` when the active `(platformKey, surfaceType)` video stream exhibits rapid
     * scene transitions so adaptive sampling can shorten its interval temporarily.
     */
    fun isFastChangingStream(platformKey: String): Boolean {
        synchronized(lock) {
            val prefix = "$platformKey|"
            return streamWindows.entries.any { (key, state) ->
                key.startsWith(prefix) && summarizeLocked(state).fastChangingSceneDetected
            }
        }
    }

    fun resetStream(platformKey: String? = null) {
        synchronized(lock) {
            if (platformKey == null) {
                streamWindows.clear()
            } else {
                val prefix = "$platformKey|"
                streamWindows.keys.removeAll { it.startsWith(prefix) }
            }
        }
    }

    private fun summarizeLocked(state: StreamWindowState): MultiFrameVisualEvidence {
        val window = state.frames
        if (window.isEmpty()) {
            return MultiFrameVisualEvidence(0, 0f, 0f, 0f, 0f, 0, 0)
        }

        var maxPorn = 0f
        var maxHentai = 0f
        var maxSexy = 0f
        var sumSexyAndPorn = 0f
        var provocativeCount = 0
        var explicitCount = 0
        var repeatedBodyFocused = 0
        var repeatedSuggestivePose = 0
        var repeatedAthleticUpright = 0

        for (obs in window) {
            val s = obs.scores
            if (s.porn > maxPorn) maxPorn = s.porn
            if (s.hentai > maxHentai) maxHentai = s.hentai
            if (s.sexy > maxSexy) maxSexy = s.sexy
            val combined = (s.porn + s.hentai + s.sexy).coerceIn(0f, 1f)
            sumSexyAndPorn += combined

            if (s.sexy >= 0.54f || combined >= 0.58f) {
                provocativeCount++
            }
            if (s.porn >= 0.65f || s.hentai >= 0.72f || (s.porn + s.hentai) >= 0.72f) {
                explicitCount++
            }

            val pose = obs.poseFraming
            if (pose != null && pose.personDetected) {
                if (pose.isHeadExcludedTorsoCrop || pose.bodyFocusedFramingScore >= 0.58f) {
                    repeatedBodyFocused++
                }
                if (pose.isBentOverOrArchedPose || pose.suggestivePoseScore >= 0.58f) {
                    repeatedSuggestivePose++
                }
                if (pose.isUprightNeutralOrAthletic) {
                    repeatedAthleticUpright++
                }
            }
        }

        // Compute inter-frame perceptual Hamming distance for fast-changing video detection
        var hammingSum = 0
        var hammingPairs = 0
        val list = window.toList()
        for (i in 1 until list.size) {
            val prevHash = list[i - 1].frameHash
            val currHash = list[i].frameHash
            if (prevHash != 0L && currHash != 0L) {
                hammingSum += OnDeviceVisionAnalyzer.hammingDistance64(prevHash, currHash)
                hammingPairs++
            }
        }
        val meanHamming = if (hammingPairs > 0) hammingSum.toFloat() / hammingPairs.toFloat() else 0f
        val fastChanging = hammingPairs >= 1 && meanHamming >= FAST_SCENE_HAMMING_THRESHOLD

        val oscillationScore = computeProvocativeHipOscillationScore(list.mapNotNull { it.poseFraming })
        val consistentRatio = (provocativeCount.toFloat() / window.size.toFloat()).coerceIn(0f, 1f)

        return MultiFrameVisualEvidence(
            distinctFramesAnalyzed = window.size,
            maxPornScore = maxPorn,
            maxHentaiScore = maxHentai,
            maxSexyScore = maxSexy,
            meanSexyAndPornScore = (sumSexyAndPorn / window.size).coerceIn(0f, 1f),
            confirmedProvocativeFrames = provocativeCount,
            confirmedExplicitFrames = explicitCount,
            consistentProvocativeRatio = consistentRatio,
            repeatedBodyFocusedFrames = repeatedBodyFocused,
            repeatedSuggestivePoseFrames = repeatedSuggestivePose,
            repeatedAthleticUprightFrames = repeatedAthleticUpright,
            poseMotionOscillationScore = oscillationScore,
            fastChangingSceneDetected = fastChanging,
            meanFrameHammingDistance = meanHamming,
            duplicateFramesSkipped = state.duplicateFramesSkipped
        )
    }

    /**
     * Pure-JVM temporal pose-motion discriminator distinguishing repeated provocative hip/pelvic
     * motion (twerking / grinding / isolated hip sway with relatively stationary upper torso)
     * from ordinary full-body dancing, running, sports, or walking (where shoulders and hips move
     * together across the frame).
     */
    internal fun computeProvocativeHipOscillationScore(poses: List<PoseFramingSignals>): Float {
        val detected = poses.filter { it.personDetected }
        if (detected.size < 2) return 0f

        var totalHipMotion = 0f
        var totalShoulderMotion = 0f
        var hipDirectionReversals = 0
        var prevHipDx = 0f
        var prevHipDy = 0f

        for (i in 1 until detected.size) {
            val prev = detected[i - 1]
            val curr = detected[i]
            val hipDx = curr.hipCenterX - prev.hipCenterX
            val hipDy = curr.hipCenterY - prev.hipCenterY
            val shDx = curr.shoulderCenterX - prev.shoulderCenterX
            val shDy = curr.shoulderCenterY - prev.shoulderCenterY

            totalHipMotion += hypot(hipDx.toDouble(), hipDy.toDouble()).toFloat()
            totalShoulderMotion += hypot(shDx.toDouble(), shDy.toDouble()).toFloat()

            if (i >= 2) {
                val reversedX = (prevHipDx * hipDx < 0f) && abs(hipDx) >= 0.035f && abs(prevHipDx) >= 0.035f
                val reversedY = (prevHipDy * hipDy < 0f) && abs(hipDy) >= 0.035f && abs(prevHipDy) >= 0.035f
                if (reversedX || reversedY) hipDirectionReversals++
            }
            prevHipDx = hipDx
            prevHipDy = hipDy
        }

        val transitions = (detected.size - 1).coerceAtLeast(1)
        val avgHipMotion = totalHipMotion / transitions
        if (avgHipMotion < 0.045f) return 0f

        // Isolated hip motion ratio: high when hips oscillate while shoulders stay relatively anchored;
        // close to 1.0 during ordinary full-body dancing, jogging, football, or swimming.
        val isolationRatio = totalHipMotion / maxOf(totalShoulderMotion, 0.025f)
        if (isolationRatio < 1.85f) return 0f

        var score = 0f
        if (isolationRatio >= 2.2f && avgHipMotion >= 0.06f) score += 0.56f
        else if (isolationRatio >= 1.85f) score += 0.36f

        if (hipDirectionReversals >= 1) score += 0.24f
        if (detected.count { it.isBentOverOrArchedPose || it.suggestivePoseScore >= 0.55f } >= 2) {
            score += 0.20f
        }
        return score.coerceIn(0f, 1f)
    }
}
