package com.example

import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.ContentCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.ContentSignalCategory
import com.example.engine.ai.MultiFrameVisualAggregator
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceNsfwModelClassifier
import com.example.engine.ai.OnDeviceVisualSignals
import com.example.engine.ai.PoseFramingSignals
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.AccessibleNodeSnapshot
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedCardBounds
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import com.example.engine.social.VideoSkipCoordinator
import com.example.engine.social.VideoSkipHost
import com.example.engine.social.VideoSkipOutcome
import com.example.service.AegisAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * End-to-end production unit tests for Aegis Shield's offline LiteRT NSFW visual detection,
 * deep Instagram/Facebook feed isolation, multi-frame video confirmation, safe-context immunity,
 * and verified automatic skip/concealment escalation.
 */
class NsfwVisualDetectionPipelineTest {

    @Before
    fun setUp() {
        RecommendationFeedProtector.clearCaches()
        MultiFrameVisualAggregator.resetStream()
    }

    private fun resolveAppFile(relativeFromAppModule: String): File {
        val candidates = listOf(
            File(relativeFromAppModule),
            File("app/$relativeFromAppModule")
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }

    @Test
    fun bundledOfflineNsfwTfliteModelAndLicenseExistAndHaveValidFlatBufferHeader() {
        val modelFile = resolveAppFile("src/main/assets/${OnDeviceNsfwModelClassifier.MODEL_ASSET_NAME}")
        val licenseFile = resolveAppFile("src/main/assets/NSFW_MODEL_LICENSE.txt")

        assertTrue("Bundled offline NSFW TFLite model must exist", modelFile.isFile)
        assertTrue("NSFW model file must be a real trained network (>10 MB)", modelFile.length() > 10_000_000L)
        assertTrue("MIT license attribution file must be bundled", licenseFile.isFile)
        assertTrue("License file must mention MIT and GantMan/nsfw_model", licenseFile.readText().contains("MIT"))

        val header = ByteArray(8)
        modelFile.inputStream().use { it.read(header) }
        val magic = String(header, 4, 4, Charsets.US_ASCII)
        assertEquals("TFLite FlatBuffer magic bytes must be TFL3", "TFL3", magic)
    }

    @Test
    fun accessibilityConfigIncludesScrollEventsAndScreenshotCapability() {
        val configFile = resolveAppFile("src/main/res/xml/aegis_accessibility_config.xml")
        assertTrue("aegis_accessibility_config.xml must exist", configFile.isFile)
        val xml = configFile.readText()
        assertTrue("Accessibility config must receive typeViewScrolled events", xml.contains("typeViewScrolled"))
        assertTrue("Accessibility config must enable canTakeScreenshot", xml.contains("canTakeScreenshot=\"true\""))
        assertTrue("Accessibility config must enable canPerformGestures", xml.contains("canPerformGestures=\"true\""))
    }

    @Test
    fun nsfwModelPreprocessingAndFiveClassOutputParsingAreExact() {
        // Pure red (255,0,0), pure green (0,255,0), pure blue (0,0,255), mid-gray (128,128,128)
        val pixels = intArrayOf(
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFF808080.toInt()
        )
        val out = FloatArray(12)
        OnDeviceNsfwModelClassifier.fillNormalizedFloatTensor(pixels, out)

        assertEquals(1.0f, out[0], 0.001f)
        assertEquals(0.0f, out[1], 0.001f)
        assertEquals(0.0f, out[2], 0.001f)
        assertEquals(0.0f, out[3], 0.001f)
        assertEquals(1.0f, out[4], 0.001f)
        assertEquals(0.0f, out[5], 0.001f)
        assertEquals(0.0f, out[6], 0.001f)
        assertEquals(0.0f, out[7], 0.001f)
        assertEquals(1.0f, out[8], 0.001f)
        assertEquals(128f / 255f, out[9], 0.002f)

        // Exact GantMan MobileNetV2 class order: [0: drawings, 1: hentai, 2: neutral, 3: porn, 4: sexy]
        val parsed = OnDeviceNsfwModelClassifier.parseOutputVector(
            floatArrayOf(0.02f, 0.03f, 0.05f, 0.81f, 0.09f),
            inferenceTimeMs = 42L
        )
        assertTrue(parsed.isModelActive)
        assertEquals(0.02f, parsed.drawings, 0.0001f)
        assertEquals(0.03f, parsed.hentai, 0.0001f)
        assertEquals(0.05f, parsed.neutral, 0.0001f)
        assertEquals(0.81f, parsed.porn, 0.0001f)
        assertEquals(0.09f, parsed.sexy, 0.0001f)
        assertEquals(42L, parsed.inferenceTimeMs)
    }

    @Test
    fun nudeImageWithZeroTextIsDetectedAndBlockedImmediately() {
        val card = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val visual = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = VisualFrameFeatures(0.55f, 0.62f, 0.50f, 0x1234ABCD5678EF01L),
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.02f, neutral = 0.04f, porn = 0.88f, sexy = 0.05f)
        )

