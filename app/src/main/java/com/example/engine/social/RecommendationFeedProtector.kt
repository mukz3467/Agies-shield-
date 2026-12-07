package com.example.engine.social

import android.view.accessibility.AccessibilityNodeInfo
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.AiClassificationResult
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.ContentSignalCategory
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceVisualSignals
import java.util.Locale

/**
 * Action taken by [RecommendationFeedProtector] on a visible social media card or video.
 */
enum class FeedProtectionAction {
    /** Content is safe; do not interrupt the user. */
    ALLOW,

    /** Content is suspicious; conceal/blur via permitted accessibility overlay pending skip or dismissal. */
    HIDE_OR_BLUR_OVERLAY,

    /** Content is unsafe or previously blocked; immediately block autoplay and skip/exit card. */
    BLOCK_AND_SKIP
}

/**
 * Visible metadata extracted from a social media feed, recommendation card, or video surface.
 */
data class ExtractedFeedCard(
    val platformKey: String,
    val surfaceType: String,
    val captionText: String,
    val hashtags: List<String>,
    val urls: List<String>,
    val isSponsoredOrRecommended: Boolean,
    val hasVideoPlayer: Boolean,
    val searchQuery: String = "",
    val isLayoutInaccessible: Boolean = false
)

/**
 * Decision emitted by [RecommendationFeedProtector.evaluateFeedCard].
 */
data class FeedProtectionDecision(
    val action: FeedProtectionAction,
    val classification: AiClassificationResult,
    val wasPreviouslyBlocked: Boolean,
    val platformKey: String,
    val surfaceType: String
)

/**
 * Dedicated Social Media Recommendation Feed Protection module.
 *
 * Responsibilities:
 * - Extracts visible captions, hashtags, recommendation/sponsored badges, URLs, and video player cues
 *   from supported social apps and browsers via permitted Accessibility nodes.
 * - Combines visible metadata with on-device ML Kit OCR, image labels, and low-RAM frame features
 *   through [OnDeviceContentClassifier].
 * - Maintains a bounded LRU cache of blocked content signatures so repeated exposure to previously
 *   blocked recommendation cards is prevented immediately.
 * - Never claims to modify private third-party platform recommendation algorithms; filters only
 *   what is visibly rendered on-device and reports inaccessible/hidden layouts honestly as UNKNOWN.
 */
object RecommendationFeedProtector {

    private const val MAX_BLOCKED_SIGNATURES = 200
    private const val MAX_DISMISSED_SIGNATURES = 40
    private const val DISMISSED_TTL_MS = 60_000L

    private val lock = Any()

