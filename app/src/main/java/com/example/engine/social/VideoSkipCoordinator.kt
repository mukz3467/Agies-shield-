package com.example.engine.social

import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Verified outcome of an automatic skip or fallback concealment attempt on a detected
 * sexual or strongly sexually suggestive video.
 */
enum class VideoSkipOutcome {
    /** Skipped to the next video via Accessibility ACTION_SCROLL_FORWARD on a scrollable video feed node. */
    SKIPPED_VIA_NODE_SCROLL,

    /** Skipped via Accessibility GestureDescription upward swipe confirmed in GestureResultCallback.onCompleted. */
    SKIPPED_VIA_GESTURE,

    /** Exited non-feed / detail / profile video safely via Accessibility GLOBAL_ACTION_BACK. */
    EXITED_VIA_BACK,

    /** Skipping was unavailable or failed/cancelled; video was automatically concealed via overlay fallback. */
    CONCEALED_VIA_OVERLAY_FALLBACK,

    /** Both skip and overlay concealment fallback failed (reported honestly without false success). */
    FAILED
}

/**
 * Host abstraction over [android.accessibilityservice.AccessibilityService] and
 * [FeedShieldOverlayController] so automatic skip and fallback recovery logic can be
 * thoroughly unit-tested on the JVM without mocking final Android framework calls.
 */
interface VideoSkipHost {
    /** Attempts Accessibility ACTION_SCROLL_FORWARD on a scrollable video feed container node. */
    fun tryScrollForwardOnVideoContainer(): Boolean

    /**
     * Dispatches an upward swipe gesture and delivers the verified Android
     * GestureResultCallback outcome (`true` on `onCompleted`, `false` on `onCancelled`).
     * Returns `false` synchronously if gesture dispatch itself could not be started.
     */
    fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean

    /** Attempts Accessibility GLOBAL_ACTION_BACK to exit a detail/profile/non-vertical video player. */
    fun tryNavigateBack(): Boolean

    /**
     * Automatically conceals the currently visible video behind a permitted Accessibility overlay
     * when skipping is unavailable, unsupported, or cancelled.
     */
    fun showConcealmentOverlayFallback(
        platformName: String,
        reason: String,
        signature: String
    ): Boolean
}

/**
 * Deterministic, verified coordinator for automatically skipping or concealing detected sexual videos.
 *
 * Strategy:
 * 1) On vertical swipe feeds (Instagram Reels, YouTube Shorts, Facebook Reels, TikTok, Spotlight):
 *    a) Prefer Accessibility node `ACTION_SCROLL_FORWARD` on the scrollable video feed container
 *       when available (reliable across aspect ratios without injecting synthetic touch coordinates).
 *    b) Fall back to a verified upward swipe gesture (`GestureResultCallback` confirms completion).
 *    c) If gesture dispatch is unavailable or cancelled, automatically fall back to concealing the
 *       video using the permitted Accessibility overlay so inappropriate content is never left visible.
 * 2) On non-vertical video players / detail screens / profile posts (e.g., regular YouTube video,
 *    Facebook Watch detail, Instagram post/profile video, Reddit/X detail):
 *    a) Exit safely via `GLOBAL_ACTION_BACK`.
 *    b) If Back fails, fall back automatically to overlay concealment.
 */
object VideoSkipCoordinator {

    fun executeSkipOrConceal(
        card: ExtractedFeedCard,
        platformName: String,
        reason: String,
        signature: String,
        host: VideoSkipHost,
        onOutcome: (VideoSkipOutcome) -> Unit
    ) {
        val isVerticalSwipeFeed = card.isVerticalVideoFeed ||
            card.surfaceType.lowercase(Locale.US) in ExtractedFeedCard.VERTICAL_VIDEO_FEED_SURFACES

        if (isVerticalSwipeFeed) {
            // Step 1: Prefer supported Accessibility node scroll forward
            if (host.tryScrollForwardOnVideoContainer()) {
                onOutcome(VideoSkipOutcome.SKIPPED_VIA_NODE_SCROLL)
                return
            }

            // Step 2: Verified Accessibility swipe-up gesture
            var callbackInvoked = false
            val dispatched = host.dispatchVerifiedSwipeUpGesture { completed ->
                if (callbackInvoked) return@dispatchVerifiedSwipeUpGesture
                callbackInvoked = true
                if (completed) {
                    onOutcome(VideoSkipOutcome.SKIPPED_VIA_GESTURE)
                } else {
                    val concealed = host.showConcealmentOverlayFallback(
                        platformName = platformName,
                        reason = reason,
                        signature = signature
                    )
                    onOutcome(
                        if (concealed) VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK
                        else VideoSkipOutcome.FAILED
                    )
                }
            }

            if (!dispatched && !callbackInvoked) {
                callbackInvoked = true
                val concealed = host.showConcealmentOverlayFallback(
                    platformName = platformName,
                    reason = reason,
                    signature = signature
                )
                onOutcome(
                    if (concealed) VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK
                    else VideoSkipOutcome.FAILED
                )
            }
            return
        }

        // Non-vertical video player / detail view / profile video: exit cleanly via Back
        if (host.tryNavigateBack()) {
            onOutcome(VideoSkipOutcome.EXITED_VIA_BACK)
            return
        }

        val concealed = host.showConcealmentOverlayFallback(
            platformName = platformName,
            reason = reason,
            signature = signature
        )
        onOutcome(
            if (concealed) VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK
            else VideoSkipOutcome.FAILED
        )
    }

    /**
     * Finds the best scrollable vertical video feed container node (ViewPager / ViewPager2 /
     * RecyclerView supporting ACTION_SCROLL_FORWARD) within a bounded Accessibility traversal.
     */
    fun findScrollableVideoContainer(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var fallbackScrollable: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty() && visited < 80) {
            val (node, depth) = queue.removeFirst()
            visited++

            if (node.isScrollable) {
                val supportsForward = node.actionList.any {
                    it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                }
                if (supportsForward) {
                    val viewId = node.viewIdResourceName?.lowercase(Locale.US).orEmpty()
                    val className = node.className?.toString()?.lowercase(Locale.US).orEmpty()
                    val isVideoPager = viewId.contains("clips") ||
                        viewId.contains("reel") ||
                        viewId.contains("short") ||
                        viewId.contains("video") ||
                        viewId.contains("spotlight") ||
                        className.contains("viewpager")
                    if (isVideoPager) {
                        return node
                    }
                    if (fallbackScrollable == null && className.contains("recyclerview")) {
                        fallbackScrollable = node
                    }
                }
            }

            if (depth < 10) {
                val count = node.childCount.coerceAtMost(18)
                for (i in 0 until count) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return fallbackScrollable
    }
}
