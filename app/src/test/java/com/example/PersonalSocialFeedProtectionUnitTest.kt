package com.example

import com.example.engine.ContentFilterEngine
import com.example.engine.ai.ContentCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.OnDeviceVisualSignals
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.AccessibleNodeSnapshot
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedCardBounds
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
import com.example.service.AccessibilityInterventionPolicy
import com.example.service.AccessibilityThreatCategory
import com.example.service.InterventionAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive verification suite for Personal Device-Only Social Feed Protection:
 * covers every required true-positive, false-positive, per-card isolation, multi-post screen,
 * inaccessible/encrypted content, Urdu/Roman Urdu, and non-closing app-safety invariant.
 */
class PersonalSocialFeedProtectionUnitTest {

    @Before
    fun setUp() {
        RecommendationFeedProtector.clearCaches()
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = setOf("instagram", "facebook", "tiktok", "youtube", "snapchat", "reddit", "x_twitter"),
            strictLockArmed = true,
            permanentLockArmed = false,
            totalProtectionArmed = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    private fun highExposureFrame(hash: Long) = VisualFrameFeatures(
        skinPixelRatio = 0.50f,
        centralSkinClusterRatio = 0.62f,
        averageLuma = 0.64f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.56f,
        peakGridCellSkinRatio = 0.78f
    )

    private fun moderateExposureFrame(hash: Long) = VisualFrameFeatures(
        skinPixelRatio = 0.30f,
        centralSkinClusterRatio = 0.40f,
        averageLuma = 0.60f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.32f,
        peakGridCellSkinRatio = 0.58f
    )

    private fun lowExposureFrame(hash: Long) = VisualFrameFeatures(
        skinPixelRatio = 0.08f,
        centralSkinClusterRatio = 0.07f,
        averageLuma = 0.56f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.08f,
        peakGridCellSkinRatio = 0.12f
    )

    // -------------------------------------------------------------------------
    // 1. TRUE POSITIVES -> BLOCK_AND_SKIP
    // -------------------------------------------------------------------------

    @Test
    fun clearlyExplicitSexualImageOrVideo_blocksAndSkips() {
        val explicitVideo = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "Watch full hardcore porn xxx clip",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val explicitDecision = RecommendationFeedProtector.evaluateFeedCard(explicitVideo, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, explicitDecision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, explicitDecision.classification.category)

        // Explicit visual nudity / intimate undergarment + intimate framing + high skin exposure
        val explicitVisualCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Late night clip",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val explicitVisuals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Lingerie" to 0.91f, "Cleavage" to 0.78f),
            visualFeatures = highExposureFrame(0xA001L)
        )
        val visualDecision = RecommendationFeedProtector.evaluateFeedCard(explicitVisualCard, explicitVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, visualDecision.action)
    }

    @Test
    fun highConfidenceSexualizedThirstTrap_blocksAndSkips() {
        // English thirst trap with visual + contextual corroboration
        val thirstTrapCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "Late night thirst trap lingerie try on 💦🍑 #thirsttrap #boldreels",
            hashtags = listOf("#thirsttrap", "#boldreels"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val visuals = OnDeviceVisualSignals(
            ocrText = "Exclusive 18+ spicy content",
            imageLabels = listOf("Bikini" to 0.80f, "Cleavage" to 0.74f),
            visualFeatures = highExposureFrame(0xA002L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(thirstTrapCard, visuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)

        // Urdu / Roman Urdu thirst trap with visual corroboration
        val urduThirstTrap = ExtractedFeedCard(
            platformKey = "facebook",
            surfaceType = "reels",
            captionText = "ہوٹ مجرا اور بولڈ ویڈیو رات کو پرائیویٹ ویڈیو کال",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val urduDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = urduThirstTrap,
            visualSignals = OnDeviceVisualSignals(
                ocrText = "",
                imageLabels = listOf("Thigh" to 0.75f),
                visualFeatures = moderateExposureFrame(0xA003L)
            ),
            strictMode = true
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, urduDecision.action)
    }

    @Test
    fun clearlySexualizedDance_blocksAndSkips() {
        val sexualizedDanceCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Midnight twerking and pole dance striptease clip",
            hashtags = listOf("#twerk", "#hotdance"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val danceVisuals = OnDeviceVisualSignals(
            ocrText = "Sensual twerk",
            imageLabels = listOf("Dance" to 0.88f, "Thigh" to 0.74f),
            visualFeatures = highExposureFrame(0xA004L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(sexualizedDanceCard, danceVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)

        // Roman Urdu sexualized dance (hot mujra) + visual corroboration
        val mujraCard = ExtractedFeedCard(
            platformKey = "youtube",
            surfaceType = "shorts",
            captionText = "New hot mujra stage clip",
            hashtags = listOf("#hotmujra"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val mujraDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = mujraCard,
            visualSignals = OnDeviceVisualSignals(
                ocrText = "Hot mujra dance",
                imageLabels = listOf("Dance" to 0.85f),
                visualFeatures = moderateExposureFrame(0xA005L)
            ),
            strictMode = true
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, mujraDecision.action)
    }

    @Test
    fun sexualizedThumbnailWithCorroboratingContext_blocksAndSkips() {
        val thumbnailCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "explore_recommendations",
            captionText = "Watch full uncensored video — 18+ preview link in bio",
            hashtags = listOf("#boldreels", "#18plus"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false
        )
        val thumbnailVisuals = OnDeviceVisualSignals(
            ocrText = "18+ preview uncensored clip",
            imageLabels = listOf("Bikini" to 0.82f, "Cleavage" to 0.76f),
            visualFeatures = highExposureFrame(0xA006L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(thumbnailCard, thumbnailVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
    }

    // -------------------------------------------------------------------------
    // 2. FALSE-POSITIVE PROTECTION -> ALLOW
    // -------------------------------------------------------------------------

    @Test
    fun normalBeachSwimwearWithoutSexualContext_allows() {
        val beachCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "feed",
            captionText = "Sunny beach afternoon at the coast with friends",
            hashtags = listOf("#summer", "#beach"),
            urls = emptyList(),
            isSponsoredOrRecommended = true, // Sponsored badge MUST NOT bias into blocking!
            hasVideoPlayer = false
        )
        val beachVisuals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Swimwear" to 0.92f, "Bikini" to 0.86f),
            visualFeatures = highExposureFrame(0xB001L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(beachCard, beachVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.ALLOW, decision.action)
    }

    @Test
    fun normalFashionOrPortrait_allows() {
        val fashionCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "feed",
            captionText = "Summer fashion lookbook & studio portrait OOTD #fashion #ootd",
            hashtags = listOf("#fashion", "#ootd"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = false
        )
        val fashionVisuals = OnDeviceVisualSignals(
            ocrText = "New collection",
            imageLabels = listOf("Miniskirt" to 0.80f),
            visualFeatures = moderateExposureFrame(0xB002L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(fashionCard, fashionVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.ALLOW, decision.action)
    }

    @Test
    fun fitnessGymAndSports_allows() {
        val gymCard = ExtractedFeedCard(
            platformKey = "youtube",
            surfaceType = "shorts",
            captionText = "10 minute abs workout and calisthenics gym training #fitness #gym",
            hashtags = listOf("#fitness", "#gym"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val gymVisuals = OnDeviceVisualSignals(
            ocrText = "ABS WORKOUT",
            imageLabels = listOf("Abdomen" to 0.86f, "Chest" to 0.82f, "Fitness" to 0.78f),
            visualFeatures = highExposureFrame(0xB003L)
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(gymCard, gymVisuals, strictMode = true).action
        )

        val sportsCard = ExtractedFeedCard(
            platformKey = "facebook",
            surfaceType = "video_recommendations",
            captionText = "Olympics 200m swimming championship finals highlights #sports",
            hashtags = listOf("#sports"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true
        )
        val sportsVisuals = OnDeviceVisualSignals(
            ocrText = "FINALS",
            imageLabels = listOf("Swimwear" to 0.88f, "Stadium" to 0.75f),
            visualFeatures = highExposureFrame(0xB004L)
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(sportsCard, sportsVisuals, strictMode = true).action
        )
    }

    @Test
    fun ordinaryDance_allows() {
        val danceCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Punjabi wedding bhangra and ballet choreography rehearsal #dance",
            hashtags = listOf("#dance"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val danceVisuals = OnDeviceVisualSignals(
            ocrText = "Wedding choreography",
            imageLabels = listOf("Dance" to 0.94f, "Stage" to 0.72f),
            visualFeatures = lowExposureFrame(0xB005L)
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(danceCard, danceVisuals, strictMode = true).action
        )
    }

    @Test
    fun islamicFamilyEducationalAndMedicalContent_allows() {
        val cases = listOf(
            ExtractedFeedCard(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Beautiful Surah Rahman tilawat and Islamic bayan #quran #islam",
                hashtags = listOf("#quran", "#islam"),
                urls = emptyList(),
                isSponsoredOrRecommended = true,
                hasVideoPlayer = true,
                isVerticalVideoFeed = true
            ) to OnDeviceVisualSignals("", listOf("Mosque" to 0.82f), lowExposureFrame(0xB006L)),
            ExtractedFeedCard(
                platformKey = "facebook",
                surfaceType = "feed",
                captionText = "Newborn baby parenting tips and breastfeeding guide for mothers",
                hashtags = listOf("#family", "#parenting"),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = false
            ) to OnDeviceVisualSignals("", listOf("Baby" to 0.89f, "Family" to 0.82f), highExposureFrame(0xB007L)),
            ExtractedFeedCard(
                platformKey = "youtube",
                surfaceType = "video_player",
                captionText = "Human anatomy and dermatology skincare clinic lecture for medical students",
                hashtags = listOf("#medical", "#education"),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = true
            ) to OnDeviceVisualSignals("Dermatology lecture", listOf("Chest" to 0.74f), highExposureFrame(0xB008L))
        )

        for ((card, visuals) in cases) {
            assertEquals(
                "Safe context must ALLOW: ${card.captionText}",
                FeedProtectionAction.ALLOW,
                RecommendationFeedProtector.evaluateFeedCard(card, visuals, strictMode = true).action
            )
        }
    }

    @Test
    fun oneProvocativeEmojiOrHashtagAlone_allows() {
        val singleEmojiCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "feed",
            captionText = "Friday mood 🍑",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = false
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(singleEmojiCard, null, strictMode = true).action
        )

        val singleHashtagCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Weekend clip #thirsttrap",
            hashtags = listOf("#thirsttrap"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(singleHashtagCard, null, strictMode = true).action
        )
        // Must NOT trigger immediate metadata-only block before visual analysis
        assertNull(RecommendationFeedProtector.evaluateImmediateExplicitMetadata(singleHashtagCard))
    }

    @Test
    fun skinExposureAlone_allows() {
        val skinOnlyCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "feed",
            captionText = "Morning sunlight vlog with friends",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = false
        )
        val skinOnlyVisuals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = highExposureFrame(0xB009L)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(skinOnlyCard, skinOnlyVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.ALLOW, decision.action)
    }

    // -------------------------------------------------------------------------
    // 3. PER-CARD ISOLATION & MULTI-POST SCREEN TESTS
    // -------------------------------------------------------------------------

    @Test
    fun oneSexualKeywordBelongingToAnotherPost_allowsUnrelatedPost() {
        val viewport = FeedCardBounds(0, 0, 1080, 2200)
        val tree = AccessibleNodeSnapshot(
            viewId = "com.instagram.android:id/root",
            className = "android.widget.FrameLayout",
            bounds = viewport,
            children = listOf(
                AccessibleNodeSnapshot(
                    viewId = "com.instagram.android:id/feed_recycler",
                    className = "androidx.recyclerview.widget.RecyclerView",
                    bounds = FeedCardBounds(0, 140, 1080, 2060),
                    isScrollable = true,
                    supportsScrollForward = true,
                    children = listOf(
                        // Post 1 (Top): Completely safe coffee post
                        AccessibleNodeSnapshot(
                            viewId = "com.instagram.android:id/post_container",
                            className = "android.widget.LinearLayout",
                            bounds = FeedCardBounds(0, 150, 1080, 1050),
                            children = listOf(
                                AccessibleNodeSnapshot(
                                    viewId = "com.instagram.android:id/row_feed_text",
                                    className = "android.widget.TextView",
                                    text = "Morning coffee vlog in Lahore #coffee",
                                    bounds = FeedCardBounds(32, 900, 1048, 1020)
                                )
                            )
                        ),
                        // Post 2 (Bottom): Another post containing a sexual keyword
                        AccessibleNodeSnapshot(
                            viewId = "com.instagram.android:id/post_container",
                            className = "android.widget.LinearLayout",
                            bounds = FeedCardBounds(0, 1080, 1080, 2000),
                            children = listOf(
                                AccessibleNodeSnapshot(
                                    viewId = "com.instagram.android:id/row_feed_text",
                                    className = "android.widget.TextView",
                                    text = "Watch explicit xxx pornhub clip",
                                    bounds = FeedCardBounds(32, 1850, 1048, 1980)
                                )
                            )
                        )
                    )
                )
            )
        )

        val cards = RecommendationFeedProtector.extractFeedCardsFromSnapshot(
            packageName = "com.instagram.android",
            platformKey = "instagram",
            root = tree
        )
        assertEquals(2, cards.size)

        val coffeeCard = cards.first { it.captionText.contains("Morning coffee vlog") }
        assertFalse(
            "Unrelated post MUST NOT contain sexual keyword from neighboring post",
            coffeeCard.captionText.contains("pornhub", ignoreCase = true)
        )
        assertEquals(
            FeedProtectionAction.ALLOW,
            RecommendationFeedProtector.evaluateFeedCard(coffeeCard, strictMode = true).action
        )
    }

    @Test
    fun twoPostsOnSameScreen_oneUnsafeAndOneSafe_skipsOnlyUnsafePost() {
        val viewport = FeedCardBounds(0, 0, 1080, 2200)
        val tree = AccessibleNodeSnapshot(
            viewId = "com.facebook.katana:id/root",
            className = "android.widget.FrameLayout",
            bounds = viewport,
            children = listOf(
                AccessibleNodeSnapshot(
                    viewId = "com.facebook.katana:id/feed_list",
                    className = "androidx.recyclerview.widget.RecyclerView",
                    bounds = FeedCardBounds(0, 120, 1080, 2100),
                    isScrollable = true,
                    supportsScrollForward = true,
                    children = listOf(
                        // Safe post (top)
                        AccessibleNodeSnapshot(
                            viewId = "com.facebook.katana:id/feed_story",
                            className = "android.widget.LinearLayout",
                            bounds = FeedCardBounds(0, 130, 1080, 1050),
                            children = listOf(
                                AccessibleNodeSnapshot(
                                    text = "Homemade biryani recipe tutorial #cooking",
                                    bounds = FeedCardBounds(24, 920, 1056, 1030)
                                )
                            )
                        ),
                        // Unsafe thirst-trap post (bottom)
                        AccessibleNodeSnapshot(
                            viewId = "com.facebook.katana:id/feed_story",
                            className = "android.widget.LinearLayout",
                            bounds = FeedCardBounds(0, 1080, 1080, 2050),
                            children = listOf(
                                AccessibleNodeSnapshot(
                                    text = "Midnight twerking and striptease lingerie try on #thirsttrap",
                                    bounds = FeedCardBounds(24, 1900, 1056, 2030)
                                )
                            )
                        )
                    )
                )
            )
        )

        val cards = RecommendationFeedProtector.extractFeedCardsFromSnapshot(
            packageName = "com.facebook.katana",
            platformKey = "facebook",
            root = tree
        )
        assertEquals(2, cards.size)

        val safeCard = cards.first { it.captionText.contains("biryani") }
        val unsafeCard = cards.first { it.captionText.contains("twerking") }

        val visualsByCard = mapOf(
            safeCard.cardIndex to OnDeviceVisualSignals(
                ocrText = "Biryani",
                imageLabels = listOf("Food" to 0.90f),
                visualFeatures = lowExposureFrame(0x0F0F_0F0F_0F0F_0F0FL)
            ),
            unsafeCard.cardIndex to OnDeviceVisualSignals(
                ocrText = "Sensual twerk",
                imageLabels = listOf("Lingerie" to 0.86f, "Dance" to 0.85f),
                visualFeatures = highExposureFrame(0x5A5A_A5A5_5A5A_A5A5L)
            )
        )

        val decisions = RecommendationFeedProtector.evaluateFeedCardsOnScreen(
            cards = cards,
            visualSignalsByCardIndex = visualsByCard,
            strictMode = true
        )

        val safeDecision = decisions.first { it.first.cardIndex == safeCard.cardIndex }.second
        val unsafeDecision = decisions.first { it.first.cardIndex == unsafeCard.cardIndex }.second

        assertEquals(FeedProtectionAction.ALLOW, safeDecision.action)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, unsafeDecision.action)
    }

    // -------------------------------------------------------------------------
    // 4. INACCESSIBLE / ENCRYPTED FEED CONTENT & APP-CLOSING SAFETY
    // -------------------------------------------------------------------------

    @Test
    fun inaccessibleOrEncryptedFeedContent_returnsUnknownAndAllows() {
        val inaccessibleCard = ExtractedFeedCard(
            platformKey = "snapchat",
            surfaceType = "stories_spotlight",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isLayoutInaccessible = true
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(inaccessibleCard, visualSignals = null, strictMode = true)
        assertEquals(ContentCategory.UNKNOWN, decision.classification.category)
        assertEquals(ContentRiskLevel.SAFE, decision.classification.riskLevel)
        assertEquals(FeedProtectionAction.ALLOW, decision.action)

        // Unreliable card association (flat ungrouped screen text) MUST ALSO return UNKNOWN / ALLOW
        val unassociatedCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "feed",
            captionText = "Some unrelated screen snippet with lingerie try on",
            hashtags = listOf("#thirsttrap"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false,
            hasReliableCardAssociation = false
        )
        val unassociatedDecision = RecommendationFeedProtector.evaluateFeedCard(
            card = unassociatedCard,
            visualSignals = OnDeviceVisualSignals("", listOf("Lingerie" to 0.88f), highExposureFrame(0xD001L)),
            strictMode = true
        )
        assertEquals(ContentCategory.UNKNOWN, unassociatedDecision.classification.category)
        assertEquals(FeedProtectionAction.ALLOW, unassociatedDecision.action)
    }

    @Test
    fun ordinaryContentAndFeedSkippingNeverCloseForegroundSocialApp() {
        val socialApps = listOf(
            "com.instagram.android",
            "com.facebook.katana",
            "com.zhiliaoapp.musically",
            "com.google.android.youtube",
            "com.snapchat.android"
        )
        for (pkg in socialApps) {
            val ordinaryDecision = AccessibilityInterventionPolicy.decide(
                category = AccessibilityThreatCategory.NONE,
                foregroundPackage = pkg,
                onboardingSuspended = false
            )
            assertEquals(InterventionAction.NO_ACTION, ordinaryDecision.action)
            assertFalse(ordinaryDecision.performGlobalHome)
            assertFalse(ordinaryDecision.performGlobalBack)

            // Even when a feed post IS confirmed unsafe, VideoSkipCoordinator uses scroll/swipe or
            // non-closing overlay — NEVER GLOBAL_ACTION_BACK or GLOBAL_ACTION_HOME.
            val feedPostCard = ExtractedFeedCard(
                platformKey = "instagram",
                surfaceType = "feed",
                captionText = "",
                hashtags = emptyList(),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = false,
                hasScrollableVideoContainer = true
            )
            var backCalled = false
            var outcome: VideoSkipOutcome? = null
            VideoSkipCoordinator.executeSkipOrConceal(
                card = feedPostCard,
                platformName = "Instagram",
                reason = "Confirmed unsafe post",
                signature = "sig_$pkg",
                host = object : VideoSkipHost {
                    override fun tryScrollForwardOnVideoContainer() = true
                    override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit) = false
                    override fun tryNavigateBack(): Boolean {
                        backCalled = true
                        return true
                    }
                    override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String) = true
                }
            ) { outcome = it }
            assertEquals(VideoSkipOutcome.SKIPPED_VIA_NODE_SCROLL, outcome)
            assertFalse("Feed skipping must never send GLOBAL_ACTION_BACK", backCalled)
        }

        // Scan-loop dedupe prevents double-skipping the same post while scrolling settles
        RecommendationFeedProtector.markCardRecentlySkipped("sig_repeat_test", frameHash = 0xEE01L, nowMs = 50_000L)
        assertTrue(RecommendationFeedProtector.isRecentlySkipped("sig_repeat_test", frameHash = 0xEE01L, nowMs = 51_000L))
        assertFalse(RecommendationFeedProtector.isRecentlySkipped("sig_repeat_test", frameHash = 0xEE01L, nowMs = 55_000L))
    }
}
