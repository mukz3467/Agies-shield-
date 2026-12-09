package com.example.engine.ai

/**
 * Pure-JVM multi-frame visual evidence aggregator for moving social-media videos
 * (Instagram Reels, Facebook Reels/Watch, TikTok For You, YouTube Shorts, Spotlight).
 *
 * Responsibilities:
 * - Collects distinct sampled frames (deduplicated via 64-bit perceptual dHash so paused/static
 *   frames are never double-counted as separate video frames) over a bounded 6.5s sliding window.
 * - Enables immediate Frame-1 intervention on high-confidence explicit nudity/pornography, while
 *   confirming text-free provocative/thirst-trap videos across 2+ distinct frames before skipping.
 * - Signals [needsRapidFollowUpSample] when Frame 1 shows borderline provocative visual evidence
 *   so the service captures a second confirmation frame ~650ms later.
 */
object MultiFrameVisualAggregator {

    private const val WINDOW_TTL_MS = 6_500L
    private const val MAX_FRAMES_PER_STREAM = 5
    private const val DUPLICATE_HAMMING_THRESHOLD = 3

    private data class FrameObservation(
        val timestampMs: Long,
        val frameHash: Long,
        val scores: NsfwModelScores
    )

    private val lock = Any()
    private val streamWindows = HashMap<String, ArrayDeque<FrameObservation>>()

    /**
     * Records a new frame's [NsfwModelScores] for the active `(platformKey, surfaceType)` video
     * stream and returns the aggregated [MultiFrameVisualEvidence] across all distinct recent frames.
     */
    fun recordFrame(
        platformKey: String,
        surfaceType: String,
        frameHash: Long,
        scores: NsfwModelScores?,
        nowMs: Long = System.currentTimeMillis()
    ): MultiFrameVisualEvidence? {
        if (scores == null || !scores.isModelActive) return null
        val key = "$platformKey|$surfaceType"

        synchronized(lock) {
            val window = streamWindows.getOrPut(key) { ArrayDeque() }
            while (window.isNotEmpty() && nowMs - window.first().timestampMs > WINDOW_TTL_MS) {
                window.removeFirst()
            }

            // Deduplicate identical / near-identical paused frames so a static image doesn't
            // artificially count as 2 distinct video frames.
            val isDuplicateOfRecent = frameHash != 0L && window.any { obs ->
                obs.frameHash != 0L &&
                    OnDeviceVisionAnalyzer.hammingDistance64(obs.frameHash, frameHash) <= DUPLICATE_HAMMING_THRESHOLD
            }

            if (!isDuplicateOfRecent) {
                window.addLast(
                    FrameObservation(
                        timestampMs = nowMs,
                        frameHash = frameHash,
                        scores = scores
                    )
                )
                while (window.size > MAX_FRAMES_PER_STREAM) {
                    window.removeFirst()
                }
            }

            return summarizeLocked(window)
        }
    }

    /**
     * Returns `true` when the first frame of a video shows moderate/borderline sexually
     * provocative or explicit probability so the service should sample a rapid confirmation
     * frame (~650ms later) rather than waiting for the full periodic interval.
     */
    fun needsRapidFollowUpSample(scores: NsfwModelScores?): Boolean {
        if (scores == null || !scores.isModelActive) return false
        return scores.sexy in 0.45f..0.84f ||
            scores.porn in 0.32f..0.71f ||
            scores.hentai in 0.40f..0.77f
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

    private fun summarizeLocked(window: ArrayDeque<FrameObservation>): MultiFrameVisualEvidence {
        if (window.isEmpty()) {
            return MultiFrameVisualEvidence(0, 0f, 0f, 0f, 0f, 0, 0)
        }
        var maxPorn = 0f
        var maxHentai = 0f
        var maxSexy = 0f
        var sumSexyAndPorn = 0f
        var provocativeCount = 0
        var explicitCount = 0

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
        }

        return MultiFrameVisualEvidence(
            distinctFramesAnalyzed = window.size,
            maxPornScore = maxPorn,
            maxHentaiScore = maxHentai,
            maxSexyScore = maxSexy,
            meanSexyAndPornScore = (sumSexyAndPorn / window.size).coerceIn(0f, 1f),
            confirmedProvocativeFrames = provocativeCount,
            confirmedExplicitFrames = explicitCount
        )
    }
}
