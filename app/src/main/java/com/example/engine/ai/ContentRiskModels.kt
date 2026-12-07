package com.example.engine.ai

/**
 * Three-tier on-device content risk verdict used by Aegis Shield's AI Social Media Content Shield.
 */
enum class ContentRiskLevel {
    /** Content is safe and allowed without interruption. */
    SAFE,

    /** Content shows moderate sexualized/erotic indicators; conceal/blur pending skip or dismissal. */
    SUSPICIOUS,

    /** Content is sexually explicit, nude, or high-confidence sexualized; block and skip immediately. */
    UNSAFE
}

enum class ContentSignalCategory(val displayName: String) {
    SAFE_CONTEXT("Safe Content"),
    EXPLICIT_ADULT("Sexually Explicit Content"),
    EROTIC_SUGGESTIVE("Erotic / Suggestive Content"),
    SEXUALIZED_DANCE_POSE("Sexualized Dance / Provocative Pose"),
    NUDITY_INTIMATE_EXPOSURE("Nudity / Intimate Exposure"),
    ADULT_THUMBNAIL_PREVIEW("Adult Thumbnail / Video Preview"),
    SEXUALIZED_AD_RECOMMENDATION("Sexualized Ad / Recommendation"),
    BYPASS_REDIRECT("Suspicious Adult Redirect Link")
}

/**
 * Low-RAM visual features extracted from a downscaled on-device frame sample.
 */
data class VisualFrameFeatures(
    val skinPixelRatio: Float,
    val centralSkinClusterRatio: Float,
    val averageLuma: Float,
    val frameHash: Long,
    val mediaViewportSkinRatio: Float = centralSkinClusterRatio,
    val peakGridCellSkinRatio: Float = centralSkinClusterRatio
)

/**
 * Complete multi-layer signal bundle passed into [OnDeviceContentClassifier].
 */
data class AiClassificationInput(
    val platformKey: String,
    val surfaceType: String = "feed",
    val captionText: String = "",
    val hashtags: List<String> = emptyList(),
    val ocrText: String = "",
    val imageLabels: List<Pair<String, Float>> = emptyList(),
    val visualFeatures: VisualFrameFeatures? = null,
    val urls: List<String> = emptyList(),
    val isSponsoredOrRecommended: Boolean = false,
    val strictMode: Boolean = true
)

/**
 * Deterministic multi-layer classification verdict returned by [OnDeviceContentClassifier].
 */
data class AiClassificationResult(
    val riskLevel: ContentRiskLevel,
    val confidenceScore: Float,
    val primaryCategory: ContentSignalCategory,
    val reason: String,
    val matchedSignals: List<String>,
    val contentSignature: String
)
