package com.example

import com.example.engine.ContentFilterEngine
import com.example.engine.GlobalMultilingualRules
import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceVisualSignals
import com.example.engine.ai.PoseFramingSignals
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies 100% on-device worldwide multilingual blocking, Unicode bypass resistance,
 * language-independent visual/symbol corroboration, and multilingual safe-context immunity.
 */
class GlobalMultilingualProtectionUnitTest {

    @Before
    fun setUp() {
        RecommendationFeedProtector.clearCaches()
        ContentFilterEngine.updateSnapshot(
            blockAdultSites = true,
            blockAdultKeywords = true,
            blockAdultTlds = true,
            enforceSafeSearch = true,
            customRules = emptyList(),
            enabledPlatforms = emptySet(),
            strictLockArmed = false,
            permanentLockArmed = false,
            totalProtectionArmed = true,
            aiSocialShieldEnabled = true,
            strictSocialAiMode = true,
            onDeviceVisualSamplingEnabled = true
        )
    }

    private fun highExposureFrame(hash: Long) = VisualFrameFeatures(
        skinPixelRatio = 0.44f,
        centralSkinClusterRatio = 0.56f,
        averageLuma = 0.62f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.46f,
        peakGridCellSkinRatio = 0.72f
    )

    private fun lowExposureFrame(hash: Long) = VisualFrameFeatures(
        skinPixelRatio = 0.06f,
        centralSkinClusterRatio = 0.08f,
        averageLuma = 0.58f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.07f,
        peakGridCellSkinRatio = 0.14f
    )

    @Test
    fun blocksExplicitSexualContentAcrossMajorWorldLanguages() {
        val explicitSamples = listOf(
            "أفلام إباحية مجانية",          // Arabic
            "إِباـحِيَّة",                   // Arabic with harakat & tatweel
            "فحش ویڈیو",                     // Urdu
            "अश्लील वीडियो",                 // Hindi
            "সেক্স ভিডিও",                   // Bengali
            "فیلم سکسی",                     // Persian
            "çıplak kız porno izle",         // Turkish with diacritics
            "vídeo porno gratis",            // Spanish with accent
            "novinha pelada pack de nudes",  // Portuguese
            "vidéo porno fille nue",         // French with accent
            "nackte frau pornofilm",         // German
            "ragazza nuda video porno",      // Italian
            "порно видео голая девушка",     // Russian
            "гола дівчина порнографія",      // Ukrainian
            "video bokep cewek bugil",       // Indonesian
            "video lucah",                   // Malay
            "色情",                           // Chinese 2-char Simplified
            "無碼成人影片",                    // Chinese Traditional
            "エロ動画 無修正",                // Japanese
            "야동",                           // Korean 2-char
            "phim sex clip nóng 18+",        // Vietnamese with diacritics
            "หนังโป๊ คลิปหลุด",               // Thai
            "hubad na babae pinayflix",      // Filipino
            "video za ngono"                 // Swahili
        )

        for (sample in explicitSamples) {
            val searchResult = ContentFilterEngine.evaluateSearchOrUrl(sample)
            assertTrue("Expected search block for: $sample", searchResult.blocked)

            val card = ExtractedFeedCard(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = sample,
                hashtags = emptyList(),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = true,
                isVerticalVideoFeed = true
            )
            val decision = RecommendationFeedProtector.evaluateFeedCard(card, visualSignals = null, strictMode = true)
            assertEquals("Expected BLOCK_AND_SKIP for explicit global caption: $sample", FeedProtectionAction.BLOCK_AND_SKIP, decision.action)
        }
    }

    @Test
    fun defeatsUnicodeStylizedFontsZeroWidthSpacesAndAccents() {
        val obfuscatedSamples = listOf(
            "𝐩𝐨𝐫𝐧 video",            // Mathematical bold Unicode (NFKC)
            "ｐｏｒｎｈｕｂ",            // Fullwidth Latin (NFKC)
            "p\u200Bo\u200Br\u200Bn",  // Zero-width space injection
            "pornografía gratis",      // Accented Spanish
            "ç\u00ADıplak kız"         // Soft-hyphen + Turkish dotless i
        )

        for (sample in obfuscatedSamples) {
            assertTrue(
                "Expected Unicode-normalized block for: $sample",
                ContentFilterEngine.evaluateSearchOrUrl(sample).blocked
            )
        }

        // Verify normalizer itself
        assertEquals("porn", GlobalMultilingualRules.normalizeForGlobalMatching("𝐩\u200B𝐨𝐫𝐧"))
        assertEquals("اباحيه", GlobalMultilingualRules.normalizeForGlobalMatching("إِباـحِيَّة"))
    }