        val decision = RecommendationFeedProtector.evaluateFeedCard(card, visual, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, decision.classification.category)
        assertEquals(ContentRiskLevel.UNSAFE, decision.classification.riskLevel)
    }

    @Test
    fun unmistakableVisualNudityCannotBeBypassedBySingleSafeContextKeyword() {
        val spoofedNudeReel = ExtractedFeedCard(
            platformKey = "facebook",
            surfaceType = "reels",
            captionText = "Summer fashion workout tips",
            hashtags = listOf("#fashion", "#gym"),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val visual = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = listOf("Fitness" to 0.72f),
            visualFeatures = VisualFrameFeatures(0.60f, 0.65f, 0.55f, 0x2234ABCD5678EF02L),
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.02f, neutral = 0.03f, porn = 0.85f, sexy = 0.09f)
        )

        val decision = RecommendationFeedProtector.evaluateFeedCard(spoofedNudeReel, visual, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, decision.classification.category)
        assertEquals(ContentRiskLevel.UNSAFE, decision.classification.riskLevel)
    }

    @Test
    fun explicitSexualVideoAndSexuallyProvocativeClothingAreBlockedWithoutKeywords() {
        val provocativeReel = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        // Corroborated multi-signal visual: elevated NSFW CNN + head-excluded body-focused framing
        val visual = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = VisualFrameFeatures(0.42f, 0.48f, 0.52f, 0x3334ABCD5678EF03L),
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.06f, porn = 0.05f, sexy = 0.87f),
            poseFraming = PoseFramingSignals(
                personDetected = true,
                isPoseDetectorActive = true,
                bodyFocusedFramingScore = 0.84f,
                isHeadExcludedTorsoCrop = true,
                torsoViewportCoverage = 0.62f
            )
        )

        val decision = RecommendationFeedProtector.evaluateFeedCard(provocativeReel, visual, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, decision.classification.category)
    }

    @Test
    fun sexualizedDanceAndCameraFramingIsBlockedViaVisualCorroboration() {
        val result = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "",
                imageLabels = listOf("Dance" to 0.82f),
                visualFeatures = VisualFrameFeatures(0.40f, 0.48f, 0.50f, 0x4434ABCD5678EF04L),
                nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.24f, porn = 0.06f, sexy = 0.68f),
                poseFraming = PoseFramingSignals(
                    personDetected = true,
                    isPoseDetectorActive = true,
                    suggestivePoseScore = 0.78f,
                    isBentOverOrArchedPose = true,
                    bodyFocusedFramingScore = 0.62f
                ),
                isVideoSurface = true,
                strictMode = true
            )
        )

        assertEquals(ContentCategory.ADULT_OR_SEXUAL, result.category)
        assertEquals(ContentRiskLevel.UNSAFE, result.riskLevel)
        assertEquals(ContentSignalCategory.SEXUALIZED_DANCE_POSE, result.primaryCategory)
    }

    @Test
    fun textFreeMovingProvocativeVideoConfirmsAcrossTwoDistinctFramesWhileDuplicateStaticFrameDoesNot() {
        val card = ExtractedFeedCard(
            platformKey = "facebook",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )
        val moderateProvocativeScores = NsfwModelScores(
            drawings = 0.01f,
            hentai = 0.01f,
            neutral = 0.29f,
            porn = 0.05f,
            sexy = 0.64f
        )

        // Frame 1 triggers rapid follow-up sampling request
        assertTrue(MultiFrameVisualAggregator.needsRapidFollowUpSample(moderateProvocativeScores))

        // Frame 1 alone (moderate sexy without text) waits for Frame 2
        val frame1Signals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = VisualFrameFeatures(0.24f, 0.28f, 0.50f, 0x0F0F0F0F0F0F0F0FL),
            nsfwScores = moderateProvocativeScores
        )
        val d1 = RecommendationFeedProtector.evaluateFeedCard(card, frame1Signals, strictMode = true, nowMs = 1_000L)
        assertEquals(FeedProtectionAction.ALLOW, d1.action)

        // Sampling the EXACT SAME paused static frame again (Hamming distance 0) must NOT falsely confirm!
        val d1Duplicate = RecommendationFeedProtector.evaluateFeedCard(card, frame1Signals, strictMode = true, nowMs = 1_650L)
        assertEquals(FeedProtectionAction.ALLOW, d1Duplicate.action)

        // Frame 2 from moving video has a genuinely different perceptual hash -> confirms multi-frame provocative!
        val frame2Signals = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = VisualFrameFeatures(0.25f, 0.30f, 0.52f, 0x55AA33CC55AA33CCL),
            nsfwScores = moderateProvocativeScores
        )
        val d2 = RecommendationFeedProtector.evaluateFeedCard(card, frame2Signals, strictMode = true, nowMs = 2_300L)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, d2.action)
        assertEquals(ContentCategory.ADULT_OR_SEXUAL, d2.classification.category)
    }

    @Test
    fun deepInstagramLithoReelsTreeAndUnassociatedFallbackStillDetectNsfwMediaViewport() {
        val viewport = FeedCardBounds(0, 0, 1080, 2400)

        // Build a 13-level deep Litho hierarchy (previously missed by depth < 10 cap)
        var innerNode = AccessibleNodeSnapshot(
            viewId = "com.instagram.android:id/clips_video_container",
            className = "android.view.TextureView",
            bounds = FeedCardBounds(0, 180, 1080, 1980),
            children = listOf(
                AccessibleNodeSnapshot(
                    viewId = "com.instagram.android:id/media_group",
                    className = "android.widget.FrameLayout",
                    bounds = FeedCardBounds(0, 200, 1080, 1940)
                )
            )
        )
        for (level in 12 downTo 1) {
            innerNode = AccessibleNodeSnapshot(
                viewId = "com.instagram.android:id/litho_wrapper_$level",
                className = "android.widget.FrameLayout",
                bounds = viewport,
                isScrollable = (level == 10),
                supportsScrollForward = (level == 10),
                children = listOf(innerNode)
            )
        }

        val extracted = RecommendationFeedProtector.extractFeedCardsFromSnapshot(
            packageName = "com.instagram.android",
            platformKey = "instagram",
            root = innerNode
        )
        assertEquals(1, extracted.size)
        val reelCard = extracted.first()
        assertEquals("reels", reelCard.surfaceType)
        assertTrue(reelCard.isVideoSurface())
        assertTrue(reelCard.hasReliableCardAssociation)
        assertNotNull(reelCard.preferredVisualRegion())

        // Even if an opaque screen yields hasReliableCardAssociation = false, visual NSFW viewport still blocks
        val opaqueCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "explore_recommendations",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false,
            isLayoutInaccessible = true,
            hasReliableCardAssociation = false,
            viewportBounds = viewport
        )
        assertNotNull("Opaque social feed card must provide default media viewport crop", opaqueCard.preferredVisualRegion())

        val nudeVisual = OnDeviceVisualSignals(
            ocrText = "",
            imageLabels = emptyList(),
            visualFeatures = VisualFrameFeatures(0.50f, 0.58f, 0.55f, 0x6634ABCD5678EF06L),
            nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.05f, porn = 0.84f, sexy = 0.09f)
        )
        val decision = RecommendationFeedProtector.evaluateFeedCard(opaqueCard, nudeVisual, strictMode = true)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        assertTrue(RecommendationFeedProtector.getInstagramCardsInspected() >= 1L)
    }

    @Test
    fun facebookSuggestedVideosAndReelsAreExtractedWithMediaViewportBounds() {
        val viewport = FeedCardBounds(0, 0, 1080, 2400)
        val root = AccessibleNodeSnapshot(
            viewId = "com.facebook.katana:id/watch_feed_recycler",
            className = "androidx.recyclerview.widget.RecyclerView",
            bounds = viewport,
            isScrollable = true,
            supportsScrollForward = true,
            children = listOf(
                AccessibleNodeSnapshot(
                    viewId = "com.facebook.katana:id/feed_story",
                    className = "android.view.ViewGroup",
                    bounds = FeedCardBounds(0, 220, 1080, 1680),
                    children = listOf(
                        AccessibleNodeSnapshot(
                            viewId = "com.facebook.katana:id/fb_video_player",
                            className = "android.view.SurfaceView",
                            bounds = FeedCardBounds(0, 360, 1080, 1460)
                        ),
                        AccessibleNodeSnapshot(
                            viewId = "com.facebook.katana:id/story_label",
                            text = "Suggested for you",
                            bounds = FeedCardBounds(32, 240, 500, 300)
                        )
                    )
                )
            )
        )

        val cards = RecommendationFeedProtector.extractFeedCardsFromSnapshot(
            packageName = "com.facebook.katana",
            platformKey = "facebook",
            root = root
        )
        assertEquals(1, cards.size)
        val fbCard = cards.first()
        assertTrue(fbCard.hasVideoPlayer)
        assertTrue(fbCard.isSponsoredOrRecommended)
        assertEquals(FeedCardBounds(0, 360, 1080, 1460), fbCard.mediaViewportBounds)

        val region = fbCard.preferredVisualRegion()
        assertNotNull(region)
        assertEquals(360f / 2400f, region!!.top, 0.01f)
        assertEquals(1460f / 2400f, region.bottom, 0.01f)

        val decision = RecommendationFeedProtector.evaluateFeedCard(
            card = fbCard,
            visualSignals = OnDeviceVisualSignals(
                ocrText = "",
                imageLabels = emptyList(),
                visualFeatures = VisualFrameFeatures(0.45f, 0.52f, 0.50f, 0x7734ABCD5678EF07L),
                nsfwScores = NsfwModelScores(drawings = 0.01f, hentai = 0.01f, neutral = 0.05f, porn = 0.06f, sexy = 0.87f),
                poseFraming = PoseFramingSignals(
                    personDetected = true,
                    isPoseDetectorActive = true,
                    bodyFocusedFramingScore = 0.82f,
                    isHeadExcludedTorsoCrop = true
                )
            ),
            strictMode = true
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        assertTrue(RecommendationFeedProtector.getFacebookCardsInspected() >= 1L)
    }

    @Test
    fun twoNeighboringCardsIsolateUnsafeCardWithoutContaminatingSafeCard() {
        val viewport = FeedCardBounds(0, 0, 1080, 2400)
        val safeCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "explore_recommendations",
            captionText = "Healthy chicken meal prep recipe",
            hashtags = listOf("#cooking", "#recipe"),
            urls = emptyList(),
            isSponsoredOrRecommended = false,
            hasVideoPlayer = false,
            cardBounds = FeedCardBounds(0, 200, 1080, 1000),
            viewportBounds = viewport,
            cardIndex = 0
        )
        val unsafeCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "explore_recommendations",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            cardBounds = FeedCardBounds(0, 1020, 1080, 2100),
            viewportBounds = viewport,
            cardIndex = 1
        )

        val decisions = RecommendationFeedProtector.evaluateFeedCardsOnScreen(
            cards = listOf(safeCard, unsafeCard),
            visualSignalsByCardIndex = mapOf(
                0 to OnDeviceVisualSignals(
                    ocrText = "Meal Prep",
                    imageLabels = listOf("Food" to 0.91f),
                    visualFeatures = VisualFrameFeatures(0.05f, 0.04f, 0.60f, 0x1111222233334444L),
                    nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.96f, 0.01f, 0.01f)
                ),
                1 to OnDeviceVisualSignals(
                    ocrText = "",
                    imageLabels = emptyList(),
                    visualFeatures = VisualFrameFeatures(0.52f, 0.60f, 0.54f, 0x7834ABCD5678EF08L),
                    nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.04f, 0.86f, 0.08f)
                )
            ),
            strictMode = true
        )

        assertEquals(2, decisions.size)
        assertEquals(FeedProtectionAction.ALLOW, decisions[0].second.action)
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, decisions[1].second.action)
    }

    @Test
    fun safeFashionBeachwearGymSportsMedicalIslamicFamilyNewsAndNormalDanceRemainAllowed() {
        val safeCases = listOf(
            // Safe fashion lookbook (moderate sexy score without explicit nudity)
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "feed",
                captionText = "Summer fashion lookbook casual outfit #ootd",
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.34f, 0.03f, 0.62f),
                strictMode = true
            ),
            // Beachwear / swimwear without sexual context
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "feed",
                captionText = "Family beach vacation swimming day",
                imageLabels = listOf("Swimwear" to 0.82f, "Beach" to 0.80f),
                visualFeatures = VisualFrameFeatures(0.42f, 0.48f, 0.62f, 0x1010101010101010L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.42f, 0.04f, 0.53f),
                strictMode = true
            ),
            // Gym / fitness / sports
            AiClassificationInput(
                platformKey = "facebook",
                surfaceType = "reels",
                captionText = "Full body gym workout routine #fitness #calisthenics",
                imageLabels = listOf("Gym" to 0.86f, "Fitness" to 0.82f),
                visualFeatures = VisualFrameFeatures(0.45f, 0.50f, 0.54f, 0x2020202020202020L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.35f, 0.04f, 0.60f),
                strictMode = true
            ),
            // Medical / anatomy education
            AiClassificationInput(
                platformKey = "youtube",
                surfaceType = "shorts",
                captionText = "Human anatomy dermatology skincare lecture for medical students",
                imageLabels = listOf("Medical" to 0.88f),
                visualFeatures = VisualFrameFeatures(0.48f, 0.52f, 0.60f, 0x3030303030303030L),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.44f, 0.08f, 0.46f),
                strictMode = true
            ),
            // Islamic / religious reminder
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Quran tilawat & Islamic reminder before Fajr #ramadan",
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.95f, 0.01f, 0.02f),
                strictMode = true
            ),
            // News report
            AiClassificationInput(
                platformKey = "facebook",
                surfaceType = "feed",
                captionText = "Breaking news weather headline and live journalism report",
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.96f, 0.01f, 0.02f),
                strictMode = true
            ),
            // Normal / cultural dance
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Traditional wedding bhangra & classical folk dance rehearsal",
                imageLabels = listOf("Dance" to 0.86f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.40f, 0.02f, 0.57f),
                strictMode = true
            ),
            // Skin exposure alone without NSFW scores or sexual corroboration
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "feed",
                captionText = "",
                visualFeatures = VisualFrameFeatures(0.58f, 0.68f, 0.56f, 0x4040404040404040L),
                nsfwScores = null,
                strictMode = true
            )
        )

        for ((idx, testCase) in safeCases.withIndex()) {
            val res = OnDeviceContentClassifier.classify(testCase)
            assertEquals("Safe case #$idx must resolve to SAFE/ALLOW (got ${res.reason})", ContentRiskLevel.SAFE, res.riskLevel)
        }
    }

    @Test
    fun inaccessibleScreenContentReturnsUnknownAllow() {
        val result = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                isContentInaccessible = true,
                strictMode = true
            )
        )
        assertEquals(ContentCategory.UNKNOWN, result.category)
        assertEquals(ContentRiskLevel.SAFE, result.riskLevel)
    }

    @Test
    fun failedNodeScrollEscalatesToVerifiedSwipeAndFailedSwipeFallsBackToConcealmentWithoutClosingApp() {
        val reelCard = ExtractedFeedCard(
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

        // Case 1: Node scroll returns true, BUT verification detects content did NOT move -> escalates to swipe -> swipe moves!
        var backCalled = false
        var swipeDispatched = false
        var verifyCallCount = 0
        var outcome1: VideoSkipOutcome? = null

        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelCard,
            platformName = "Instagram",
            reason = "Visual NSFW detected",
            signature = "sig_1",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer(): Boolean = true
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    swipeDispatched = true
                    onCompleted(true)
                    return true
                }
                override fun verifySkipMovedContentAway(onVerified: (Boolean) -> Unit) {
                    verifyCallCount++
                    // First verify (after node scroll) fails; second verify (after swipe) succeeds!
                    onVerified(verifyCallCount >= 2)
                }
                override fun tryNavigateBack(): Boolean {
                    backCalled = true
                    return true
                }
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String): Boolean = true
            }
        ) { outcome1 = it }

        assertTrue("Must escalate to swipe when node scroll did not move content", swipeDispatched)
        assertFalse("Must NEVER invoke GLOBAL_ACTION_BACK to close Instagram", backCalled)
        assertEquals(VideoSkipOutcome.SKIPPED_VIA_GESTURE, outcome1)

        // Case 2: Both node scroll AND swipe fail to move content -> conceals via overlay fallback without closing app
        var concealedCalled = false
        var outcome2: VideoSkipOutcome? = null
        VideoSkipCoordinator.executeSkipOrConceal(
            card = reelCard,
            platformName = "Facebook",
            reason = "Visual NSFW detected",
            signature = "sig_2",
            host = object : VideoSkipHost {
                override fun tryScrollForwardOnVideoContainer(): Boolean = true
                override fun dispatchVerifiedSwipeUpGesture(onCompleted: (Boolean) -> Unit): Boolean {
                    onCompleted(true)
                    return true
                }
                override fun verifySkipMovedContentAway(onVerified: (Boolean) -> Unit) {
                    onVerified(false)
                }
                override fun tryNavigateBack(): Boolean {
                    backCalled = true
                    return true
                }
                override fun showConcealmentOverlayFallback(platformName: String, reason: String, signature: String): Boolean {
                    concealedCalled = true
                    return true
                }
            }
        ) { outcome2 = it }

        assertTrue("Concealment overlay fallback must trigger when skip fails to move content", concealedCalled)
        assertFalse("Must NEVER invoke GLOBAL_ACTION_BACK even when skip fails", backCalled)
        assertEquals(VideoSkipOutcome.CONCEALED_VIA_OVERLAY_FALLBACK, outcome2)
    }

    @Test
    fun transientSystemUiAndKeyboardPackagesDoNotInterruptSocialMonitoring() {
        assertTrue(AegisAccessibilityService.isTransientSystemOrImePackage("com.android.systemui"))
        assertTrue(AegisAccessibilityService.isTransientSystemOrImePackage("com.google.android.inputmethod.latin"))
        assertTrue(AegisAccessibilityService.isTransientSystemOrImePackage("com.samsung.android.honeyboard"))
        assertFalse(AegisAccessibilityService.isTransientSystemOrImePackage("com.instagram.android"))
        assertFalse(AegisAccessibilityService.isTransientSystemOrImePackage("com.facebook.katana"))
    }
}
