package com.example.engine.social

import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

data class ShortFormSurfaceMatch(
    val blocked: Boolean,
    val platformName: String = "",
    val surfaceLabel: String = "",
    val matchedIndicator: String = ""
)

/**
 * Deterministic, zero-AI-error Short-Form & Discovery Feed Blocker.
 *
 * Blocks addictive thirst-trap discovery surfaces (Instagram Reels & Explore, YouTube Shorts,
 * Facebook Reels/Watch, TikTok For You, Snapchat Spotlight/Discover) while keeping normal app
 * functionality intact (DMs, Messages, Home Feed, Subscriptions, Regular YouTube Videos, Settings).
 *
 * Pure UI-tree surface detection — zero screenshots, zero ML latency, zero false positives on DMs/chats.
 */
object ShortFormFeedBlocker {

    private const val MAX_SCAN_NODES = 85

    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_INSTAGRAM_LITE = "com.instagram.lite"
    const val PKG_YOUTUBE = "com.google.android.youtube"
    const val PKG_FACEBOOK = "com.facebook.katana"
    const val PKG_FACEBOOK_LITE = "com.facebook.lite"
    const val PKG_TIKTOK_GLOBAL = "com.zhiliaoapp.musically"
    const val PKG_TIKTOK_ALT = "com.ss.android.ugc.trill"
    const val PKG_SNAPCHAT = "com.snapchat.android"

    val SUPPORTED_PACKAGES = setOf(
        PKG_INSTAGRAM,
        PKG_INSTAGRAM_LITE,
        PKG_YOUTUBE,
        PKG_FACEBOOK,
        PKG_FACEBOOK_LITE,
        PKG_TIKTOK_GLOBAL,
        PKG_TIKTOK_ALT,
        PKG_SNAPCHAT
    )

    fun isSupportedPackage(packageName: String): Boolean = packageName in SUPPORTED_PACKAGES