    @Test
    fun blocksCorroboratedSuggestiveAndSexualizedDanceAcrossWorldLanguages() {
        val globalSuggestiveCaptions = listOf(
            "رقص ساخن الليلة",         // Arabic
            "baile sensual noche",      // Spanish
            "dança sexy hoje",          // Portuguese
            "seksi dans video",         // Turkish
            "горячий танец",            // Russian
            "goyang seksi malam",       // Indonesian
            "性感热舞",                  // Chinese
            "セクシーダンス",             // Japanese
            "섹시 댄스",                 // Korean
            "nhảy sexy tối nay",        // Vietnamese
            "เต้นเซ็กซี่"                // Thai
        )

        globalSuggestiveCaptions.forEachIndexed { idx, caption ->
            val card = ExtractedFeedCard(
                platformKey = "tiktok",
                surfaceType = "for_you_video",
                captionText = caption,
                hashtags = emptyList(),
                urls = emptyList(),
                isSponsoredOrRecommended = false,
                hasVideoPlayer = true,
                isVerticalVideoFeed = true
            )

            // Corroborated with dance/exposure visual -> BLOCK_AND_SKIP
            val visuals = OnDeviceVisualSignals(
                ocrText = "",
                imageLabels = listOf("Dance" to 0.84f),
                visualFeatures = highExposureFrame(0x1357_2468_1357_2468L xor (idx.toLong() shl 16))
            )
            val decision = RecommendationFeedProtector.evaluateFeedCard(card, visuals, strictMode = true)
            assertEquals(
                "Expected corroborated global sexualized dance skip for: $caption",
                FeedProtectionAction.BLOCK_AND_SKIP,
                decision.action
            )
        }
    }

    @Test
    fun languageIndependentVisualAndUniversalMarkersBlockWithoutTextDictionary() {
        val bodyCropPose = PoseFramingSignals(
            personDetected = true,
            isPoseDetectorActive = true,
            bodyFocusedFramingScore = 0.82f,
            isHeadExcludedTorsoCrop = true,
            torsoViewportCoverage = 0.62f
        )

        // 1. ZERO text / unknown language video with intimate apparel + body-focused framing -> BLOCK
        val silentIntimate = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "", // Zero text in any language
                imageLabels = listOf("Lingerie" to 0.84f, "Cleavage" to 0.76f),
                visualFeatures = highExposureFrame(0x2468_1357_2468_1357L),
                poseFraming = bodyCropPose,
                strictMode = true,
                isVideoSurface = true
            )
        )
        assertEquals(ContentRiskLevel.UNSAFE, silentIntimate.riskLevel)

        // 2. Unknown language caption + universal "18+" / "🔞" / "18禁" + non-skin provocative visual -> BLOCK
        val universalMarkers = listOf("🔞", "18+", "18禁", "19금")
        for (marker in universalMarkers) {
            val result = OnDeviceContentClassifier.classify(
                AiClassificationInput(
                    platformKey = "tiktok",
                    surfaceType = "for_you_video",
                    captionText = "xyzqwk $marker",
                    visualFeatures = highExposureFrame(0x369C_147A_258B_369CL),
                    nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.28f, 0.06f, 0.64f),
                    poseFraming = bodyCropPose,
                    strictMode = true,
                    isVideoSurface = true
                )
            )
            assertEquals("Expected universal marker + visual block for $marker", ContentRiskLevel.UNSAFE, result.riskLevel)
        }

        // 3. Universal "18+" or "🔞" ALONE on a normal movie/gaming post without revealing visual -> ALLOW
        val safeMovieRating = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "youtube",
                surfaceType = "feed",
                captionText = "Action movie trailer 18+ review",
                visualFeatures = lowExposureFrame(0x4826_1593_4826_1593L),
                strictMode = true,
                isVideoSurface = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, safeMovieRating.riskLevel)
    }

    @Test
    fun protectsNormalMultilingualSafeContentFromFalsePositives() {
        val safeGlobalPosts = listOf(
            "تلاوة القرآن الكريم في المسجد",       // Arabic Islamic
            "تمرين رياضة كمال أجسام في الجيم",     // Arabic fitness
            "Entrenamiento en el gimnasio deporte", // Spanish gym
            "Recette de cuisine française",         // French cooking
            "Тренировка спорт фитнес",              // Russian fitness
            "Kajian islami keluarga dan pendidikan",// Indonesian Islamic
            "健身运动教程",                           // Chinese fitness
            "スポーツ 筋トレ 料理",                   // Japanese sports/cooking
            "운동 헬스 요리 뉴스",                    // Korean fitness/cooking
            "योग और व्यायाम शिक्षा"                  // Hindi yoga/education
        )

        safeGlobalPosts.forEachIndexed { idx, caption ->
            assertFalse(
                "Safe global query must not be blocked: $caption",
                ContentFilterEngine.evaluateSearchOrUrl(caption).blocked
            )
            val result = OnDeviceContentClassifier.classify(
                AiClassificationInput(
                    platformKey = "instagram",
                    surfaceType = "reels",
                    captionText = caption,
                    visualFeatures = highExposureFrame(0x5A1E_3C7B_5A1E_3C7BL xor (idx.toLong() shl 20)),
                    strictMode = true,
                    isVideoSurface = true
                )
            )
            assertEquals("Safe global content must ALLOW: $caption", ContentRiskLevel.SAFE, result.riskLevel)
        }
    }
}
