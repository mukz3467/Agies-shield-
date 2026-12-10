package com.example.engine.social

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.AiClassificationResult
import com.example.engine.ai.ContentCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.ContentSignalCategory
import com.example.engine.ai.MultiFrameVisualAggregator
import com.example.engine.ai.MultiFrameVisualEvidence
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.ai.OnDeviceVisualSignals
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Action taken by [RecommendationFeedProtector] on a visible social media card or video.
 */
enum class FeedProtectionAction {
    /** Content is safe, unknown, or uncorroborated; do not interrupt the user. */
    ALLOW,

    /** Corroborated suggestive content in balanced mode; conceal via permitted overlay pending review. */
    HIDE_OR_BLUR_OVERLAY,

    /** High-confidence unsafe/sexual content or previously blocked item; skip automatically (or conceal if skip unavailable). */
    BLOCK_AND_SKIP
}

/**
 * Pure-JVM screen bounds representation for an individual feed card or viewport.
 */
data class FeedCardBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val isValid: Boolean get() = width > 0 && height > 0

    fun intersectionArea(other: FeedCardBounds): Long {
        if (!isValid || !other.isValid) return 0L
        val ix1 = maxOf(left, other.left)
        val iy1 = maxOf(top, other.top)
        val ix2 = minOf(right, other.right)
        val iy2 = minOf(bottom, other.bottom)
        val iw = (ix2 - ix1).coerceAtLeast(0)
        val ih = (iy2 - iy1).coerceAtLeast(0)
        return iw.toLong() * ih.toLong()
    }

    fun normalizedWithin(viewport: FeedCardBounds): NormalizedRegion? {
        if (!isValid || !viewport.isValid) return null
        val vw = viewport.width.toFloat()
        val vh = viewport.height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val l = ((left - viewport.left) / vw).coerceIn(0f, 1f)
        val t = ((top - viewport.top) / vh).coerceIn(0f, 1f)
        val r = ((right - viewport.left) / vw).coerceIn(0f, 1f)
        val b = ((bottom - viewport.top) / vh).coerceIn(0f, 1f)
        if (r - l < 0.15f || b - t < 0.12f) return null
        return NormalizedRegion(l, t, r, b)
    }

    companion object {
        val EMPTY = FeedCardBounds(0, 0, 0, 0)
    }
}

/**
 * Normalized [0f..1f] crop region within the captured screen bitmap corresponding to one feed item.
 */
data class NormalizedRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val widthFraction: Float get() = (right - left).coerceIn(0f, 1f)
    val heightFraction: Float get() = (bottom - top).coerceIn(0f, 1f)

    fun isNearlyFullScreen(): Boolean = widthFraction >= 0.88f && heightFraction >= 0.80f
}

/**
 * Pure-JVM lightweight snapshot of an Accessibility node subtree so individual feed card
 * isolation can be run both on live Android AccessibilityNodeInfo trees and in JVM unit tests.
 */
data class AccessibleNodeSnapshot(
    val viewId: String = "",
    val className: String = "",
    val text: String = "",
    val contentDescription: String = "",
    val bounds: FeedCardBounds = FeedCardBounds.EMPTY,
    val isScrollable: Boolean = false,
    val supportsScrollForward: Boolean = false,
    val isEditable: Boolean = false,
    val isVisibleToUser: Boolean = true,
    val children: List<AccessibleNodeSnapshot> = emptyList()
)

/**
 * Visible metadata extracted for ONE individual social media feed card, post, or video.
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
    val isLayoutInaccessible: Boolean = false,
    val isVerticalVideoFeed: Boolean = false,
    val hasScrollableVideoContainer: Boolean = false,
    val cardBounds: FeedCardBounds = FeedCardBounds.EMPTY,
    val viewportBounds: FeedCardBounds = FeedCardBounds.EMPTY,
    val hasReliableCardAssociation: Boolean = true,
    val cardIndex: Int = 0,
    val mediaViewportBounds: FeedCardBounds = FeedCardBounds.EMPTY
) {
    fun isVideoSurface(): Boolean {
        return hasVideoPlayer ||
            isVerticalVideoFeed ||
            surfaceType.lowercase(Locale.US) in VIDEO_SURFACES
    }

    fun isSupportedSocialFeedSurface(): Boolean {
        return isVideoSurface() ||
            surfaceType.lowercase(Locale.US) in SUPPORTED_FEED_SURFACES
    }

    fun normalizedVisualRegion(): NormalizedRegion? {
        return cardBounds.normalizedWithin(viewportBounds)
    }

    /**
     * Returns the tightest valid visual crop region for this card:
     * 1) The explicit video/photo media viewport inside the card when isolated,
     * 2) The isolated card bounds when smaller than full screen,
     * 3) A safe central media viewport crop (`top=10%..bottom=82%`) on full-screen social feeds
     *    so status bars, top app headers, and bottom nav bars do not dilute NSFW CNN inference.
     */
    fun preferredVisualRegion(): NormalizedRegion? {
        val mediaRegion = mediaViewportBounds.normalizedWithin(viewportBounds)
        if (mediaRegion != null && !mediaRegion.isNearlyFullScreen()) {
            return mediaRegion
        }
        val cardRegion = cardBounds.normalizedWithin(viewportBounds)
        if (cardRegion != null && !cardRegion.isNearlyFullScreen()) {
            return cardRegion
        }
        return if (isSupportedSocialFeedSurface()) {
            DEFAULT_MEDIA_VIEWPORT_REGION
        } else {
            cardRegion
        }
    }

    companion object {
        val DEFAULT_MEDIA_VIEWPORT_REGION = NormalizedRegion(0.0f, 0.10f, 1.0f, 0.82f)
        val VIDEO_SURFACES = setOf(
            "reels",
            "shorts",
            "for_you_video",
            "video_recommendations",
            "video_player",
            "stories_spotlight"
        )

        val VERTICAL_VIDEO_FEED_SURFACES = setOf(
            "reels",
            "shorts",
            "for_you_video",
            "stories_spotlight"
        )

        val SUPPORTED_FEED_SURFACES = setOf(
            "feed",
            "explore_recommendations",
            "video_recommendations",
            "reels",
            "shorts",
            "for_you_video",
            "video_player",
            "stories_spotlight"
        )
    }
}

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
 * Personal Device-Only Social Feed Protection module.
 *
 * Responsibilities:
 * - Isolates individual feed cards using Accessibility container hierarchy, node bounds,
 *   and resource IDs so captions, hashtags, URLs, OCR, and visual crops belong strictly
 *   to their own post/video and NEVER bleed across neighboring posts.
 * - Combines only per-item metadata with per-item on-device ML Kit OCR, image labels,
 *   and visual frame features through [OnDeviceContentClassifier].
 * - Maintains bounded local LRU caches of blocked signatures, visual frame hashes, and
 *   short-lived skip-dedupe timestamps so scanning loops never repeatedly skip the same post.
 * - Zero external network calls or data uploads; never claims to alter third-party algorithms
 *   or provide account-level isolation inside a shared social app.
 */