    private val blockedSignatureCache = object : LinkedHashMap<String, String>(
        MAX_BLOCKED_SIGNATURES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_BLOCKED_SIGNATURES
        }
    }

    private val dismissedSuspiciousCache = object : LinkedHashMap<String, Long>(
        MAX_DISMISSED_SIGNATURES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_DISMISSED_SIGNATURES
        }
    }

    /**
     * Evaluates a visible social media card/video using multi-layer on-device AI signals
     * and repeat-exposure memory. Pure JVM-safe and unit-testable.
     */
    fun evaluateFeedCard(
        card: ExtractedFeedCard,
        visualSignals: OnDeviceVisualSignals? = null,
        strictMode: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): FeedProtectionDecision {
        val combinedTextLower = buildString {
            if (card.searchQuery.isNotBlank()) append(card.searchQuery).append(' ')
            if (card.captionText.isNotBlank()) append(card.captionText).append(' ')
            if (card.hashtags.isNotEmpty()) append(card.hashtags.joinToString(" ")).append(' ')
            if (!visualSignals?.ocrText.isNullOrBlank()) append(visualSignals.ocrText)
        }.trim().lowercase(Locale.US)

        val candidateSignature = OnDeviceContentClassifier.buildContentSignature(
            platformKey = card.platformKey,
            textLower = combinedTextLower,
            urls = card.urls,
            frameHash = visualSignals?.visualFeatures?.frameHash ?: 0L
        )

        // Prevent repeated exposure to any content card previously blocked on this device
        val cachedReason = synchronized(lock) { blockedSignatureCache[candidateSignature] }
        if (cachedReason != null && (combinedTextLower.length >= 6 || card.urls.isNotEmpty() || (visualSignals?.visualFeatures?.frameHash ?: 0L) != 0L)) {
            val repeatResult = AiClassificationResult(
                category = com.example.engine.ai.ContentCategory.ADULT_OR_SEXUAL,
                riskLevel = ContentRiskLevel.UNSAFE,
                confidenceScore = 0.99f,
                primaryCategory = ContentSignalCategory.EROTIC_SUGGESTIVE,
                reason = "Repeat exposure prevented ($cachedReason)",
                matchedSignals = listOf("cached_blocked_signature:$candidateSignature"),
                contentSignature = candidateSignature
            )
            return FeedProtectionDecision(
                action = FeedProtectionAction.BLOCK_AND_SKIP,
                classification = repeatResult,
                wasPreviouslyBlocked = true,
                platformKey = card.platformKey,
                surfaceType = card.surfaceType
            )
        }

        val classification = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = card.platformKey,
                surfaceType = card.surfaceType,
                searchQuery = card.searchQuery,
                captionText = card.captionText,
                hashtags = card.hashtags,
                ocrText = visualSignals?.ocrText.orEmpty(),
                imageLabels = visualSignals?.imageLabels.orEmpty(),
                visualFeatures = visualSignals?.visualFeatures,
                urls = card.urls,
                isSponsoredOrRecommended = card.isSponsoredOrRecommended,
                isContentInaccessible = card.isLayoutInaccessible && visualSignals == null,
                strictMode = strictMode
            )
        )

        val action = when (classification.riskLevel) {
            ContentRiskLevel.UNSAFE -> {
                synchronized(lock) {
                    blockedSignatureCache[classification.contentSignature] = classification.primaryCategory.displayName
                }
                FeedProtectionAction.BLOCK_AND_SKIP
            }
            ContentRiskLevel.SUSPICIOUS -> {
                val isRecentlyDismissed = synchronized(lock) {
                    val expiresAt = dismissedSuspiciousCache[classification.contentSignature]
                    if (expiresAt != null && expiresAt > nowMs) {
                        true
                    } else {
                        if (expiresAt != null) dismissedSuspiciousCache.remove(classification.contentSignature)
                        false
                    }
                }
                if (isRecentlyDismissed) {
                    FeedProtectionAction.ALLOW
                } else {
                    FeedProtectionAction.HIDE_OR_BLUR_OVERLAY
                }
            }
            ContentRiskLevel.SAFE -> FeedProtectionAction.ALLOW
        }

        return FeedProtectionDecision(
            action = action,
            classification = classification,
            wasPreviouslyBlocked = false,
            platformKey = card.platformKey,
            surfaceType = card.surfaceType
        )
    }

    /**
     * Marks a [ContentRiskLevel.SUSPICIOUS] card signature as dismissed by the user for 60s
     * so a benign card does not immediately re-trigger the veil while scrolling past.
     * Note: [ContentRiskLevel.UNSAFE] signatures can never be dismissed via this helper.
     */
    fun markSuspiciousDismissed(signature: String, nowMs: Long = System.currentTimeMillis()) {
        if (signature.isBlank()) return
        synchronized(lock) {
            if (!blockedSignatureCache.containsKey(signature)) {
                dismissedSuspiciousCache[signature] = nowMs + DISMISSED_TTL_MS
            }
        }
    }

    /**
     * Records a card signature directly as blocked (e.g., when the user chooses "Skip & Block"
     * on a suspicious card overlay) so it won't resurface later in the session.
     */
    fun rememberBlockedSignature(signature: String, reasonLabel: String) {
        if (signature.isBlank()) return
        synchronized(lock) {
            dismissedSuspiciousCache.remove(signature)
            blockedSignatureCache[signature] = reasonLabel
        }
    }

    fun getBlockedSignatureCount(): Int = synchronized(lock) { blockedSignatureCache.size }

    fun clearCaches() {
        synchronized(lock) {
            blockedSignatureCache.clear()
            dismissedSuspiciousCache.clear()
        }
    }

    /**
     * Walks the visible accessibility node tree (bounded depth & node count for low-RAM speed)
     * to extract captions, hashtags, URLs, sponsored/recommended cues, and video player indicators.
     */
    fun extractFeedCardFromTree(
        packageName: String,
        platformKey: String,
        root: AccessibilityNodeInfo
    ): ExtractedFeedCard {
        val textSnippets = mutableListOf<String>()
        val hashtags = LinkedHashSet<String>()
        val urls = LinkedHashSet<String>()
        var searchQuery = ""
        var isSponsoredOrRecommended = false
        var hasVideoPlayer = false
        var surfaceType = "feed"
        var visited = 0

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 10 || visited > 90) return
            visited++

            val viewId = node.viewIdResourceName?.lowercase(Locale.US).orEmpty()
            val className = node.className?.toString()?.lowercase(Locale.US).orEmpty()
            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()

            if (searchQuery.isEmpty() && rawText.length in 2..120 &&
                (node.isEditable || viewId.contains("search") || viewId.contains("query"))
            ) {
                searchQuery = rawText
            }

            if (viewId.contains("video") || viewId.contains("player") ||
                viewId.contains("reel") || viewId.contains("short") ||
                className.contains("surfaceview") || className.contains("textureview")
            ) {
                hasVideoPlayer = true
            }
            if (viewId.contains("reel") || viewId.contains("clips")) {
                surfaceType = "reels"
            } else if (viewId.contains("short")) {
                surfaceType = "shorts"
            } else if (viewId.contains("explore") || viewId.contains("discover") || viewId.contains("search")) {
                surfaceType = "explore_recommendations"
            } else if (viewId.contains("story") || viewId.contains("spotlight")) {
                surfaceType = "stories_spotlight"
            }

            fun inspectSnippet(snippet: String) {
                if (snippet.length < 2) return
                val lower = snippet.lowercase(Locale.US)

                if (RECOMMENDATION_MARKERS.any { lower.contains(it) }) {
                    isSponsoredOrRecommended = true
                }
                if (lower.contains("reels") || lower.contains("shorts") || lower.contains("for you") || lower.contains("spotlight")) {
                    hasVideoPlayer = true
                    if (surfaceType == "feed") surfaceType = "video_recommendations"
                }

                // Extract hashtags (#example)
                HASHTAG_REGEX.findAll(snippet).forEach { match ->
                    if (hashtags.size < 16) hashtags.add(match.value.lowercase(Locale.US))
                }

                // Extract URLs / redirect links
                URL_REGEX.findAll(snippet).forEach { match ->
                    if (urls.size < 8) urls.add(match.value.trimEnd('.', ',', ')', ']'))
                }

                if (snippet.length in 3..260 && textSnippets.size < 20) {
                    textSnippets.add(snippet)
                }
            }

            if (rawText.isNotEmpty()) inspectSnippet(rawText)
            if (rawDesc.isNotEmpty() && rawDesc != rawText) inspectSnippet(rawDesc)

            val childCount = node.childCount.coerceAtMost(18)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                walk(child, depth + 1)
            }
        }

        walk(root, 0)

        if (packageName.contains("musically") || packageName.contains("tiktok")) {
            hasVideoPlayer = true
            if (surfaceType == "feed") surfaceType = "for_you_video"
        }

        val isLayoutInaccessible = textSnippets.isEmpty() && urls.isEmpty() && searchQuery.isEmpty()

        return ExtractedFeedCard(
            platformKey = platformKey,
            surfaceType = surfaceType,
            captionText = textSnippets.joinToString(" | ").take(650),
            hashtags = hashtags.toList(),
            urls = urls.toList(),
            isSponsoredOrRecommended = isSponsoredOrRecommended,
            hasVideoPlayer = hasVideoPlayer,
            searchQuery = searchQuery,
            isLayoutInaccessible = isLayoutInaccessible
        )
    }

    private val RECOMMENDATION_MARKERS = setOf(
        "sponsored",
        "suggested for you",
        "recommended for you",
        "because you watched",
        "for you",
        "promoted",
        "paid partnership",
        "people you may know",
        "reels and short videos",
        "watch next",
        "up next",
        "suggested post",
        "suggested reels",
        "trending now"
    )

    private val HASHTAG_REGEX = Regex("#[A-Za-z0-9_]{2,32}")
    private val URL_REGEX = Regex(
        "(?:https?://)?(?:[a-zA-Z0-9-]+\\.)+(?:com|net|org|io|co|ai|ee|ly|be|tv|xxx|adult|porn|sex|cam|live|to|me|gg|vip|xyz)(?:/[^\\s]*)?",
        RegexOption.IGNORE_CASE
    )
}
