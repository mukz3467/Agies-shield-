package com.example.engine.video

/**
 * Shared conservative policy for identifying sustained sexually suggestive video content.
 * A single NSFW-model "sexy" score is not sufficient to block content.
 */
internal object SustainedSuggestiveVideoPolicy {
    private const val MIN_DISTINCT_FRAMES = 3
    // Moderate calibration: retain 3 distinct-frame confirmation while reducing missed
    // sustained suggestive clips that score just below the previous very conservative cutoff.
    private const val MIN_SEXY_SCORE = 0.78f
    private const val MAX_NEUTRAL_SCORE = 0.22f
    private const val MIN_MEAN_CONFIRMED_SEXY = 0.80

    data class FrameSignal(val sexyScore: Float, val neutralScore: Float)

    fun confirmedFrameCount(frames: List<FrameSignal>): Int =
        frames.count { it.sexyScore >= MIN_SEXY_SCORE && it.neutralScore <= MAX_NEUTRAL_SCORE }

    fun isConfirmed(frames: List<FrameSignal>): Boolean {
        if (frames.size < MIN_DISTINCT_FRAMES) return false
        val confirmed = frames.filter {
            it.sexyScore >= MIN_SEXY_SCORE && it.neutralScore <= MAX_NEUTRAL_SCORE
        }
        if (confirmed.size < MIN_DISTINCT_FRAMES) return false
        return confirmed.map { it.sexyScore }.average() >= MIN_MEAN_CONFIRMED_SEXY
    }
}