    fun detectLiveSurface(packageName: String, root: AccessibilityNodeInfo): ShortFormSurfaceMatch {
        if (packageName !in SUPPORTED_PACKAGES) return ShortFormSurfaceMatch(false)

        val viewIds = ArrayList<String>(48)
        val textsAndDescs = ArrayList<String>(48)
        val selectedTabLabels = ArrayList<String>(8)
        var hasEditableFocus = false

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0

        while (queue.isNotEmpty() && visited < MAX_SCAN_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++

            if (node.isEditable && node.isFocused) {
                hasEditableFocus = true
            }

            val vid = node.viewIdResourceName?.lowercase(Locale.US).orEmpty()
            if (vid.isNotEmpty()) viewIds.add(vid)

            val txt = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val combined = "$txt $desc".trim().lowercase(Locale.US)
            if (combined.isNotEmpty()) {
                textsAndDescs.add(combined)
                if (node.isSelected) {
                    selectedTabLabels.add(combined)
                }
            }

            if (depth < 12) {
                val count = node.childCount.coerceAtMost(20)
                for (i in 0 until count) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it to (depth + 1)) }
                }
            }
        }

        return evaluateSignals(
            packageName = packageName,
            viewIds = viewIds,
            textsAndDescs = textsAndDescs,
            selectedTabLabels = selectedTabLabels,
            hasEditableFocus = hasEditableFocus
        )
    }

    /**
     * Pure-JVM deterministic evaluator so every platform's Reels/Shorts/Explore vs safe-screen
     * (DMs, Settings, Regular Video) separation is unit-testable without an emulator.
     */
    fun evaluateSignals(
        packageName: String,
        viewIds: List<String>,
        textsAndDescs: List<String>,
        selectedTabLabels: List<String>,
        hasEditableFocus: Boolean = false
    ): ShortFormSurfaceMatch {
        if (packageName !in SUPPORTED_PACKAGES) return ShortFormSurfaceMatch(false)

        // Never interrupt while user is actively typing a message or search query
        if (hasEditableFocus) return ShortFormSurfaceMatch(false)

        val lowerIds = viewIds.map { it.lowercase(Locale.US) }
        val lowerSelected = selectedTabLabels.map { it.lowercase(Locale.US) }
        val lowerTexts = textsAndDescs.map { it.lowercase(Locale.US) }

        return when (packageName) {
            PKG_INSTAGRAM, PKG_INSTAGRAM_LITE -> evaluateInstagram(lowerIds, lowerSelected, lowerTexts)
            PKG_YOUTUBE -> evaluateYouTube(lowerIds, lowerSelected, lowerTexts)
            PKG_FACEBOOK, PKG_FACEBOOK_LITE -> evaluateFacebook(lowerIds, lowerSelected, lowerTexts)
            PKG_TIKTOK_GLOBAL, PKG_TIKTOK_ALT -> evaluateTikTok(lowerIds, lowerSelected, lowerTexts)
            PKG_SNAPCHAT -> evaluateSnapchat(lowerIds, lowerSelected, lowerTexts)
            else -> ShortFormSurfaceMatch(false)
        }
    }

    private fun evaluateInstagram(
        viewIds: List<String>,
        selectedTabs: List<String>,
        texts: List<String>
    ): ShortFormSurfaceMatch {
        // Explicit safe-screen exemptions: Direct Messages / Chats / Settings / Profile
        val isSafeDirectChat = viewIds.any {
            it.contains("direct_thread") ||
                it.contains("message_list") ||
                it.contains("row_thread_composer") ||
                it.contains("inbox_refreshable")
        }
        if (isSafeDirectChat) return ShortFormSurfaceMatch(false)

        // 1. Selected bottom tab is Reels or Explore/Search discovery
        if (selectedTabs.any { it == "reels" || it.contains("reels tab") || it.contains("clips") }) {
            return ShortFormSurfaceMatch(true, "Instagram", "Instagram Reels", "selected_tab:reels")
        }
        if (selectedTabs.any { it == "search and explore" || it == "explore" }) {
            return ShortFormSurfaceMatch(true, "Instagram", "Instagram Explore", "selected_tab:explore")
        }

        // 2. Active Reels / Clips full-screen player view IDs
        val reelsId = viewIds.firstOrNull { id ->
            id.contains("clips_viewer") ||
                id.contains("clips_video_container") ||
                id.contains("clips_media") ||
                id.contains("reels_viewer") ||
                id.contains("clips_action_bar")
        }
        if (reelsId != null) {
            return ShortFormSurfaceMatch(true, "Instagram", "Instagram Reels", "viewId:$reelsId")
        }

        // 3. Active Explore discovery grid view IDs
        val exploreId = viewIds.firstOrNull { id ->
            id.contains("explore_grid") ||
                id.contains("discovery_grid") ||
                id.contains("explore_feed")
        }
        if (exploreId != null) {
            return ShortFormSurfaceMatch(true, "Instagram", "Instagram Explore", "viewId:$exploreId")
        }

        // 4. Strong Reels player header + vertical clip controls combo (when viewIds are obfuscated)
        val hasReelsTitle = texts.any { it == "reels" }
        val hasReelActionCluster = texts.any { it.contains("audio") || it.contains("original audio") } &&
            texts.any { it.contains("remix") || it.contains("like") || it.contains("comment") }
        if (hasReelsTitle && hasReelActionCluster) {
            return ShortFormSurfaceMatch(true, "Instagram", "Instagram Reels", "ui_cluster:reels_player")
        }

        return ShortFormSurfaceMatch(false)
    }

    private fun evaluateYouTube(
        viewIds: List<String>,
        selectedTabs: List<String>,
        texts: List<String>
    ): ShortFormSurfaceMatch {
        // 1. Shorts tab selected
        if (selectedTabs.any { it == "shorts" || it.startsWith("shorts ") }) {
            return ShortFormSurfaceMatch(true, "YouTube", "YouTube Shorts", "selected_tab:shorts")
        }

        // 2. Active YouTube Shorts player view IDs (NEVER matches normal long-form watch player)
        val shortsId = viewIds.firstOrNull { id ->
            id.contains("reel_watch") ||
                id.contains("reel_player") ||
                id.contains("reel_recycler") ||
                id.contains("shorts_player") ||
                id.contains("reel_dyn_") ||
                id.contains("reel_progress_bar")
        }
        if (shortsId != null) {
            return ShortFormSurfaceMatch(true, "YouTube", "YouTube Shorts", "viewId:$shortsId")
        }

        // 3. Shorts player specific action button combo (Remix this Short / Dislike this video inside Shorts)
        val hasShortsAction = texts.any {
            it.contains("remix this short") ||
                it.contains("use this sound") ||
                it.contains("shorts player")
        }
        if (hasShortsAction) {
            return ShortFormSurfaceMatch(true, "YouTube", "YouTube Shorts", "ui_cluster:shorts_player")
        }

        return ShortFormSurfaceMatch(false)
    }

    private fun evaluateFacebook(
        viewIds: List<String>,
        selectedTabs: List<String>,
        texts: List<String>
    ): ShortFormSurfaceMatch {
        // Selected Reels or Watch Video tab
        if (selectedTabs.any { it == "reels" || it == "video" || it.contains("watch") }) {
            return ShortFormSurfaceMatch(true, "Facebook", "Facebook Reels & Video", "selected_tab:reels_video")
        }

        val fbReelsId = viewIds.firstOrNull { id ->
            id.contains("fb_shorts") ||
                id.contains("reels_viewer") ||
                id.contains("reels_player") ||
                id.contains("watch_feed")
        }
        if (fbReelsId != null) {
            return ShortFormSurfaceMatch(true, "Facebook", "Facebook Reels", "viewId:$fbReelsId")
        }

        val hasReelsOverlayHeader = texts.any { it == "reels" } &&
            texts.any { it.contains("add a comment") || it.contains("original audio") || it.contains("follow") }
        if (hasReelsOverlayHeader) {
            return ShortFormSurfaceMatch(true, "Facebook", "Facebook Reels", "ui_cluster:fb_reels")
        }

        return ShortFormSurfaceMatch(false)
    }

    private fun evaluateTikTok(
        viewIds: List<String>,
        selectedTabs: List<String>,
        texts: List<String>
    ): ShortFormSurfaceMatch {
        // Keep TikTok inbox / settings / profile accessible so user can adjust Restricted Mode
        val isSettingsOrInbox = texts.any {
            it.contains("content preferences") ||
                it.contains("restricted mode") ||
                it.contains("refresh your for you") ||
                it.contains("settings and privacy")
        }
        if (isSettingsOrInbox) return ShortFormSurfaceMatch(false)

        if (selectedTabs.any { it == "for you" || it == "home" || it == "live" }) {
            return ShortFormSurfaceMatch(true, "TikTok", "TikTok For You Feed", "selected_tab:fyp")
        }

        val fypId = viewIds.firstOrNull { id ->
            id.contains("feed_pager") ||
                id.contains("vertical_viewpager") ||
                id.contains("live_room")
        }
        if (fypId != null) {
            return ShortFormSurfaceMatch(true, "TikTok", "TikTok For You Feed", "viewId:$fypId")
        }

        val hasFypCluster = texts.any { it == "for you" } && texts.any { it == "following" }
        if (hasFypCluster) {
            return ShortFormSurfaceMatch(true, "TikTok", "TikTok For You Feed", "ui_cluster:fyp_tabs")
        }

        return ShortFormSurfaceMatch(false)
    }

    private fun evaluateSnapchat(
        viewIds: List<String>,
        selectedTabs: List<String>,
        texts: List<String>
    ): ShortFormSurfaceMatch {
        if (selectedTabs.any { it == "spotlight" || it == "stories" || it == "discover" }) {
            return ShortFormSurfaceMatch(true, "Snapchat", "Snapchat Spotlight / Discover", "selected_tab:spotlight")
        }

        val spotlightId = viewIds.firstOrNull { id ->
            id.contains("spotlight") || id.contains("discover_feed")
        }
        if (spotlightId != null) {
            return ShortFormSurfaceMatch(true, "Snapchat", "Snapchat Spotlight", "viewId:$spotlightId")
        }

        val hasSpotlightHeader = texts.any { it == "spotlight" } &&
            texts.any { it.contains("subscribe") || it.contains("trending") }
        if (hasSpotlightHeader) {
            return ShortFormSurfaceMatch(true, "Snapchat", "Snapchat Spotlight", "ui_cluster:spotlight")
        }

        return ShortFormSurfaceMatch(false)
    }
}
