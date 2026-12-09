package com.example.engine.ai

/**
 * Explicit on-device content classification categories required across social feeds,
 * recommendations, search queries, captions, OCR, and visual frame samples.
 */
enum class ContentCategory(val displayName: String) {
    /** Legitimate safe content (including educational, medical, family, sports, and clean media). */
    SAFE("Safe"),

    /** High-confidence sexually explicit, adult, or corroborated sexualized content. */
    ADULT_OR_SEXUAL("Adult / Sexual"),

    /** Suggestive, provocative, or moderate-risk content requiring concealment or conservative review. */
    SUGGESTIVE("Suggestive"),

    /** Unreadable, encrypted, layout-hidden, or insufficient signals for confident classification. */
    UNKNOWN("Unknown")
}

/**
 * Operational action risk verdict mapped from [ContentCategory] and strictness policy.
 */
enum class ContentRiskLevel {
    /** Content is safe or unknown in balanced mode; allow without interruption. */
    SAFE,

    /** Content is suggestive or uncertain in strict mode; conceal/blur pending review or skip. */
    SUSPICIOUS,

    /** Content is high-confidence adult/sexual; block and skip immediately. */
    UNSAFE
}

enum class ContentSignalCategory(val displayName: String) {
    SAFE_CONTEXT("Safe Content"),
    UNKNOWN_UNVERIFIED("Unknown / Limited Visibility"),
    EXPLICIT_ADULT("Sexually Explicit Content"),
    EROTIC_SUGGESTIVE("Erotic / Suggestive Content"),
    SEXUALIZED_DANCE_POSE("Sexualized Dance / Provocative Pose"),
    NUDITY_INTIMATE_EXPOSURE("Intimate Exposure Indicators"),
    ADULT_THUMBNAIL_PREVIEW("Adult Thumbnail / Video Preview"),
    SEXUALIZED_AD_RECOMMENDATION("Sexualized Ad / Recommendation"),
    BYPASS_REDIRECT("Suspicious Adult Redirect Link")
}

/**
 * Low-RAM visual features extracted from a downscaled on-device frame sample.
 * Note: Skin-tone ratios are supplementary heuristics only and NEVER classify content
 * as sexually explicit on their own.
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
 * Honest internal runtime status of the on-device video monitoring engine.
 * Distinguishes fully active visual + metadata monitoring from text-only/partial availability,
 * missing permissions, and runtime service failures.
 */
enum class VideoMonitoringStatus {
    /** Accessibility connected and on-device visual + contextual video monitoring active. */
    ACTIVE,

    /** Accessibility connected (text/metadata/URL), but visual frame sampling is unavailable or paused. */
    PARTIALLY_AVAILABLE,

    /** Required Accessibility permission is missing. */
    PERMISSION_MISSING,

    /** Accessibility service disconnected or visual analyzer encountered repeated runtime failures. */
    SERVICE_FAILED
}

/**
 * Offline 5-class NSFW CNN inference output from the bundled MobileNetV2 TFLite model
 * (GantMan/nsfw_model, MIT License) executed via LiteRT CompiledModel on-device.
 *
 * Output class indices: [0: drawings, 1: hentai, 2: neutral, 3: porn, 4: sexy].
 */
data class NsfwModelScores(
    val drawings: Float,
    val hentai: Float,
    val neutral: Float,
    val porn: Float,
    val sexy: Float,
    val inferenceTimeMs: Long = 0L,
    val isModelActive: Boolean = true
) {
    val explicitScore: Float get() = maxOf(porn, hentai)
    val combinedSexualScore: Float get() = (porn + hentai + sexy).coerceIn(0f, 1f)
    val safeScore: Float get() = (neutral + drawings).coerceIn(0f, 1f)
}

/**
 * Aggregated visual evidence across multiple distinct video frames of the active feed item,
 * preventing single-frame flicker false positives while catching moving provocative videos
 * even when no captions, hashtags, or OCR text exist.
 */
data class MultiFrameVisualEvidence(
    val distinctFramesAnalyzed: Int,
    val maxPornScore: Float,
    val maxHentaiScore: Float,
    val maxSexyScore: Float,
    val meanSexyAndPornScore: Float,
    val confirmedProvocativeFrames: Int,
    val confirmedExplicitFrames: Int
)

/**
 * Complete multi-layer signal bundle passed into [OnDeviceContentClassifier].
 */
data class AiClassificationInput(
    val platformKey: String,
    val surfaceType: String = "feed",
    val searchQuery: String = "",
    val captionText: String = "",
    val hashtags: List<String> = emptyList(),
    val ocrText: String = "",
    val imageLabels: List<Pair<String, Float>> = emptyList(),
    val visualFeatures: VisualFrameFeatures? = null,
    val nsfwScores: NsfwModelScores? = null,
    val multiFrameEvidence: MultiFrameVisualEvidence? = null,
    val urls: List<String> = emptyList(),
    val isSponsoredOrRecommended: Boolean = false,
    val isContentInaccessible: Boolean = false,
    val strictMode: Boolean = true,
    val isVideoSurface: Boolean = false,
    val hasReliableCardAssociation: Boolean = true
)

/**
 * Deterministic multi-layer classification verdict returned by [OnDeviceContentClassifier].
 */
data class AiClassificationResult(
    val category: ContentCategory,
    val riskLevel: ContentRiskLevel,
    val confidenceScore: Float,
    val primaryCategory: ContentSignalCategory,
    val reason: String,
    val matchedSignals: List<String>,
    val contentSignature: String
)
