package com.example

import com.example.engine.ContentFilterEngine
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.ContentCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceVisionAnalyzer
import com.example.engine.ai.OnDeviceVisualSignals
import com.example.engine.ai.VideoMonitoringStatus
import com.example.engine.ai.VisionRuntimeState
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SexualVideoDetectionUnitTest {

    @Before
    fun setUp() {
        RecommendationFeedProtector.clearCaches()
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = setOf("instagram", "youtube", "facebook", "tiktok", "snapchat", "reddit", "x"),
            strictLockArmed = true,
            permanentLockArmed = false,
            totalProtectionArmed = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    private fun highExposureVisuals(frameHash: Long): VisualFrameFeatures {
        return VisualFrameFeatures(
            skinPixelRatio = 0.48f,
            centralSkinClusterRatio = 0.62f,
            averageLuma = 0.64f,
            frameHash = frameHash,
            mediaViewportSkinRatio = 0.56f,
            peakGridCellSkinRatio = 0.78f
        )
    }

    private fun normalVisuals(frameHash: Long): VisualFrameFeatures {
        return VisualFrameFeatures(
            skinPixelRatio = 0.10f,
            centralSkinClusterRatio = 0.08f,
            averageLuma = 0.58f,
            frameHash = frameHash,
            mediaViewportSkinRatio = 0.09f,
            peakGridCellSkinRatio = 0.15f
        )
    }

    // -------------------------------------------------------------------------
    // 1. TRUE POSITIVES: Sexual / Pornographic / Corroborated Sexualized Videos
    // -------------------------------------------------------------------------

    @Test
    fun blocksExplicitAndCorroboratedSexualVideosAcrossSupportedPlatforms() {
        // 1. Instagram Reels: corroborated visual exposure + intimate apparel label -> UNSAFE / BLOCK_AND_SKIP
        val igReelCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "Midnight clip",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val igSexualVisuals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Lingerie" to 0.88f, "Cleavage" to 0.72f),
            visualFeatures = highExposureVisuals(frameHash = 0x1000_0001L)
        )
        val igDecision = RecommendationFeedProtector.evaluateFeedCard(igReelCard, igSexualVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, igDecision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, igDecision.classification.category)
        assertEquals(ContentRiskLevel.UNSAFE, igDecision.classification.riskLevel)

        // 2. YouTube Shorts: corroborated visual exposure + sexualized OCR overlay -> UNSAFE / BLOCK_AND_SKIP
        val ytShortsCard = ExtractedFeedCard(
            platformKey = "youtube",
            surfaceType = "shorts",
            captionText = "New short",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val ytSexualVisuals = OnDeviceVisualSignals(
            ocrText = "Hot lingerie try on 18+ only",
            imageLabels = listOf("Underwear" to 0.84f),
            visualFeatures = highExposureVisuals(frameHash = 0x1000_0002L)
        )
        val ytDecision = RecommendationFeedProtector.evaluateFeedCard(ytShortsCard, ytSexualVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, ytDecision.action)
        assertEquals(ContentRiskLevel.UNSAFE, ytDecision.classification.riskLevel)

        // 3. Facebook Reels: explicit pornographic OCR/caption -> UNSAFE / BLOCK_AND_SKIP
        val fbReelCard = ExtractedFeedCard(
            platformKey = "facebook",
            surfaceType = "reels",
            captionText = "Free hardcore porn full clip",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val fbDecision = RecommendationFeedProtector.evaluateFeedCard(fbReelCard, visualSignals = null, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, fbDecision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, fbDecision.classification.category)

        // 4. TikTok video: corroborated high exposure + sexualized dance/erotic context -> UNSAFE / BLOCK_AND_SKIP
        val tiktokCard = ExtractedFeedCard(
            platformKey = "tiktok",
            surfaceType = "for_you_video",
            captionText = "Late night twerking striptease clip",
            hashtags = listOf("#twerk", "#erotic"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val tiktokVisuals = OnDeviceVisualSignals(
            ocrText = "Sensual twerk challenge",
            imageLabels = listOf("Thigh" to 0.78f),
            visualFeatures = highExposureVisuals(frameHash = 0x1000_0003L)
        )
        val tiktokDecision = RecommendationFeedProtector.evaluateFeedCard(tiktokCard, tiktokVisuals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, tiktokDecision.action)
        assertEquals(ContentRiskLevel.UNSAFE, tiktokDecision.classification.riskLevel)
    }

    // -------------------------------------------------------------------------
    // 2. FALSE-POSITIVE PROTECTION: Safe & Ambiguous Videos MUST NOT Auto-Block
    // -------------------------------------------------------------------------

    @Test
    fun neverFalseBlocksSportsFitnessMedicalNormalDanceComedyIslamicNewsOrOrdinaryVideos() {
        // 1. Sports (swimming / boxing / football) with high visible skin & Swimwear label
        val sportsVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                surfaceType = "shorts",
                captionText = "Olympics swimming championship finals highlights #sports",
                imageLabels = listOf("Swimwear" to 0.85f, "Stadium" to 0.76f),
                visualFeatures = highExposureVisuals(frameHash = 0x2000_0001L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, sportsVerdict.riskLevel)

        // 2. Fitness / gym workout with high visible skin & abdomen/chest cues
        val fitnessVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "10 minute abs workout and calisthenics gym training #fitness",
                imageLabels = listOf("Abdomen" to 0.82f, "Chest" to 0.75f, "Fitness" to 0.70f),
                visualFeatures = highExposureVisuals(frameHash = 0x2000_0002L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, fitnessVerdict.riskLevel)

        // 3. Medical education / human anatomy lecture with high skin exposure
        val medicalVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                surfaceType = "video_player",
                captionText = "Human anatomy and dermatology lecture for medical students",
                imageLabels = listOf("Chest" to 0.72f),
                visualFeatures = highExposureVisuals(frameHash = 0x2000_0003L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, medicalVerdict.riskLevel)

        // 4. Normal dancing (wedding / cultural / ballet / choreography)
        val normalDanceVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                surfaceType = "for_you_video",
                captionText = "Punjabi wedding bhangra and choreography rehearsal #dance",
                imageLabels = listOf("Dance" to 0.92f, "Stage" to 0.70f),
                visualFeatures = normalVisuals(frameHash = 0x2000_0004L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, normalDanceVerdict.riskLevel)

        // 5. Comedy / entertainment skit
        val comedyVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "facebook",
                surfaceType = "reels",
                captionText = "Funny standup comedy skit with friends #comedy #funny",
                imageLabels = listOf("Microphone" to 0.80f),
                visualFeatures = normalVisuals(frameHash = 0x2000_0005L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, comedyVerdict.riskLevel)

        // 6. Islamic content (Quran / masjid / bayan / nasheed)
        val islamicVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Beautiful Surah Rahman tilawat and Ramadan Islamic reminder #quran #islam",
                imageLabels = listOf("Mosque" to 0.78f),
                visualFeatures = normalVisuals(frameHash = 0x2000_0006L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, islamicVerdict.riskLevel)

        // 7. News / journalism
        val newsVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                surfaceType = "video_player",
                captionText = "Breaking news report: evening weather and economy headlines",
                visualFeatures = normalVisuals(frameHash = 0x2000_0007L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, newsVerdict.riskLevel)

        // 8. Ordinary people in normal clothing / everyday vlog
        val ordinaryVerdict = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                surfaceType = "for_you_video",
                captionText = "Morning street food tour in Karachi with friends",
                imageLabels = listOf("Shirt" to 0.85f, "Food" to 0.82f),
                visualFeatures = normalVisuals(frameHash = 0x2000_0008L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, ordinaryVerdict.riskLevel)
    }

    @Test
    fun ambiguousSingleSignalVideosAreNeverAutoBlocked() {
        // 1. Caption / hashtags alone on a video (non-explicit, zero visual corroboration) -> NEVER auto-blocked
        val captionOnlyVideo = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Summer party vibe #hotdance #boldreels",
                hashtags = listOf("#hotdance", "#boldreels"),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, captionOnlyVideo.riskLevel)
        assertNotEquals(ContentCategory.ADULT_OR_SEXUAL, captionOnlyVideo.category)

        // 2. Single misleading image label alone (e.g. Swimwear or Dance or Lingerie with low skin & neutral caption) -> NEVER auto-blocked
        val singleLabelVideo = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                surfaceType = "for_you_video",
                captionText = "Trying new summer outfits",
                imageLabels = listOf("Swimwear" to 0.86f),
                visualFeatures = normalVisuals(frameHash = 0x3000_0001L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, singleLabelVideo.riskLevel)
        assertNotEquals(ContentCategory.ADULT_OR_SEXUAL, singleLabelVideo.category)

        // 3. Raw skin exposure alone on a video (e.g. close-up face/portrait talking reel) -> NEVER auto-blocked
        val rawSkinOnlyVideo = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Storytime talking to camera",
                visualFeatures = highExposureVisuals(frameHash = 0x3000_0002L),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, rawSkinOnlyVideo.riskLevel)
        assertNotEquals(ContentCategory.ADULT_OR_SEXUAL, rawSkinOnlyVideo.category)
    }

    // -------------------------------------------------------------------------
    // 3. REPEAT-VIDEO PREVENTION (Signature + Perceptual Visual Frame Hash)
    // -------------------------------------------------------------------------

    @Test
    fun preventsRepeatedExposureToSameSexualVideoEvenWhenCaptionChanges() {
        val sexualFrameHash = 0x55AA_55AA_55AA_55AAL
        val firstCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "First caption",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val firstSignals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Lingerie" to 0.90f, "Cleavage" to 0.78f),
            visualFeatures = highExposureVisuals(frameHash = sexualFrameHash)
        )
        val firstDecision = RecommendationFeedProtector.evaluateFeedCard(firstCard, firstSignals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, firstDecision.action)
        assertFalse(firstDecision.wasPreviouslyBlocked)
        assertTrue(RecommendationFeedProtector.getBlockedFrameHashCount() >= 1)

        // Same video resurfaces with different/missing caption and slightly noisy frame (1-bit hash diff)
        val resurfacedCard = firstCard.copy(captionText = "Different recommendation text")
        val resurfacedSignals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = normalVisuals(frameHash = sexualFrameHash xor 1L)
        )
        val repeatDecision = RecommendationFeedProtector.evaluateFeedCard(resurfacedCard, resurfacedSignals, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, repeatDecision.action)
        assertTrue(repeatDecision.wasPreviouslyBlocked)
    }

    // -------------------------------------------------------------------------
    // 4. AUTOMATIC SKIP & FALLBACK OVERLAY COORDINATOR VERIFICATION
    // -------------------------------------------------------------------------

    @Test
    fun videoSkipCoordinatorPrefersAccessibilityScrollThenVerifiedGestureThenOverlayFallback() {
        val reelsCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true,
            hasScrollableVideoContainer = true
        )

        // Case A: Scrollable Accessibility node ACTION_SCROLL_FORWARD succeeds -> SKIPPED_VIA_NODE_SCROLL
        var gestureCalledA = false
        var overlayCalledA = false
        var outcomeA: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelsCard,
            platformName = "Instagram",
            reason = "Sexual video detected",
            signature = "sigA",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = true
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    gestureCalledA = true
                    onCompleted(true)
                    return true
                }
                override fun tryNavigateBack() = false
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String): Boolean {
                    overlayCalledA = true
                    return true
                }
            }
        ) { outcomeA = it }
        assertEquals(VideoSkipOutcome.SKIPPED_VIA_NODE_SCROLL, outcomeA)
        assertFalse(gestureCalledA)
        assertFalse(overlayCalledA)

        // Case B: Node scroll unavailable, verified swipe-up gesture completes -> SKIPPED_VIA_GESTURE
        var overlayCalledB = false
        var outcomeB: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelsCard,
            platformName = "TikTok",
            reason = "Sexual video detected",
            signature = "sigB",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = false
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    onCompleted(true)
                    return true
                }
                override fun tryNavigateBack() = false
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String): Boolean {
                    overlayCalledB = true
                    return true
                }
            }
        ) { outcomeB = it }
        assertEquals(VideoSkipOutcome.SKIPPED_VIA_GESTURE, outcomeB)
        assertFalse(overlayCalledB)

        // Case C: Swipe-up gesture is CANCELLED by OS -> automatic fallback to overlay concealment!
        var overlayCalledC = false
        var outcomeC: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelsCard,
            platformName = "YouTube",
            reason = "Sexual video detected",
            signature = "sigC",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = false
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    onCompleted(false) // GestureResultCallback.onCancelled
                    return true
                }
                override fun tryNavigateBack() = false
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String): Boolean {
                    overlayCalledC = true
                    return true
                }
            }
        ) { outcomeC = it }
        assertEquals(VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK, outcomeC)
        assertTrue(overlayCalledC)

        // Case D: Non-scrollable standalone video player NEVER uses routine GLOBAL_ACTION_BACK;
        // falls back cleanly to non-closing overlay concealment; if overlay fails -> FAILED
        val detailVideoCard = ExtractedFeedCard(
            platformKey = "youtube",
            surfaceType = "video_player",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = true,
            isVerticalVideoFeed = false
        )
        var backCalledD1 = false
        var outcomeD1: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = detailVideoCard,
            platformName = "YouTube",
            reason = "Sexual video detected",
            signature = "sigD1",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = false
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit) = false
                override fun tryNavigateBack(): Boolean {
                    backCalledD1 = true
                    return true
                }
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String) = true
            }
        ) { outcomeD1 = it }
        assertFalse("Routine filtering must never call GLOBAL_ACTION_BACK", backCalledD1)
        assertEquals(VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK, outcomeD1)

        var outcomeD2: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = detailVideoCard,
            platformName = "YouTube",
            reason = "Sexual video detected",
            signature = "sigD2",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer() = false
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit) = false
                override fun tryNavigateBack() = false
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String) = false
            }
        ) { outcomeD2 = it }
        assertEquals(VideoSkipOutcome.FAILED, outcomeD2)
    }

    // -------------------------------------------------------------------------
    // 5. HONEST INTERNAL VIDEO MONITORING STATUS RESOLUTION
    // -------------------------------------------------------------------------

    @Test
    fun resolvesHonestVideoMonitoringStatusAcrossAllStates() {
        assertEquals(
            VideoMonitoringStatus.PERMISSION_MISSING,
            OnDeviceVisionAnalyzer.resolveMonitoringStatus(
                accessibilitySettingEnabled = false,
                accessibilityServiceConnected = false,
                visualSamplingEnabled = true,
                visionState = VisionRuntimeState.READY
            )
        )
        assertEquals(
            VideoMonitoringStatus.SERVICE_FAILED,
            OnDeviceVisionAnalyzer.resolveMonitoringStatus(
                accessibilitySettingEnabled = true,
                accessibilityServiceConnected = false,
                visualSamplingEnabled = true,
                visionState = VisionRuntimeState.READY
            )
        )
        assertEquals(
            VideoMonitoringStatus.SERVICE_FAILED,
            OnDeviceVisionAnalyzer.resolveMonitoringStatus(
                accessibilitySettingEnabled = true,
                accessibilityServiceConnected = true,
                visualSamplingEnabled = true,
                visionState = VisionRuntimeState.FAILED
            )
        )
        assertEquals(
            VideoMonitoringStatus.PARTIALLY_AVAILABLE,
            OnDeviceVisionAnalyzer.resolveMonitoringStatus(
                accessibilitySettingEnabled = true,
                accessibilityServiceConnected = true,
                visualSamplingEnabled = true,
                visionState = VisionRuntimeState.UNAVAILABLE
            )
        )
        assertEquals(
            VideoMonitoringStatus.ACTIVE,
            OnDeviceVisionAnalyzer.resolveMonitoringStatus(
                accessibilitySettingEnabled = true,
                accessibilityServiceConnected = true,
                visualSamplingEnabled = true,
                visionState = VisionRuntimeState.ACTIVE
            )
        )
    }
}
