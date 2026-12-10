package com.example.engine.ai

/**
 * Five-tier on-device content risk taxonomy used by [OnDeviceContentClassifier] to cleanly
 * separate ordinary benign videos from borderline suggestive, confirmed provocative, explicit
 * adult, and honestly unverified/unknown surfaces.
 */
enum class ContentRiskCategory(val displayName: String) {
    /** Legitimate safe content (sports, gym, swimming, ordinary fashion, normal dance, family, medical/educational). */
    SAFE("Safe"),

    /** Moderate or borderline suggestive content requiring concealment/review or rapid re-verification. */
    SUGGESTIVE("Suggestive"),

    /** Multi-signal confirmed sexually provocative content (sexualized dance, thirst traps, provocative framing/funnels). */
    PROVOCATIVE("Provocative"),

    /** High-confidence explicit pornography, visual nudity, or explicit adult domains/ads/queries. */
    EXPLICIT_ADULT("Explicit Adult"),

    /** Unreadable, DRM/FLAG_SECURE protected, layout-hidden, or insufficient signals for confident classification. */
    UNKNOWN("Unknown")
}

/**
 * Legacy-compatible coarse content classification category retained for existing callers.
 * New decision logic should inspect [AiClassificationResult.riskCategory] for the full
 * 5-class breakdown (`SAFE`, `SUGGESTIVE`, `PROVOCATIVE`, `EXPLICIT_ADULT`, `UNKNOWN`).
 */
enum class ContentCategory(val displayName: String) {
    /** Legitimate safe content (including educational, medical, family, sports, and clean media). */
    SAFE("Safe"),

    /** High-confidence sexually explicit, adult, or corroborated provocative content. */
    ADULT_OR_SEXUAL("Adult / Sexual"),

    /** Suggestive or moderate-risk content requiring concealment or conservative review. */
    SUGGESTIVE("Suggestive"),

    /** Unreadable, encrypted, layout-hidden, or insufficient signals for confident classification. */
    UNKNOWN("Unknown")
}

/**
 * Operational action risk verdict mapped from [ContentRiskCategory] and strictness policy.
 */
enum class ContentRiskLevel {
    /** Content is safe, benign, or unknown/awaiting borderline re-analysis; allow without interruption. */
    SAFE,

    /** Content is corroborated suggestive in balanced mode; conceal/blur pending user review. */
    SUSPICIOUS,

    /** Content is confirmed PROVOCATIVE or EXPLICIT_ADULT; block and skip automatically. */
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
 * Low-RAM visual frame metadata extracted from a downscaled on-device frame sample.
 *
 * CRITICAL DESIGN INVARIANT:
 * Skin pixel ratios are NEVER used as a sexual-content classifier, blocking trigger, or
 * standalone risk score booster. [frameHash] provides 64-bit perceptual dHash deduplication
 * and fast-scene-change measurement across distinct video frames.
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
 * Per-region portrait inference summary from the single shared LiteRT MobileNetV2 model,
 * preserving full-frame scene context plus upper/lower 9:16 video regions without aggressive
 * single center-square information loss.
 */
data class RegionNsfwSummary(
    val regionsEvaluated: Int = 1,
    val fullFrameSexy: Float = 0f,
    val fullFramePorn: Float = 0f,
    val upperRegionSexy: Float = 0f,
    val upperRegionPorn: Float = 0f,
    val lowerRegionSexy: Float = 0f,
    val lowerRegionPorn: Float = 0f,
    val dominantRegion: String = "full"
)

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
    val isModelActive: Boolean = true,
    val regionSummary: RegionNsfwSummary? = null
) {
    val explicitScore: Float get() = maxOf(porn, hentai)
    val combinedSexualScore: Float get() = (porn + hentai + sexy).coerceIn(0f, 1f)
    val safeScore: Float get() = (neutral + drawings).coerceIn(0f, 1f)
}

/**
 * Offline on-device body-pose and camera-framing geometry extracted via ML Kit Pose Detection.
 *
 * Helps separate ordinary upright/athletic/portrait/cultural-dance subjects from sexualized
 * body-focused camera framing (head-excluded torso/hip close-ups), arched/bent-over suggestive
 * poses, and rhythmic provocative dance motion across frames.
 *
 * Pose geometry alone NEVER triggers blocking — it is strictly combined with independent
 * visual/contextual signals inside [OnDeviceContentClassifier].
 */
data class PoseFramingSignals(
    val personDetected: Boolean = false,
    val isPoseDetectorActive: Boolean = false,
    val bodyFocusedFramingScore: Float = 0f,
    val suggestivePoseScore: Float = 0f,
    val athleticOrUprightScore: Float = 0f,
    val isHeadExcludedTorsoCrop: Boolean = false,
    val isBentOverOrArchedPose: Boolean = false,
    val isUprightNeutralOrAthletic: Boolean = false,
    val torsoViewportCoverage: Float = 0f,
    val hipCenterX: Float = 0.5f,
    val hipCenterY: Float = 0.5f,
    val shoulderCenterX: Float = 0.5f,
    val shoulderCenterY: Float = 0.3f,
    val meanLandmarkConfidence: Float = 0f
)

/**
 * Aggregated temporal visual & pose-motion evidence across perceptually distinct video frames
 * of the active feed item, preventing single-frame flicker false positives while catching
 * sustained provocative/thirst-trap and sexualized-dance videos across frames.
 */
data class MultiFrameVisualEvidence(
    val distinctFramesAnalyzed: Int,
    val maxPornScore: Float,
    val maxHentaiScore: Float,
    val maxSexyScore: Float,
    val meanSexyAndPornScore: Float,
    val confirmedProvocativeFrames: Int,
    val confirmedExplicitFrames: Int,
    val consistentProvocativeRatio: Float = if (distinctFramesAnalyzed > 0) {
        (confirmedProvocativeFrames.toFloat() / distinctFramesAnalyzed.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    },
    val repeatedBodyFocusedFrames: Int = 0,
    val repeatedSuggestivePoseFrames: Int = 0,
    val repeatedAthleticUprightFrames: Int = 0,
    val poseMotionOscillationScore: Float = 0f,
    val fastChangingSceneDetected: Boolean = false,
    val meanFrameHammingDistance: Float = 0f,
    val duplicateFramesSkipped: Int = 0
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
    val poseFraming: PoseFramingSignals? = null,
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
    val contentSignature: String,
    val riskCategory: ContentRiskCategory = when (category) {
        ContentCategory.SAFE -> ContentRiskCategory.SAFE
        ContentCategory.SUGGESTIVE -> ContentRiskCategory.SUGGESTIVE
        ContentCategory.ADULT_OR_SEXUAL -> ContentRiskCategory.EXPLICIT_ADULT
        ContentCategory.UNKNOWN -> ContentRiskCategory.UNKNOWN
    },
    val needsBorderlineReanalysis: Boolean = false
)