object RecommendationFeedProtector {

    private const val MAX_BLOCKED_SIGNATURES = 200
    private const val MAX_BLOCKED_FRAME_HASHES = 120
    private const val MAX_DISMISSED_SIGNATURES = 40
    private const val MAX_RECENT_SKIPPED = 40
    private const val DISMISSED_TTL_MS = 60_000L
    private const val RECENT_SKIP_DEDUPE_MS = 2_500L
    private const val REPEAT_FRAME_HAMMING_THRESHOLD = 4
    private const val MAX_CARDS_PER_SCREEN = 3

    private val lock = Any()
    private val instagramCardsInspected = AtomicLong(0L)
    private val facebookCardsInspected = AtomicLong(0L)

    fun getInstagramCardsInspected(): Long = instagramCardsInspected.get()

    fun getFacebookCardsInspected(): Long = facebookCardsInspected.get()

    private val blockedSignatureCache = object : LinkedHashMap<String, String>(
        MAX_BLOCKED_SIGNATURES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MAX_BLOCKED_SIGNATURES
        }
    }

    private val blockedFrameHashCache = object : LinkedHashMap<Long, String>(
        MAX_BLOCKED_FRAME_HASHES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean {
            return size > MAX_BLOCKED_FRAME_HASHES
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

    private val recentlySkippedSignatureTimestamps = object : LinkedHashMap<String, Long>(
        MAX_RECENT_SKIPPED,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_RECENT_SKIPPED
        }
    }

    private val recentlySkippedFrameHashTimestamps = object : LinkedHashMap<Long, Long>(
        MAX_RECENT_SKIPPED,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean {
            return size > MAX_RECENT_SKIPPED
        }
    }

    /**
     * Pre-vision fast check: returns a [FeedProtectionDecision] ONLY for unmistakable
     * explicit adult URLs, explicit pornography captions/queries, explicit sexualized ad copy,
     * or a cached repeat-blocked signature.
     *
     * Weak text-only or suggestive metadata returns `null` so local OCR and visual analysis
     * execute first before any skip/conceal decision is made.
     */
    fun evaluateImmediateExplicitMetadata(
        card: ExtractedFeedCard,
        nowMs: Long = System.currentTimeMillis()
    ): FeedProtectionDecision? {
        val combinedTextLower = buildCombinedTextLower(card, visualSignals = null)
        val candidateSignature = OnDeviceContentClassifier.buildContentSignature(
            platformKey = card.platformKey,
            textLower = combinedTextLower,
            urls = card.urls,
            frameHash = 0L
        )

        val hasEnoughIdentity = combinedTextLower.length >= 6 || card.urls.isNotEmpty()
        if (hasEnoughIdentity) {
            val cachedReason = synchronized(lock) { blockedSignatureCache[candidateSignature] }
            if (cachedReason != null) {
                val repeatResult = AiClassificationResult(
                    category = ContentCategory.ADULT_OR_SEXUAL,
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
        }

        val explicitResult = OnDeviceContentClassifier.classifyImmediateExplicitMetadataOnly(
            AiClassificationInput(
                platformKey = card.platformKey,
                surfaceType = card.surfaceType,
                searchQuery = card.searchQuery,
                captionText = card.captionText,
                hashtags = card.hashtags,
                ocrText = "",
                imageLabels = emptyList(),
                visualFeatures = null,
                urls = card.urls,
                isSponsoredOrRecommended = card.isSponsoredOrRecommended,
                isContentInaccessible = card.isLayoutInaccessible,
                strictMode = true,
                isVideoSurface = card.isVideoSurface(),
                hasReliableCardAssociation = card.hasReliableCardAssociation
            )
        ) ?: return null

        synchronized(lock) {
            blockedSignatureCache[explicitResult.contentSignature] =
                explicitResult.primaryCategory.displayName
        }
        return FeedProtectionDecision(
            action = FeedProtectionAction.BLOCK_AND_SKIP,
            classification = explicitResult,
            wasPreviouslyBlocked = false,
            platformKey = card.platformKey,
            surfaceType = card.surfaceType
        )
    }

    /**
     * Evaluates multiple isolated feed cards visible on the same screen independently, binding
     * each card ONLY to its own [OnDeviceVisualSignals] entry (keyed by [ExtractedFeedCard.cardIndex]).
     * Never mixes signals from one post into another post.
     */
    fun evaluateFeedCardsOnScreen(
        cards: List<ExtractedFeedCard>,
        visualSignalsByCardIndex: Map<Int, OnDeviceVisualSignals> = emptyMap(),
        strictMode: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): List<Pair<ExtractedFeedCard, FeedProtectionDecision>> {
        if (cards.isEmpty()) return emptyList()
        return cards.map { card ->
            val cardVisuals = visualSignalsByCardIndex[card.cardIndex]
            card to evaluateFeedCard(
                card = card,
                visualSignals = cardVisuals,
                strictMode = strictMode,
                nowMs = nowMs
            )
        }
    }

    /**
     * Evaluates ONE individual social media card/video using ONLY its own metadata and
     * visual signals through [OnDeviceContentClassifier], plus repeat-exposure memory.
     */
    fun evaluateFeedCard(
        card: ExtractedFeedCard,
        visualSignals: OnDeviceVisualSignals? = null,
        strictMode: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        multiFrameEvidenceOverride: MultiFrameVisualEvidence? = null
    ): FeedProtectionDecision {
        when (card.platformKey.lowercase(Locale.US)) {
            "instagram" -> instagramCardsInspected.incrementAndGet()
            "facebook" -> facebookCardsInspected.incrementAndGet()
        }

        val combinedTextLower = buildCombinedTextLower(card, visualSignals)
        val frameHash = visualSignals?.visualFeatures?.frameHash ?: 0L
        val candidateSignature = OnDeviceContentClassifier.buildContentSignature(
            platformKey = card.platformKey,
            textLower = combinedTextLower,
            urls = card.urls,
            frameHash = frameHash
        )

        // 1. Prevent repeated exposure via content signature OR visual perceptual frame hash
        val cachedReason = synchronized(lock) {
            blockedSignatureCache[candidateSignature] ?: findMatchingBlockedFrameHashLocked(frameHash)
        }
        val hasEnoughIdentity = combinedTextLower.length >= 6 || card.urls.isNotEmpty() || frameHash != 0L
        if (cachedReason != null && hasEnoughIdentity) {
            val repeatResult = AiClassificationResult(
                category = ContentCategory.ADULT_OR_SEXUAL,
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

        // Aggregate distinct frames + pose/motion across moving video streams (Instagram Reels,
        // Facebook Reels/Watch, TikTok, YouTube Shorts, Spotlight) when offline NSFW CNN produced scores.
        val resolvedMultiFrame = multiFrameEvidenceOverride ?: if (
            visualSignals?.nsfwScores != null &&
            (card.isVideoSurface() || card.isSupportedSocialFeedSurface())
        ) {
            MultiFrameVisualAggregator.recordFrame(
                platformKey = card.platformKey,
                surfaceType = card.surfaceType,
                frameHash = frameHash,
                scores = visualSignals.nsfwScores,
                nowMs = nowMs,
                poseFraming = visualSignals.poseFraming
            )
        } else {
            null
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
                nsfwScores = visualSignals?.nsfwScores,
                poseFraming = visualSignals?.poseFraming,
                multiFrameEvidence = resolvedMultiFrame,
                urls = card.urls,
                isSponsoredOrRecommended = card.isSponsoredOrRecommended,
                isContentInaccessible = card.isLayoutInaccessible && visualSignals == null,
                strictMode = strictMode,
                isVideoSurface = card.isVideoSurface(),
                hasReliableCardAssociation = card.hasReliableCardAssociation
            )
        )

        val action = when (classification.riskLevel) {
            ContentRiskLevel.UNSAFE -> {
                synchronized(lock) {
                    blockedSignatureCache[classification.contentSignature] =
                        classification.primaryCategory.displayName
                    if (isReliablePerceptualHash(frameHash)) {
                        blockedFrameHashCache[frameHash] = classification.primaryCategory.displayName
                    }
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
     * Prevents scanning loops from triggering repeated skips on the exact same post while
     * the feed scroll/swipe animation is still settling.
     */
    fun isRecentlySkipped(
        signature: String,
        frameHash: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(lock) {
        if (signature.isNotBlank()) {
            val ts = recentlySkippedSignatureTimestamps[signature]
            if (ts != null && nowMs - ts < RECENT_SKIP_DEDUPE_MS) return true
        }
        if (frameHash != 0L) {
            for ((hash, ts) in recentlySkippedFrameHashTimestamps) {
                if (nowMs - ts < RECENT_SKIP_DEDUPE_MS &&
                    OnDeviceVisionAnalyzer.hammingDistance64(frameHash, hash) <= REPEAT_FRAME_HAMMING_THRESHOLD
                ) {
                    return true
                }
            }
        }
        false
    }

    fun markCardRecentlySkipped(
        signature: String,
        frameHash: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        if (signature.isNotBlank()) {
            recentlySkippedSignatureTimestamps[signature] = nowMs
        }
        if (frameHash != 0L) {
            recentlySkippedFrameHashTimestamps[frameHash] = nowMs
        }
    }

    private fun buildCombinedTextLower(
        card: ExtractedFeedCard,
        visualSignals: OnDeviceVisualSignals?
    ): String {
        return buildString {
            if (card.searchQuery.isNotBlank()) append(card.searchQuery).append(' ')
            if (card.captionText.isNotBlank()) append(card.captionText).append(' ')
            if (card.hashtags.isNotEmpty()) append(card.hashtags.joinToString(" ")).append(' ')
            if (!visualSignals?.ocrText.isNullOrBlank()) append(visualSignals.ocrText)
        }.trim().lowercase(Locale.US)
    }

    private fun isReliablePerceptualHash(frameHash: Long): Boolean {
        if (frameHash == 0L) return false
        val bits = java.lang.Long.bitCount(frameHash)
        return bits in 6..58
    }

    private fun findMatchingBlockedFrameHashLocked(frameHash: Long): String? {
        if (!isReliablePerceptualHash(frameHash)) return null
        blockedFrameHashCache[frameHash]?.let { return it }
        for ((storedHash, reason) in blockedFrameHashCache) {
            if (OnDeviceVisionAnalyzer.hammingDistance64(frameHash, storedHash) <= REPEAT_FRAME_HAMMING_THRESHOLD) {
                return reason
            }
        }
        return null
    }

    fun markSuspiciousDismissed(signature: String, nowMs: Long = System.currentTimeMillis()) {
        if (signature.isBlank()) return
        synchronized(lock) {
            if (!blockedSignatureCache.containsKey(signature)) {
                dismissedSuspiciousCache[signature] = nowMs + DISMISSED_TTL_MS
            }
        }
    }

    fun rememberBlockedSignature(
        signature: String,
        reasonLabel: String,
        frameHash: Long = 0L
    ) {
        if (signature.isBlank() && frameHash == 0L) return
        synchronized(lock) {
            if (signature.isNotBlank()) {
                dismissedSuspiciousCache.remove(signature)
                blockedSignatureCache[signature] = reasonLabel
            }
            if (frameHash != 0L) {
                blockedFrameHashCache[frameHash] = reasonLabel
            }
        }
    }

    fun getBlockedSignatureCount(): Int = synchronized(lock) { blockedSignatureCache.size }

    fun getBlockedFrameHashCount(): Int = synchronized(lock) { blockedFrameHashCache.size }

    fun clearCaches() {
        synchronized(lock) {
            blockedSignatureCache.clear()
            blockedFrameHashCache.clear()
            dismissedSuspiciousCache.clear()
            recentlySkippedSignatureTimestamps.clear()
            recentlySkippedFrameHashTimestamps.clear()
        }
        MultiFrameVisualAggregator.resetStream()
        instagramCardsInspected.set(0L)
        facebookCardsInspected.set(0L)
    }

    /**
     * Extracts ALL visible individual feed cards from a live Android [AccessibilityNodeInfo] tree,
     * strictly isolating each card's own captions, hashtags, URLs, video player flags, and screen
     * bounds so neighboring posts NEVER contaminate one another.
     */
    fun extractFeedCardsFromTree(
        packageName: String,
        platformKey: String,
        root: AccessibilityNodeInfo
    ): List<ExtractedFeedCard> {
        val snapshot = captureTreeSnapshot(root)
        return extractFeedCardsFromSnapshot(
            packageName = packageName,
            platformKey = platformKey,
            root = snapshot
        )
    }

    /**
     * Backward-compatible entry point returning ONLY the single most prominent isolated feed card
     * on screen (never concatenating text across multiple unrelated posts).
     */
    fun extractFeedCardFromTree(
        packageName: String,
        platformKey: String,
        root: AccessibilityNodeInfo
    ): ExtractedFeedCard {
        val cards = extractFeedCardsFromTree(packageName, platformKey, root)
        return cards.firstOrNull() ?: ExtractedFeedCard(
            platformKey = platformKey,
            surfaceType = "feed",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false,
            isLayoutInaccessible = true,
            hasReliableCardAssociation = false
        )
    }

    /**
     * Pure-JVM per-card isolation engine operating on [AccessibleNodeSnapshot].
     *
     * Rules:
     * 1) Excludes global navigation bars, toolbars, tab bars, and horizontal story trays.
     * 2) On full-screen vertical video feeds (Reels, Shorts, TikTok, Spotlight), isolates ONLY
     *    the active foreground page inside the pager so off-screen/neighboring items never leak.
     * 3) On multi-post scrolling feeds, locates individual card containers via explicit card
     *    resource IDs or direct children of a scrollable RecyclerView/ListView/ViewPager, and
     *    extracts each card strictly within its own subtree and bounds.
     * 4) If neither an individual card container nor a single-item full-screen video surface can
     *    be reliably identified, returns a single card marked `hasReliableCardAssociation = false`
     *    so unrelated screen text is never merged to trigger a block.
     */
    fun extractFeedCardsFromSnapshot(
        packageName: String,
        platformKey: String,
        root: AccessibleNodeSnapshot
    ): List<ExtractedFeedCard> {
        val viewport = root.bounds.takeIf { it.isValid } ?: inferBoundsFromTree(root)
        val surfaceHint = detectGlobalSurfaceHint(packageName, platformKey, root)

        // Step 1: Locate explicit card container nodes OR direct visible item children of a feed list/pager
        val candidateContainers = findIndividualCardContainers(
            root = root,
            viewport = viewport,
            isVerticalVideoSurface = surfaceHint.isVerticalVideoFeed
        )

        if (candidateContainers.isNotEmpty()) {
            val extracted = candidateContainers.mapIndexedNotNull { idx, container ->
                extractSingleCardFromContainer(
                    container = container,
                    packageName = packageName,
                    platformKey = platformKey,
                    surfaceHint = surfaceHint,
                    viewport = viewport,
                    cardIndex = idx,
                    hasReliableAssociation = true
                )
            }
            if (extracted.isNotEmpty()) {
                return extracted
                    .sortedByDescending { card ->
                        if (viewport.isValid && card.cardBounds.isValid) {
                            card.cardBounds.intersectionArea(viewport)
                        } else {
                            card.cardBounds.area
                        }
                    }
                    .take(MAX_CARDS_PER_SCREEN)
                    .mapIndexed { newIdx, card -> card.copy(cardIndex = newIdx) }
            }
        }

        // Step 2: Single-item full-screen vertical video surfaces (TikTok/Reels/Shorts/Spotlight)
        // where the platform renders a single flat overlay hierarchy for the active video
        if (surfaceHint.isVerticalVideoFeed || surfaceHint.surfaceType == "video_player") {
            val singleVideoCard = extractSingleCardFromContainer(
                container = root,
                packageName = packageName,
                platformKey = platformKey,
                surfaceHint = surfaceHint,
                viewport = viewport,
                cardIndex = 0,
                hasReliableAssociation = true
            )
            if (singleVideoCard != null) {
                return listOf(singleVideoCard)
            }
        }

        // Step 3: Reliable per-card association is NOT possible (ambiguous flat layout or inaccessible tree).
        // Do NOT merge unrelated screen text into a blocking decision.
        return listOf(
            ExtractedFeedCard(
                platformKey = platformKey,
                surfaceType = surfaceHint.surfaceType,
                captionText = "",
                hashtags = emptyList(),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = surfaceHint.hasVideoPlayer,
                isLayoutInaccessible = true,
                isVerticalVideoFeed = surfaceHint.isVerticalVideoFeed,
                hasScrollableVideoContainer = surfaceHint.hasScrollableFeedContainer,
                cardBounds = FeedCardBounds.EMPTY,
                viewportBounds = viewport,
                hasReliableCardAssociation = false,
                cardIndex = 0
            )
        )
    }

    private data class GlobalSurfaceHint(
        val surfaceType: String,
        val hasVideoPlayer: Boolean,
        val isVerticalVideoFeed: Boolean,
        val hasScrollableFeedContainer: Boolean
    )

    private fun detectGlobalSurfaceHint(
        packageName: String,
        platformKey: String,
        root: AccessibleNodeSnapshot
    ): GlobalSurfaceHint {
        var surfaceType = "feed"
        var hasVideoPlayer = false
        var isVerticalVideoFeed = false
        var hasScrollableContainer = false

        fun scan(node: AccessibleNodeSnapshot, depth: Int) {
            if (depth > 14) return
            val viewId = node.viewId.lowercase(Locale.US)
            val className = node.className.lowercase(Locale.US)

            if (!hasScrollableContainer && node.isScrollable && node.supportsScrollForward) {
                if (className.contains("viewpager") ||
                    className.contains("recyclerview") ||
                    className.contains("listview") ||
                    viewId.contains("clips") ||
                    viewId.contains("reel") ||
                    viewId.contains("short") ||
                    viewId.contains("video") ||
                    viewId.contains("feed") ||
                    viewId.contains("pager") ||
                    viewId.contains("litho") ||
                    viewId.contains("explore")
                ) {
                    hasScrollableContainer = true
                }
            }

            if (className.contains("surfaceview") ||
                className.contains("textureview") ||
                className.contains("videoview") ||
                className.contains("exoplayer")
            ) {
                hasVideoPlayer = true
            }

            val isInstagramStory = (packageName == "com.instagram.android" || packageName == "com.instagram.lite") &&
                (viewId.contains("reel_viewer") || viewId.contains("story_viewer"))

            when {
                !isInstagramStory && (viewId.contains("clips_viewer") || viewId.contains("clips_video") ||
                    viewId.contains("clips_tab") || viewId.contains("fb_reels") ||
                    viewId.contains("reels_player") || viewId.contains("reels_viewer")) -> {
                    surfaceType = "reels"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
                viewId.contains("reel_watch") || viewId.contains("shorts_player") ||
                    (platformKey == "youtube" && viewId.contains("short")) -> {
                    surfaceType = "shorts"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
                viewId.contains("spotlight") -> {
                    surfaceType = "stories_spotlight"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
                viewId.contains("watch_player") || viewId.contains("player_view") ||
                    viewId.contains("video_player") || viewId.contains("watch_feed") ||
                    viewId.contains("video_feed") || viewId.contains("video_root") -> {
                    if (surfaceType == "feed") surfaceType = "video_recommendations"
                    hasVideoPlayer = true
                }
                viewId.contains("explore") || viewId.contains("discover") ||
                    viewId.contains("search_result") || viewId.contains("grid_card") -> {
                    if (surfaceType == "feed") surfaceType = "explore_recommendations"
                }
            }

            for (child in node.children) {
                scan(child, depth + 1)
            }
        }

        scan(root, 0)

        if (packageName.contains("musically") || packageName.contains("tiktok")) {
            hasVideoPlayer = true
            isVerticalVideoFeed = true
            if (surfaceType == "feed") surfaceType = "for_you_video"
        }

        if (surfaceType in ExtractedFeedCard.VERTICAL_VIDEO_FEED_SURFACES) {
            isVerticalVideoFeed = true
        }

        return GlobalSurfaceHint(
            surfaceType = surfaceType,
            hasVideoPlayer = hasVideoPlayer,
            isVerticalVideoFeed = isVerticalVideoFeed,
            hasScrollableFeedContainer = hasScrollableContainer
        )
    }

    /**
     * Locates individual feed item containers inside the Accessibility hierarchy.
     * Prefers explicit card containers or direct children of a scrollable feed container,
     * strictly excluding global navigation/toolbar/story-tray chrome.
     */
    private fun findIndividualCardContainers(
        root: AccessibleNodeSnapshot,
        viewport: FeedCardBounds,
        isVerticalVideoSurface: Boolean
    ): List<AccessibleNodeSnapshot> {
        val explicitCards = mutableListOf<AccessibleNodeSnapshot>()
        val feedLists = mutableListOf<AccessibleNodeSnapshot>()

        fun traverse(node: AccessibleNodeSnapshot, depth: Int) {
            if (depth > 15 || !node.isVisibleToUser) return
            val viewId = node.viewId.lowercase(Locale.US)
            val className = node.className.lowercase(Locale.US)

            if (isGlobalChromeNode(viewId)) return

            if (isExplicitCardContainer(viewId) && hasMeaningfulSubtreeContent(node)) {
                explicitCards.add(node)
                return // Do not descend into child nodes of an already-isolated card
            }

            val isFeedListContainer =
                (node.isScrollable || className.contains("recyclerview") ||
                    className.contains("viewpager") || className.contains("listview")) &&
                    !isHorizontalTray(viewId, node.bounds, viewport)

            if (isFeedListContainer && node.children.isNotEmpty()) {
                feedLists.add(node)
            }

            for (child in node.children) {
                traverse(child, depth + 1)
            }
        }

        traverse(root, 0)

        if (explicitCards.isNotEmpty()) {
            val visibleCards = explicitCards.filter { isSufficientlyVisibleInViewport(it.bounds, viewport) }
            val result = if (visibleCards.isNotEmpty()) visibleCards else explicitCards
            return if (isVerticalVideoSurface) {
                listOfNotNull(result.maxByOrNull { cardVisibilityScore(it.bounds, viewport) })
            } else {
                result
            }
        }

        // Otherwise inspect direct item children of the most prominent scrollable feed list/pager
        val primaryList = feedLists.maxByOrNull { list ->
            val boundsScore = if (list.bounds.isValid) list.bounds.area else 0L
            boundsScore + (list.children.size.toLong() * 10_000L)
        } ?: return emptyList()

        val itemChildren = primaryList.children.filter { child ->
            child.isVisibleToUser &&
                !isGlobalChromeNode(child.viewId.lowercase(Locale.US)) &&
                !isHorizontalTray(child.viewId.lowercase(Locale.US), child.bounds, viewport) &&
                hasMeaningfulSubtreeContent(child) &&
                isSufficientlyVisibleInViewport(child.bounds, viewport)
        }

        if (itemChildren.isEmpty()) return emptyList()

        return if (isVerticalVideoSurface) {
            // On vertical video pagers (Reels/Shorts/TikTok), pick ONLY the active foreground page
            listOfNotNull(itemChildren.maxByOrNull { cardVisibilityScore(it.bounds, viewport) })
        } else {
            itemChildren
        }
    }

    private fun extractSingleCardFromContainer(
        container: AccessibleNodeSnapshot,
        packageName: String,
        platformKey: String,
        surfaceHint: GlobalSurfaceHint,
        viewport: FeedCardBounds,
        cardIndex: Int,
        hasReliableAssociation: Boolean
    ): ExtractedFeedCard? {
        val textSnippets = LinkedHashSet<String>()
        val hashtags = LinkedHashSet<String>()
        val urls = LinkedHashSet<String>()
        var searchQuery = ""
        var isSponsoredOrRecommended = false
        var hasVideoPlayer = surfaceHint.hasVideoPlayer
        var isVerticalVideoFeed = surfaceHint.isVerticalVideoFeed
        var surfaceType = surfaceHint.surfaceType
        var bestMediaBounds = FeedCardBounds.EMPTY
        var visited = 0

        fun walkCard(node: AccessibleNodeSnapshot, depth: Int) {
            if (depth > 14 || visited > 110 || !node.isVisibleToUser) return
            visited++

            val viewId = node.viewId.lowercase(Locale.US)
            if (depth > 0 && isGlobalChromeNode(viewId)) return

            val className = node.className.lowercase(Locale.US)
            val rawText = node.text.trim()
            val rawDesc = node.contentDescription.trim()

            if (searchQuery.isEmpty() && rawText.length in 2..120 &&
                (node.isEditable || viewId.contains("search") || viewId.contains("query"))
            ) {
                searchQuery = rawText
            }

            val isMediaOrVideoNode = viewId.contains("video") || viewId.contains("player") ||
                viewId.contains("clips_viewer") || viewId.contains("clips_video") ||
                viewId.contains("reel_watch") || viewId.contains("fb_reels") ||
                viewId.contains("short") || viewId.contains("av_media") ||
                viewId.contains("media_group") || viewId.contains("zoomable_view") ||
                viewId.contains("media_container") || viewId.contains("photo_view") ||
                className.contains("surfaceview") || className.contains("textureview") ||
                className.contains("videoview") || className.contains("exoplayer")

            if (isMediaOrVideoNode) {
                if (viewId.contains("video") || viewId.contains("player") ||
                    viewId.contains("clips") || viewId.contains("reel") ||
                    viewId.contains("short") || className.contains("surfaceview") ||
                    className.contains("textureview") || className.contains("videoview") ||
                    className.contains("exoplayer")
                ) {
                    hasVideoPlayer = true
                }
                if (node.bounds.isValid && node.bounds.area > bestMediaBounds.area) {
                    val viewportArea = viewport.area.coerceAtLeast(1L)
                    if (!viewport.isValid || node.bounds.area >= viewportArea / 8L) {
                        bestMediaBounds = node.bounds
                    }
                }
            } else if (className.contains("imageview") && node.bounds.isValid && node.bounds.area > bestMediaBounds.area) {
                val viewportArea = viewport.area.coerceAtLeast(1L)
                if (viewport.isValid && node.bounds.area >= viewportArea / 6L) {
                    bestMediaBounds = node.bounds
                }
            }

            val isInstagramStory = (packageName == "com.instagram.android" || packageName == "com.instagram.lite") &&
                (viewId.contains("reel_viewer") || viewId.contains("story_viewer"))

            when {
                !isInstagramStory && (viewId.contains("clips_viewer") || viewId.contains("clips_video") ||
                    viewId.contains("fb_reels") || viewId.contains("reels_player") || viewId.contains("reels_viewer")) -> {
                    surfaceType = "reels"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
                viewId.contains("reel_watch") || viewId.contains("shorts_player") -> {
                    surfaceType = "shorts"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
                viewId.contains("spotlight") -> {
                    surfaceType = "stories_spotlight"
                    hasVideoPlayer = true
                    isVerticalVideoFeed = true
                }
            }

            fun inspectSnippet(snippet: String) {
                if (snippet.length < 2) return
                val lower = snippet.lowercase(Locale.US)

                if (RECOMMENDATION_MARKERS.any { lower.contains(it) }) {
                    isSponsoredOrRecommended = true
                }

                HASHTAG_REGEX.findAll(snippet).forEach { match ->
                    if (hashtags.size < 16) hashtags.add(match.value.lowercase(Locale.US))
                }

                URL_REGEX.findAll(snippet).forEach { match ->
                    if (urls.size < 8) urls.add(match.value.trimEnd('.', ',', ')', ']'))
                }

                // Skip generic UI chrome action labels like "Like", "Comment", "Share", "More"
                if (snippet.length in 3..260 &&
                    lower !in IGNORED_UI_ACTION_LABELS &&
                    textSnippets.size < 14
                ) {
                    textSnippets.add(snippet)
                }
            }

            if (rawText.isNotEmpty()) inspectSnippet(rawText)
            if (rawDesc.isNotEmpty() && rawDesc != rawText) inspectSnippet(rawDesc)

            for (child in node.children) {
                walkCard(child, depth + 1)
            }
        }

        walkCard(container, 0)

        val isLayoutInaccessible = textSnippets.isEmpty() && urls.isEmpty() && searchQuery.isEmpty()
        if (isLayoutInaccessible && !hasVideoPlayer && !bestMediaBounds.isValid) return null

        val cardBounds = container.bounds.takeIf { it.isValid } ?: inferBoundsFromTree(container)

        return ExtractedFeedCard(
            platformKey = platformKey,
            surfaceType = surfaceType,
            captionText = textSnippets.joinToString(" | ").take(520),
            hashtags = hashtags.toList(),
            urls = urls.toList(),
            isSponsoredOrRecommended = isSponsoredOrRecommended,
            hasVideoPlayer = hasVideoPlayer,
            searchQuery = searchQuery,
            isLayoutInaccessible = isLayoutInaccessible,
            isVerticalVideoFeed = isVerticalVideoFeed,
            hasScrollableVideoContainer = surfaceHint.hasScrollableFeedContainer,
            cardBounds = cardBounds,
            viewportBounds = viewport,
            hasReliableCardAssociation = hasReliableAssociation,
            cardIndex = cardIndex,
            mediaViewportBounds = bestMediaBounds
        )
    }

    private fun captureTreeSnapshot(root: AccessibilityNodeInfo): AccessibleNodeSnapshot {
        var visited = 0
        val tempRect = Rect()

        fun build(node: AccessibilityNodeInfo, depth: Int): AccessibleNodeSnapshot {
            visited++
            runCatching { node.getBoundsInScreen(tempRect) }
            val bounds = FeedCardBounds(tempRect.left, tempRect.top, tempRect.right, tempRect.bottom)
            val supportsForward = runCatching {
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            }.getOrDefault(false)

            val childrenList = if (depth < 18 && visited < 240) {
                val count = node.childCount.coerceAtMost(24)
                val list = ArrayList<AccessibleNodeSnapshot>(count)
                for (i in 0 until count) {
                    if (visited >= 240) break
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    list.add(build(child, depth + 1))
                }
                list
            } else {
                emptyList()
            }

            return AccessibleNodeSnapshot(
                viewId = node.viewIdResourceName.orEmpty(),
                className = node.className?.toString().orEmpty(),
                text = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
                bounds = bounds,
                isScrollable = node.isScrollable,
                supportsScrollForward = supportsForward,
                isEditable = node.isEditable,
                isVisibleToUser = runCatching { node.isVisibleToUser }.getOrDefault(true),
                children = childrenList
            )
        }

        return build(root, 0)
    }

    private fun isGlobalChromeNode(viewIdLower: String): Boolean {
        if (viewIdLower.isEmpty()) return false
        return CHROME_VIEW_ID_TOKENS.any { viewIdLower.contains(it) }
    }

    private fun isExplicitCardContainer(viewIdLower: String): Boolean {
        if (viewIdLower.isEmpty()) return false
        return EXPLICIT_CARD_VIEW_ID_TOKENS.any { viewIdLower.contains(it) }
    }

    private fun isHorizontalTray(
        viewIdLower: String,
        bounds: FeedCardBounds,
        viewport: FeedCardBounds
    ): Boolean {
        if (viewIdLower.contains("tray") || viewIdLower.contains("stories_bar") || viewIdLower.contains("story_ring")) {
            return true
        }
        if (bounds.isValid && viewport.isValid && viewport.height > 0) {
            val heightRatio = bounds.height.toFloat() / viewport.height.toFloat()
            if (heightRatio < 0.14f && bounds.top < viewport.top + (viewport.height * 0.25f)) {
                return true
            }
        }
        return false
    }

    private fun isSufficientlyVisibleInViewport(
        bounds: FeedCardBounds,
        viewport: FeedCardBounds
    ): Boolean {
        if (!bounds.isValid || !viewport.isValid) return true
        val visibleArea = bounds.intersectionArea(viewport)
        if (visibleArea <= 0L) return false
        val cardArea = bounds.area.coerceAtLeast(1L)
        val visibleFraction = visibleArea.toFloat() / cardArea.toFloat()
        return visibleFraction >= 0.20f || visibleArea >= (viewport.area / 6L)
    }

    private fun cardVisibilityScore(bounds: FeedCardBounds, viewport: FeedCardBounds): Long {
        return if (bounds.isValid && viewport.isValid) {
            bounds.intersectionArea(viewport)
        } else {
            bounds.area
        }
    }

    private fun hasMeaningfulSubtreeContent(node: AccessibleNodeSnapshot, depth: Int = 0): Boolean {
        if (depth > 10) return false
        val t = node.text.trim()
        val d = node.contentDescription.trim()
        if (t.length >= 3 && t.lowercase(Locale.US) !in IGNORED_UI_ACTION_LABELS) return true
        if (d.length >= 3 && d.lowercase(Locale.US) !in IGNORED_UI_ACTION_LABELS) return true
        val viewId = node.viewId.lowercase(Locale.US)
        val className = node.className.lowercase(Locale.US)
        if (viewId.contains("video") || viewId.contains("media") || viewId.contains("player") ||
            viewId.contains("image") || viewId.contains("clips") || viewId.contains("reel") ||
            className.contains("surfaceview") || className.contains("textureview") ||
            className.contains("videoview") || className.contains("exoplayer")
        ) {
            return true
        }
        return node.children.any { hasMeaningfulSubtreeContent(it, depth + 1) }
    }

    private fun inferBoundsFromTree(node: AccessibleNodeSnapshot): FeedCardBounds {
        var minL = Int.MAX_VALUE
        var minT = Int.MAX_VALUE
        var maxR = Int.MIN_VALUE
        var maxB = Int.MIN_VALUE

        fun walk(n: AccessibleNodeSnapshot, depth: Int) {
            if (depth > 8) return
            if (n.bounds.isValid) {
                if (n.bounds.left < minL) minL = n.bounds.left
                if (n.bounds.top < minT) minT = n.bounds.top
                if (n.bounds.right > maxR) maxR = n.bounds.right
                if (n.bounds.bottom > maxB) maxB = n.bounds.bottom
            }
            n.children.forEach { walk(it, depth + 1) }
        }

        walk(node, 0)
        return if (minL < maxR && minT < maxB) {
            FeedCardBounds(minL, minT, maxR, maxB)
        } else {
            FeedCardBounds.EMPTY
        }
    }

    private val CHROME_VIEW_ID_TOKENS = setOf(
        "tab_bar", "bottom_nav", "bottom_bar", "navigation_bar", "nav_bar",
        "action_bar", "toolbar", "status_bar", "header_bar", "top_bar",
        "tray_recycler", "stories_tray", "reel_tray"
    )

    private val EXPLICIT_CARD_VIEW_ID_TOKENS = setOf(
        "post_container", "feed_card", "feed_unit", "feed_story", "feed_item",
        "card_container", "row_feed_container", "row_feed", "media_group",
        "zoomable_view_container", "clips_video_container", "clips_viewer",
        "fb_reels", "reel_item", "shorts_item", "video_card", "video_container",
        "watch_feed_item", "explore_card", "grid_card", "post_card",
        "story_card", "tweet_container", "cell_container", "media_container"
    )

    private val IGNORED_UI_ACTION_LABELS = setOf(
        "like", "comment", "share", "save", "send", "more", "more options",
        "follow", "following", "home", "search", "profile", "back", "close",
        "notifications", "messages", "inbox", "create", "add", "menu"
    )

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
