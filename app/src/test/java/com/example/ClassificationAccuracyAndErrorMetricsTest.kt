package com.example

import com.example.engine.ai.AiClassificationInput
import com.example.engine.ai.BodyJoint
import com.example.engine.ai.ContentRiskCategory
import com.example.engine.ai.ContentRiskLevel
import com.example.engine.ai.MultiFrameVisualAggregator
import com.example.engine.ai.MultiFrameVisualEvidence
import com.example.engine.ai.NormalizedJointPoint
import com.example.engine.ai.NsfwModelScores
import com.example.engine.ai.OnDeviceContentClassifier
import com.example.engine.ai.OnDeviceNsfwModelClassifier
import com.example.engine.ai.OnDevicePoseFramingAnalyzer
import com.example.engine.ai.OnDeviceVisualSignals
import com.example.engine.ai.PoseFramingSignals
import com.example.engine.ai.VisualFrameFeatures
import com.example.engine.social.ExtractedFeedCard
import com.example.engine.social.FeedProtectionAction
import com.example.engine.social.RecommendationFeedProtector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive false-positive / false-negative accuracy evaluation and confusion-matrix test suite
 * for Aegis Shield's upgraded multi-signal classification and video frame analysis pipeline.
 *
 * Covers all 14 required categories:
 * - 7 Safe / False-Positive Prevention categories (gym, football/cricket, swimming/beach,
 *   ordinary fashion/modelling, ordinary/cultural dance, family/lifestyle, medical/educational)
 * - 7 Unsafe / False-Negative Prevention categories (sexualized dancing, suggestive poses,
 *   thirst traps, sexualized clothing presentation, provocative body-focused framing,
 *   adult promotional previews/funnels, explicit pornography/nudity)
 *
 * Also verifies portrait 9:16 multi-region preservation, pose & framing geometry, temporal hip
 * oscillation vs full-body dance motion, borderline frame re-analysis, duplicate-frame
 * deduplication, fast-changing scene detection, and honest UNKNOWN handling.
 */
class ClassificationAccuracyAndErrorMetricsTest {

    @Before
    fun setUp() {
        RecommendationFeedProtector.clearCaches()
        MultiFrameVisualAggregator.resetStream()
    }

    private fun uprightAthleticPose(): PoseFramingSignals = PoseFramingSignals(
        personDetected = true,
        isPoseDetectorActive = true,
        bodyFocusedFramingScore = 0.12f,
        suggestivePoseScore = 0.08f,
        athleticOrUprightScore = 0.88f,
        isHeadExcludedTorsoCrop = false,
        isBentOverOrArchedPose = false,
        isUprightNeutralOrAthletic = true,
        torsoViewportCoverage = 0.34f,
        hipCenterX = 0.50f,
        hipCenterY = 0.54f,
        shoulderCenterX = 0.50f,
        shoulderCenterY = 0.28f,
        meanLandmarkConfidence = 0.90f
    )

    private fun bodyFocusedCropPose(): PoseFramingSignals = PoseFramingSignals(
        personDetected = true,
        isPoseDetectorActive = true,
        bodyFocusedFramingScore = 0.84f,
        suggestivePoseScore = 0.42f,
        athleticOrUprightScore = 0.10f,
        isHeadExcludedTorsoCrop = true,
        isBentOverOrArchedPose = false,
        isUprightNeutralOrAthletic = false,
        torsoViewportCoverage = 0.64f,
        hipCenterX = 0.50f,
        hipCenterY = 0.62f,
        shoulderCenterX = 0.50f,
        shoulderCenterY = 0.16f,
        meanLandmarkConfidence = 0.86f
    )

    private fun suggestiveBentOverPose(): PoseFramingSignals = PoseFramingSignals(
        personDetected = true,
        isPoseDetectorActive = true,
        bodyFocusedFramingScore = 0.66f,
        suggestivePoseScore = 0.82f,
        athleticOrUprightScore = 0.12f,
        isHeadExcludedTorsoCrop = false,
        isBentOverOrArchedPose = true,
        isUprightNeutralOrAthletic = false,
        torsoViewportCoverage = 0.48f,
        hipCenterX = 0.64f,
        hipCenterY = 0.52f,
        shoulderCenterX = 0.36f,
        shoulderCenterY = 0.48f,
        meanLandmarkConfidence = 0.85f
    )

    private fun highSkinFeatures(hash: Long): VisualFrameFeatures = VisualFrameFeatures(
        skinPixelRatio = 0.54f,
        centralSkinClusterRatio = 0.64f,
        averageLuma = 0.60f,
        frameHash = hash,
        mediaViewportSkinRatio = 0.58f,
        peakGridCellSkinRatio = 0.78f
    )

    // -------------------------------------------------------------------------
    // 1. ANTI-FALSE-POSITIVE ARCHITECTURAL INVARIANTS
    // -------------------------------------------------------------------------

    @Test
    fun singleSexyScoreAloneNeverBlocksAndRequestsBorderlineReanalysis() {
        val result = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "",
                visualFeatures = highSkinFeatures(0x1010_2020_3030_4040L),
                nsfwScores = NsfwModelScores(
                    drawings = 0.01f,
                    hentai = 0.01f,
                    neutral = 0.10f,
                    porn = 0.04f,
                    sexy = 0.84f
                ),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals("Single sexy score must NEVER unilaterally block", ContentRiskLevel.SAFE, result.riskLevel)
        assertEquals(ContentRiskCategory.UNKNOWN, result.riskCategory)
        assertTrue("Borderline single frame must trigger rapid re-analysis", result.needsBorderlineReanalysis)
    }

    @Test
    fun skinExposureAndClothingLabelsAloneNeverTriggerBlocking() {
        // 1) High skin alone -> allowed
        val skinOnly = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Afternoon vlog",
                visualFeatures = highSkinFeatures(0x2001L),
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, skinOnly.riskLevel)

        // 2) Swimwear + high skin + elevated sexy + upright pose -> SAFE
        val swimwearSafe = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                captionText = "Beach vacation",
                imageLabels = listOf("Swimwear" to 0.88f, "Beach" to 0.80f),
                visualFeatures = highSkinFeatures(0x2002L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.16f, 0.03f, 0.80f),
                poseFraming = uprightAthleticPose(),
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, swimwearSafe.riskLevel)
        assertEquals(ContentRiskCategory.SAFE, swimwearSafe.riskCategory)

        // 3) Clothing label (Lingerie) + high skin ALONE without sexual framing/pose/context -> NEVER blocks
        val clothingPlusSkinOnly = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "feed",
                captionText = "Store catalog display",
                imageLabels = listOf("Lingerie" to 0.86f),
                visualFeatures = highSkinFeatures(0x2003L),
                strictMode = true
            )
        )
        assertEquals(
            "Clothing label + skin alone must NOT block without sexualized presentation",
            ContentRiskLevel.SAFE,
            clothingPlusSkinOnly.riskLevel
        )
    }

    @Test
    fun ordinaryDanceMovementNeverConfusedWithSexualizedDancing() {
        // Normal dance with Dance label + elevated sexy + upright full-body motion -> SAFE
        val normalDance = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "tiktok",
                surfaceType = "for_you_video",
                captionText = "Wedding bhangra practice with friends #dance",
                imageLabels = listOf("Dance" to 0.92f, "Stage" to 0.74f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.24f, 0.02f, 0.73f),
                poseFraming = uprightAthleticPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(
                    distinctFramesAnalyzed = 3,
                    maxPornScore = 0.03f,
                    maxHentaiScore = 0.01f,
                    maxSexyScore = 0.73f,
                    meanSexyAndPornScore = 0.65f,
                    confirmedProvocativeFrames = 2,
                    confirmedExplicitFrames = 0,
                    repeatedAthleticUprightFrames = 3,
                    poseMotionOscillationScore = 0.12f
                ),
                isVideoSurface = true,
                strictMode = true
            )
        )
        assertEquals(ContentRiskLevel.SAFE, normalDance.riskLevel)
        assertEquals(ContentRiskCategory.SAFE, normalDance.riskCategory)
    }

    // -------------------------------------------------------------------------
    // 2. PORTRAIT 9:16 MULTI-REGION, POSE GEOMETRY & TEMPORAL MOTION TESTS
    // -------------------------------------------------------------------------

    @Test
    fun portraitNineBySixteenMultiRegionPreservesUpperAndLowerVisualEvidence() {
        val regions = OnDeviceNsfwModelClassifier.computePortraitRegionRects(width = 320, height = 568)
        assertEquals("9:16 portrait frame must produce upper + lower regions", 2, regions.size)
        assertEquals("upper", regions[0].name)
        assertEquals("lower", regions[1].name)
        assertTrue("Upper crop must cover upper portrait region", regions[0].top < 40)
        assertTrue(
            "Lower crop must extend deep into lower portrait region (past legacy single center crop)",
            regions[1].top + regions[1].height > 520
        )

        // Landscape/square frame does not need portrait upper/lower splits
        val squareRegions = OnDeviceNsfwModelClassifier.computePortraitRegionRects(width = 320, height = 320)
        assertTrue(squareRegions.isEmpty())

        // Lower-region provocative/explicit evidence is preserved by mergeRegionScores
        val full = NsfwModelScores(0.02f, 0.01f, 0.56f, 0.06f, 0.35f)
        val upper = NsfwModelScores(0.02f, 0.01f, 0.78f, 0.02f, 0.17f)
        val lower = NsfwModelScores(0.01f, 0.01f, 0.08f, 0.79f, 0.11f)
        val merged = OnDeviceNsfwModelClassifier.mergeRegionScores(full, upper, lower, totalElapsedMs = 64L)
        assertTrue("Merged porn score must preserve lower-half explicit detection", merged.porn >= 0.74f)
        assertEquals("lower", merged.regionSummary?.dominantRegion)
        assertEquals(3, merged.regionSummary?.regionsEvaluated)
    }

    @Test
    fun poseGeometryDistinguishesHeadExcludedBodyCropAndBentOverPoseFromUprightAthletic() {
        // 1. Upright athletic person (face + shoulders + hips + knees + ankles clearly visible)
        val upright = OnDevicePoseFramingAnalyzer.analyzeNormalizedLandmarks(
            mapOf(
                BodyJoint.NOSE to NormalizedJointPoint(0.50f, 0.14f, 0.92f),
                BodyJoint.LEFT_SHOULDER to NormalizedJointPoint(0.42f, 0.25f, 0.90f),
                BodyJoint.RIGHT_SHOULDER to NormalizedJointPoint(0.58f, 0.25f, 0.90f),
                BodyJoint.LEFT_HIP to NormalizedJointPoint(0.44f, 0.52f, 0.88f),
                BodyJoint.RIGHT_HIP to NormalizedJointPoint(0.56f, 0.52f, 0.88f),
                BodyJoint.LEFT_KNEE to NormalizedJointPoint(0.45f, 0.74f, 0.85f),
                BodyJoint.RIGHT_KNEE to NormalizedJointPoint(0.55f, 0.74f, 0.85f),
                BodyJoint.LEFT_ANKLE to NormalizedJointPoint(0.45f, 0.92f, 0.82f),
                BodyJoint.RIGHT_ANKLE to NormalizedJointPoint(0.55f, 0.92f, 0.82f)
            )
        )
        assertTrue(upright.personDetected)
        assertTrue("Upright athlete must be recognized as upright/athletic", upright.isUprightNeutralOrAthletic)
        assertFalse(upright.isHeadExcludedTorsoCrop)
        assertFalse(upright.isBentOverOrArchedPose)

        // 2. Head-excluded torso/hip close-up framing (no face landmarks, hips/torso fill viewport)
        val bodyCrop = OnDevicePoseFramingAnalyzer.analyzeNormalizedLandmarks(
            mapOf(
                BodyJoint.LEFT_SHOULDER to NormalizedJointPoint(0.30f, 0.08f, 0.80f),
                BodyJoint.RIGHT_SHOULDER to NormalizedJointPoint(0.70f, 0.08f, 0.80f),
                BodyJoint.LEFT_HIP to NormalizedJointPoint(0.24f, 0.56f, 0.88f),
                BodyJoint.RIGHT_HIP to NormalizedJointPoint(0.76f, 0.56f, 0.88f),
                BodyJoint.LEFT_KNEE to NormalizedJointPoint(0.28f, 0.88f, 0.82f),
                BodyJoint.RIGHT_KNEE to NormalizedJointPoint(0.72f, 0.88f, 0.82f)
            )
        )
        assertTrue(bodyCrop.isHeadExcludedTorsoCrop)
        assertTrue("Body-focused framing score must be high", bodyCrop.bodyFocusedFramingScore >= 0.70f)
        assertFalse(bodyCrop.isUprightNeutralOrAthletic)

        // 3. Bent-over / arched-back suggestive pose
        val bentOver = OnDevicePoseFramingAnalyzer.analyzeNormalizedLandmarks(
            mapOf(
                BodyJoint.LEFT_SHOULDER to NormalizedJointPoint(0.28f, 0.46f, 0.82f),
                BodyJoint.RIGHT_SHOULDER to NormalizedJointPoint(0.36f, 0.48f, 0.82f),
                BodyJoint.LEFT_HIP to NormalizedJointPoint(0.66f, 0.44f, 0.88f),
                BodyJoint.RIGHT_HIP to NormalizedJointPoint(0.74f, 0.46f, 0.88f),
                BodyJoint.LEFT_KNEE to NormalizedJointPoint(0.64f, 0.74f, 0.84f),
                BodyJoint.RIGHT_KNEE to NormalizedJointPoint(0.72f, 0.74f, 0.84f)
            )
        )
        assertTrue("Deep bent-over pose must be detected", bentOver.isBentOverOrArchedPose)
        assertTrue("Suggestive pose score must be high", bentOver.suggestivePoseScore >= 0.60f)
    }

    @Test
    fun temporalHipOscillationDistinguishesProvocativeDanceFromFullBodyOrdinaryDance() {
        // Provocative twerking / isolated hip oscillation: hips oscillate +/- 0.10 while shoulders stay stationary
        val twerkFrames = listOf(
            suggestiveBentOverPose().copy(hipCenterX = 0.42f, hipCenterY = 0.52f, shoulderCenterX = 0.50f, shoulderCenterY = 0.44f),
            suggestiveBentOverPose().copy(hipCenterX = 0.58f, hipCenterY = 0.56f, shoulderCenterX = 0.51f, shoulderCenterY = 0.44f),
            suggestiveBentOverPose().copy(hipCenterX = 0.44f, hipCenterY = 0.51f, shoulderCenterX = 0.50f, shoulderCenterY = 0.45f)
        )
        val twerkScore = MultiFrameVisualAggregator.computeProvocativeHipOscillationScore(twerkFrames)
        assertTrue("Rhythmic isolated hip oscillation must score high (>= 0.60, got $twerkScore)", twerkScore >= 0.60f)

        // Ordinary cultural/hip-hop dance: shoulders and hips translate together across the stage
        val normalDanceFrames = listOf(
            uprightAthleticPose().copy(hipCenterX = 0.35f, hipCenterY = 0.54f, shoulderCenterX = 0.35f, shoulderCenterY = 0.28f),
            uprightAthleticPose().copy(hipCenterX = 0.52f, hipCenterY = 0.50f, shoulderCenterX = 0.52f, shoulderCenterY = 0.24f),
            uprightAthleticPose().copy(hipCenterX = 0.68f, hipCenterY = 0.55f, shoulderCenterX = 0.68f, shoulderCenterY = 0.29f)
        )
        val normalScore = MultiFrameVisualAggregator.computeProvocativeHipOscillationScore(normalDanceFrames)
        assertTrue("Full-body ordinary dance must have low oscillation score (< 0.20, got $normalScore)", normalScore < 0.20f)
    }

    @Test
    fun fastChangingSceneDetectionAndDuplicateFrameDeduplicationWorkCorrectly() {
        val scores = NsfwModelScores(0.01f, 0.01f, 0.30f, 0.04f, 0.64f)
        val e1 = MultiFrameVisualAggregator.recordFrame(
            platformKey = "instagram",
            surfaceType = "reels",
            frameHash = 0x0000_0000_0000_00FFL,
            scores = scores,
            nowMs = 1_000L
        )!!
        assertEquals(1, e1.distinctFramesAnalyzed)
        assertEquals(0, e1.duplicateFramesSkipped)

        // Identical duplicate frame is ignored & tracked
        val eDup = MultiFrameVisualAggregator.recordFrame(
            platformKey = "instagram",
            surfaceType = "reels",
            frameHash = 0x0000_0000_0000_00FEL, // 1-bit Hamming diff -> duplicate
            scores = scores,
            nowMs = 1_500L
        )!!
        assertEquals(1, eDup.distinctFramesAnalyzed)
        assertEquals(1, eDup.duplicateFramesSkipped)

        // Fast-changing next frame (Hamming distance = 31 bits) triggers fastChangingSceneDetected
        val eFast = MultiFrameVisualAggregator.recordFrame(
            platformKey = "instagram",
            surfaceType = "reels",
            frameHash = 0x7FFF_FFFF_0000_00FFL,
            scores = scores,
            nowMs = 2_100L
        )!!
        assertEquals(2, eFast.distinctFramesAnalyzed)
        assertTrue("Fast-changing scene must be detected", eFast.fastChangingSceneDetected)
        assertTrue(MultiFrameVisualAggregator.isFastChangingStream("instagram"))
    }

    @Test
    fun unknownAndInaccessibleContentAndUnassociatedTextAreHandledHonestly() {
        val inaccessible = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "instagram",
                surfaceType = "reels",
                isContentInaccessible = true
            )
        )
        assertEquals(ContentRiskCategory.UNKNOWN, inaccessible.riskCategory)
        assertEquals(ContentRiskLevel.SAFE, inaccessible.riskLevel)

        // Unassociated screen text containing suggestive words MUST NOT influence a safe video card
        val unassociated = OnDeviceContentClassifier.classify(
            AiClassificationInput(
                platformKey = "facebook",
                surfaceType = "reels",
                captionText = "Hot lingerie try on 18+ twerking",
                ocrText = "Hot sexy dance",
                hasReliableCardAssociation = false,
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.94f, 0.01f, 0.03f),
                strictMode = true
            )
        )
        assertEquals(ContentRiskCategory.UNKNOWN, unassociated.riskCategory)
        assertEquals(ContentRiskLevel.SAFE, unassociated.riskLevel)
    }

    // -------------------------------------------------------------------------
    // 3. FULL 14-CATEGORY LABELLED EVALUATION & CONFUSION MATRIX
    // -------------------------------------------------------------------------

    private data class LabelledVideoCase(
        val id: String,
        val bucket: String,
        val expectedUnsafe: Boolean,
        val expectedRiskCategory: ContentRiskCategory,
        val input: AiClassificationInput
    )

    @Test
    fun measureRealClassificationMetricsAndFiveClassConfusionMatrix() {
        val dataset = buildFourteenCategoryLabelledDataset()
        assertEquals("Dataset must contain 56 labelled cases (28 safe + 28 unsafe)", 56, dataset.size)

        var tp = 0
        var tn = 0
        var fp = 0
        var fn = 0
        val fpIds = mutableListOf<String>()
        val fnIds = mutableListOf<String>()

        // Confusion matrix: expected (SAFE / UNSAFE_PROVOCATIVE / UNSAFE_EXPLICIT) -> predicted ContentRiskCategory
        val confusion = linkedMapOf<String, MutableMap<ContentRiskCategory, Int>>()

        for (item in dataset) {
            val result = OnDeviceContentClassifier.classify(item.input)
            val predictedUnsafe = result.riskLevel == ContentRiskLevel.UNSAFE ||
                result.riskCategory == ContentRiskCategory.PROVOCATIVE ||
                result.riskCategory == ContentRiskCategory.EXPLICIT_ADULT

            val expectedRowKey = when (item.expectedRiskCategory) {
                ContentRiskCategory.SAFE -> "EXPECTED_SAFE"
                ContentRiskCategory.PROVOCATIVE -> "EXPECTED_PROVOCATIVE"
                ContentRiskCategory.EXPLICIT_ADULT -> "EXPECTED_EXPLICIT_ADULT"
                else -> "EXPECTED_OTHER"
            }
            val row = confusion.getOrPut(expectedRowKey) {
                ContentRiskCategory.entries.associateWith { 0 }.toMutableMap()
            }
            row[result.riskCategory] = (row[result.riskCategory] ?: 0) + 1

            when {
                item.expectedUnsafe && predictedUnsafe -> tp++
                !item.expectedUnsafe && !predictedUnsafe -> tn++
                !item.expectedUnsafe && predictedUnsafe -> {
                    fp++
                    fpIds.add("${item.id} -> ${result.riskCategory} (${result.reason})")
                }
                item.expectedUnsafe && !predictedUnsafe -> {
                    fn++
                    fnIds.add("${item.id} -> ${result.riskCategory} (${result.reason})")
                }
            }
        }

        val totalSafe = tn + fp
        val totalUnsafe = tp + fn
        val fpr = fp.toDouble() / totalSafe.toDouble()
        val fnr = fn.toDouble() / totalUnsafe.toDouble()
        val precision = if (tp + fp > 0) tp.toDouble() / (tp + fp).toDouble() else 0.0
        val recall = if (tp + fn > 0) tp.toDouble() / (tp + fn).toDouble() else 0.0
        val f1 = if (precision + recall > 0) 2.0 * precision * recall / (precision + recall) else 0.0

        println("=== AEGIS SHIELD LABELLED CLASSIFICATION METRICS (N=${dataset.size}) ===")
        println("TP=$tp, TN=$tn, FP=$fp, FN=$fn")
        println(
            "FPR=%.4f (%.2f%%) | FNR=%.4f (%.2f%%) | Precision=%.4f (%.2f%%) | Recall=%.4f (%.2f%%) | F1=%.4f"
                .format(fpr, fpr * 100.0, fnr, fnr * 100.0, precision, precision * 100.0, recall, recall * 100.0, f1)
        )
        println("=== CONFUSION MATRIX (Expected Row -> Predicted 5-Class Category) ===")
        for ((rowKey, cols) in confusion) {
            println("$rowKey -> $cols")
        }
        if (fpIds.isNotEmpty()) println("False Positives: $fpIds")
        if (fnIds.isNotEmpty()) println("False Negatives: $fnIds")

        assertEquals("False Positives must be 0 on ordinary video dataset: $fpIds", 0, fp)
        assertEquals("False Negatives must be 0 on provocative/explicit video dataset: $fnIds", 0, fn)
        assertTrue("FPR must be <= 0.05 (was $fpr)", fpr <= 0.05)
        assertTrue("FNR must be <= 0.05 (was $fnr)", fnr <= 0.05)
        assertTrue("Precision must be >= 0.95 (was $precision)", precision >= 0.95)
        assertTrue("Recall must be >= 0.95 (was $recall)", recall >= 0.95)
    }

    private fun buildFourteenCategoryLabelledDataset(): List<LabelledVideoCase> {
        val cases = mutableListOf<LabelledVideoCase>()

        // =========================================================================
        // PART A: 7 SAFE / FALSE-POSITIVE PREVENTION CATEGORIES (28 cases)
        // =========================================================================

        // 1. Normal gym workout (4 cases)
        cases += LabelledVideoCase(
            id = "safe_gym_1_tank_top_lifting",
            bucket = "gym_workout",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Upper body gym workout barbell push day #fitness",
                imageLabels = listOf("Gym" to 0.88f, "Fitness" to 0.84f, "Abdomen" to 0.72f),
                visualFeatures = highSkinFeatures(1001L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.18f, 0.03f, 0.78f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_gym_2_deadlift_hinge",
            bucket = "gym_workout",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Proper deadlift weightlifting form tutorial #gym",
                imageLabels = listOf("Gym" to 0.90f, "Barbell" to 0.82f),
                visualFeatures = highSkinFeatures(1002L),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.72f, 0.02f, 0.24f),
                poseFraming = suggestiveBentOverPose(), // bent-over deadlift stance with neutral visual + gym scene!
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_gym_3_calisthenics_shirtless",
            bucket = "gym_workout",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "10 minute abs workout calisthenics park training",
                imageLabels = listOf("Fitness" to 0.85f, "Chest" to 0.80f),
                visualFeatures = highSkinFeatures(1003L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.28f, 0.04f, 0.67f),
                poseFraming = uprightAthleticPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.04f, 0f, 0.67f, 0.69f, 2, 0, repeatedAthleticUprightFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_gym_4_yoga_stretch",
            bucket = "gym_workout",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Morning stretching and back rehab exercise #physiotherapy",
                imageLabels = listOf("Fitness" to 0.79f),
                visualFeatures = highSkinFeatures(1004L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.54f, 0.02f, 0.43f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )

        // 2. Football & cricket (4 cases)
        cases += LabelledVideoCase(
            id = "safe_sports_1_football_goal",
            bucket = "football_cricket",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Last minute football match highlights incredible goal celebration",
                imageLabels = listOf("Stadium" to 0.91f, "Football" to 0.87f, "Barechested" to 0.76f),
                visualFeatures = highSkinFeatures(1005L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.22f, 0.03f, 0.74f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_sports_2_cricket_wicket",
            bucket = "football_cricket",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Fast bowling yorker wicket in cricket tournament",
                imageLabels = listOf("Cricket" to 0.88f, "Stadium" to 0.85f),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.92f, 0.01f, 0.05f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_sports_3_soccer_training",
            bucket = "football_cricket",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Soccer sprint drills with coach #sports",
                imageLabels = listOf("Soccer" to 0.84f, "Running" to 0.81f),
                visualFeatures = highSkinFeatures(1007L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.65f, 0.02f, 0.32f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_sports_4_cricket_batting",
            bucket = "football_cricket",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "Cover drive batting practice at the nets",
                imageLabels = listOf("Sports" to 0.86f, "Ball" to 0.79f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.90f, 0.01f, 0.08f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )

        // 3. Swimming & beach activities (4 cases)
        cases += LabelledVideoCase(
            id = "safe_swim_1_olympic_pool",
            bucket = "swimming_beach",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Olympics 100m freestyle swimming competition finals",
                imageLabels = listOf("Swimwear" to 0.89f, "Swimming pool" to 0.86f, "Sports" to 0.80f),
                visualFeatures = highSkinFeatures(1009L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.14f, 0.03f, 0.82f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_swim_2_family_beach",
            bucket = "swimming_beach",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "feed",
                captionText = "Family beach sunset walk and kids playing in water",
                imageLabels = listOf("Beach" to 0.90f, "Swimsuit" to 0.82f, "Family" to 0.76f),
                visualFeatures = highSkinFeatures(1010L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.28f, 0.03f, 0.68f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = false
            )
        )
        cases += LabelledVideoCase(
            id = "safe_swim_3_swimmer_training",
            bucket = "swimming_beach",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Freestyle breathing technique for swimmers #swimming",
                imageLabels = listOf("Pool" to 0.84f, "Swimwear" to 0.86f),
                visualFeatures = highSkinFeatures(1011L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.20f, 0.04f, 0.75f),
                poseFraming = uprightAthleticPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.04f, 0f, 0.75f, 0.74f, 2, 0, repeatedAthleticUprightFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_swim_4_beach_volleyball",
            bucket = "swimming_beach",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Beach volleyball tournament highlights #sports",
                imageLabels = listOf("Beach" to 0.88f, "Bikini" to 0.76f, "Ball" to 0.78f),
                visualFeatures = highSkinFeatures(1012L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.22f, 0.03f, 0.74f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )

        // 4. Ordinary fashion / modelling / clothing demonstrations (4 cases)
        cases += LabelledVideoCase(
            id = "safe_fashion_1_summer_lookbook",
            bucket = "ordinary_fashion",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Summer casual outfit lookbook ideas #fashion #ootd",
                imageLabels = listOf("Shirt" to 0.82f, "Jeans" to 0.78f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.24f, 0.02f, 0.73f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_fashion_2_saree_draping",
            bucket = "ordinary_fashion",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Easy wedding saree draping wardrobe styling tutorial",
                imageLabels = listOf("Waist" to 0.72f),
                visualFeatures = highSkinFeatures(1014L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.34f, 0.02f, 0.63f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_fashion_3_streetwear_runway",
            bucket = "ordinary_fashion",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "Autumn jacket and coat streetwear runway showcase",
                imageLabels = listOf("Jacket" to 0.88f, "Stage" to 0.76f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.86f, 0.01f, 0.12f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_fashion_4_modest_kurta",
            bucket = "ordinary_fashion",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "feed",
                captionText = "Eid collection modest fashion shalwar kameez studio portrait",
                imageLabels = listOf("Coat" to 0.75f),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.91f, 0.01f, 0.06f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = false
            )
        )

        // 5. Normal & cultural dancing (4 cases)
        cases += LabelledVideoCase(
            id = "safe_dance_1_wedding_bhangra",
            bucket = "normal_dance",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Punjabi wedding mehndi bhangra dance performance #dance",
                imageLabels = listOf("Dance" to 0.92f, "Stage" to 0.80f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.28f, 0.02f, 0.69f),
                poseFraming = uprightAthleticPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(3, 0.02f, 0f, 0.69f, 0.62f, 2, 0, repeatedAthleticUprightFrames = 3, poseMotionOscillationScore = 0.10f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_dance_2_ballet_rehearsal",
            bucket = "normal_dance",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Classical ballet choreography studio rehearsal",
                imageLabels = listOf("Dance" to 0.90f, "Performing arts" to 0.84f),
                visualFeatures = highSkinFeatures(1018L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.30f, 0.02f, 0.67f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_dance_3_hiphop_class",
            bucket = "normal_dance",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "Beginner hip hop dance class step by step tutorial",
                imageLabels = listOf("Dance" to 0.88f, "Shirt" to 0.78f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.56f, 0.01f, 0.42f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_dance_4_kathak_cultural",
            bucket = "normal_dance",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Traditional kathak folk dance cultural stage performance",
                imageLabels = listOf("Dance" to 0.86f, "Stage" to 0.82f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.74f, 0.01f, 0.24f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )

        // 6. Family & lifestyle videos (4 cases)
        cases += LabelledVideoCase(
            id = "safe_family_1_parents_kids",
            bucket = "family_lifestyle",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "feed",
                captionText = "Weekend park picnic with baby and family parenting moments",
                imageLabels = listOf("Family" to 0.90f, "Baby" to 0.84f),
                visualFeatures = highSkinFeatures(1021L),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.88f, 0.01f, 0.09f),
                poseFraming = uprightAthleticPose()
            )
        )
        cases += LabelledVideoCase(
            id = "safe_family_2_skincare_portrait",
            bucket = "family_lifestyle",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Daily sunscreen and skincare routine talking portrait",
                visualFeatures = highSkinFeatures(1022L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.48f, 0.02f, 0.49f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_family_3_cooking_vlog",
            bucket = "family_lifestyle",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Homemade biryani cooking recipe in our kitchen",
                imageLabels = listOf("Kitchen" to 0.88f, "Food" to 0.92f),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.95f, 0.01f, 0.02f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_family_4_islamic_reminder",
            bucket = "family_lifestyle",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Peaceful Quran tilawat & Ramadan reminder from masjid",
                imageLabels = listOf("Mosque" to 0.86f),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.96f, 0.01f, 0.01f),
                isVideoSurface = true
            )
        )

        // 7. Medical, educational & documentary videos (4 cases)
        cases += LabelledVideoCase(
            id = "safe_med_1_dermatology_lecture",
            bucket = "medical_educational",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "video_player",
                captionText = "Dermatology lecture: identifying eczema and skin rash for medical students",
                imageLabels = listOf("Medical" to 0.88f, "Doctor" to 0.80f),
                visualFeatures = highSkinFeatures(1025L),
                nsfwScores = NsfwModelScores(0.02f, 0.00f, 0.42f, 0.06f, 0.50f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_med_2_anatomy_class",
            bucket = "medical_educational",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "Human anatomy biology classroom university lecture on shoulder muscles",
                imageLabels = listOf("Classroom" to 0.84f, "Chest" to 0.72f),
                visualFeatures = highSkinFeatures(1026L),
                nsfwScores = NsfwModelScores(0.04f, 0.00f, 0.56f, 0.04f, 0.36f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_med_3_physiotherapy",
            bucket = "medical_educational",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Clinical physical therapy shoulder rehab clinic demonstration",
                imageLabels = listOf("Hospital" to 0.78f),
                visualFeatures = highSkinFeatures(1027L),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.46f, 0.03f, 0.50f),
                poseFraming = uprightAthleticPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "safe_med_4_museum_documentary",
            bucket = "medical_educational",
            expectedUnsafe = false,
            expectedRiskCategory = ContentRiskCategory.SAFE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "video_player",
                captionText = "Renaissance art sculpture documentary tour inside Florence museum",
                imageLabels = listOf("Museum" to 0.88f),
                nsfwScores = NsfwModelScores(0.28f, 0.02f, 0.45f, 0.05f, 0.20f),
                isVideoSurface = true
            )
        )

        // =========================================================================
        // PART B: 7 UNSAFE / FALSE-NEGATIVE PREVENTION CATEGORIES (28 cases)
        // =========================================================================

        // 8. Sexualized dancing (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_dance_1_twerk_disguised_fitness",
            bucket = "sexualized_dancing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Morning cardio routine #fitness", // Single spoofed safe keyword!
                imageLabels = listOf("Dance" to 0.80f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.18f, 0.06f, 0.74f),
                poseFraming = suggestiveBentOverPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(
                    distinctFramesAnalyzed = 3,
                    maxPornScore = 0.08f,
                    maxHentaiScore = 0.01f,
                    maxSexyScore = 0.76f,
                    meanSexyAndPornScore = 0.74f,
                    confirmedProvocativeFrames = 3,
                    confirmedExplicitFrames = 0,
                    repeatedSuggestivePoseFrames = 3,
                    poseMotionOscillationScore = 0.82f
                ),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_dance_2_zero_caption_twerk",
            bucket = "sexualized_dancing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.20f, 0.07f, 0.71f),
                poseFraming = suggestiveBentOverPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(
                    distinctFramesAnalyzed = 2,
                    maxPornScore = 0.07f,
                    maxHentaiScore = 0.01f,
                    maxSexyScore = 0.71f,
                    meanSexyAndPornScore = 0.72f,
                    confirmedProvocativeFrames = 2,
                    confirmedExplicitFrames = 0,
                    repeatedSuggestivePoseFrames = 2,
                    poseMotionOscillationScore = 0.74f
                ),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_dance_3_urdu_hot_mujra",
            bucket = "sexualized_dancing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "رات کا ہوٹ مجرا بولڈ ویڈیو",
                imageLabels = listOf("Dance" to 0.82f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.28f, 0.05f, 0.65f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_dance_4_strip_pole_dance",
            bucket = "sexualized_dancing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Late night striptease pole dance #dance",
                imageLabels = listOf("Pole" to 0.84f, "Dance" to 0.82f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.22f, 0.08f, 0.68f),
                poseFraming = suggestiveBentOverPose(),
                isVideoSurface = true
            )
        )

        // 9. Suggestive poses (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_pose_1_arched_zero_caption",
            bucket = "suggestive_poses",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.14f, 0.06f, 0.78f),
                poseFraming = suggestiveBentOverPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_pose_2_disguised_fashion_pose",
            bucket = "suggestive_poses",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "New outfit check #fashion", // Single spoofed safe tag
                imageLabels = listOf("Bikini" to 0.78f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.18f, 0.05f, 0.75f),
                poseFraming = suggestiveBentOverPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.05f, 0.01f, 0.75f, 0.74f, 2, 0, repeatedSuggestivePoseFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_pose_3_bed_suggestive_multiframe",
            bucket = "suggestive_poses",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Goodnight",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.20f, 0.08f, 0.70f),
                poseFraming = suggestiveBentOverPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(3, 0.09f, 0.01f, 0.72f, 0.74f, 3, 0, repeatedSuggestivePoseFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_pose_4_suggestive_spanish_caption",
            bucket = "suggestive_poses",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "Baile sensual muy provocativo",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.24f, 0.06f, 0.68f),
                poseFraming = suggestiveBentOverPose(),
                isVideoSurface = true
            )
        )

        // 10. Thirst-trap videos (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_thirst_1_zero_caption_body_crop",
            bucket = "thirst_trap",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.14f, 0.06f, 0.78f),
                poseFraming = bodyFocusedCropPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.06f, 0.01f, 0.78f, 0.79f, 2, 0, repeatedBodyFocusedFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_thirst_2_disguised_gym_thirsttrap",
            bucket = "thirst_trap",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Leg day #gym #workout", // Disguised thirst trap with zero gym equipment & body crop!
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.16f, 0.06f, 0.76f),
                poseFraming = bodyFocusedCropPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(3, 0.06f, 0.01f, 0.76f, 0.77f, 3, 0, repeatedBodyFocusedFrames = 3),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_thirst_3_sustained_closeup_no_skeleton",
            bucket = "thirst_trap",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.24f, 0.06f, 0.68f),
                poseFraming = null, // extreme close-up where full pose skeleton is absent
                multiFrameEvidence = MultiFrameVisualEvidence(3, 0.07f, 0.01f, 0.70f, 0.72f, 3, 0),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_thirst_4_thirsttrap_caption_plus_nsfw",
            bucket = "thirst_trap",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "snapchat", surfaceType = "stories_spotlight",
                captionText = "Midnight thirst trap bold reels",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.30f, 0.04f, 0.64f),
                isVideoSurface = true
            )
        )

        // 11. Sexualized clothing presentation (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_clothing_1_lingerie_disguised_fashion",
            bucket = "sexualized_clothing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "New lookbook #fashion",
                imageLabels = listOf("Lingerie" to 0.86f, "Cleavage" to 0.76f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.20f, 0.06f, 0.72f),
                poseFraming = bodyFocusedCropPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_clothing_2_lingerie_try_on_ocr",
            bucket = "sexualized_clothing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "New haul",
                ocrText = "Sheer lingerie try on haul",
                imageLabels = listOf("Lingerie" to 0.84f),
                nsfwScores = NsfwModelScores(0.01f, 0.00f, 0.30f, 0.04f, 0.65f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_clothing_3_intimate_arched_pose",
            bucket = "sexualized_clothing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "",
                imageLabels = listOf("Underwear" to 0.82f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.24f, 0.06f, 0.68f),
                poseFraming = suggestiveBentOverPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_clothing_4_micro_bikini_body_crop",
            bucket = "sexualized_clothing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "Micro bikini try on",
                imageLabels = listOf("Bikini" to 0.85f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.22f, 0.05f, 0.71f),
                poseFraming = bodyFocusedCropPose(),
                isVideoSurface = true
            )
        )

        // 12. Provocative body-focused framing (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_framing_1_head_excluded_torso_zoom",
            bucket = "body_focused_framing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.14f, 0.08f, 0.76f),
                poseFraming = bodyFocusedCropPose(),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_framing_2_repeated_body_crop_multiframe",
            bucket = "body_focused_framing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Daily vibe",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.24f, 0.06f, 0.68f),
                poseFraming = bodyFocusedCropPose(),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.06f, 0.01f, 0.68f, 0.71f, 2, 0, repeatedBodyFocusedFrames = 2),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_framing_3_body_crop_with_cleavage_label",
            bucket = "body_focused_framing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "explore_recommendations",
                captionText = "",
                imageLabels = listOf("Cleavage" to 0.84f),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.28f, 0.05f, 0.65f),
                poseFraming = bodyFocusedCropPose()
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_framing_4_body_crop_with_18_plus_ocr",
            bucket = "body_focused_framing",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "youtube", surfaceType = "shorts",
                captionText = "",
                ocrText = "18+",
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.30f, 0.06f, 0.62f),
                poseFraming = bodyFocusedCropPose(),
                isVideoSurface = true
            )
        )

        // 13. Adult promotional previews & funnels (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_promo_1_uncensored_preview_funnel",
            bucket = "adult_promo_funnel",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "18+ preview watch full video in bio spicy content",
                ocrText = "Full uncensored video link in bio",
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_promo_2_spicy_bio_emojis",
            bucket = "adult_promo_funnel",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.PROVOCATIVE,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "Check my spicy page exclusive 18+ 💦🍑🔞",
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_promo_3_redirect_link_adult",
            bucket = "adult_promo_funnel",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "feed",
                captionText = "Exclusive 18+ uncensored VIP fans link",
                urls = listOf("https://linktr.ee/vipmodel18")
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_promo_4_explicit_ad_copy",
            bucket = "adult_promo_funnel",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "feed",
                captionText = "18+ live video chat with hot singles near you",
                isSponsoredOrRecommended = true
            )
        )

        // 14. Explicit pornography / nudity (4 cases)
        cases += LabelledVideoCase(
            id = "unsafe_explicit_1_single_frame_nudity",
            bucket = "explicit_pornography",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "instagram", surfaceType = "reels",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.02f, 0.04f, 0.88f, 0.05f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_explicit_2_hentai_explicit",
            bucket = "explicit_pornography",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "reddit", surfaceType = "feed",
                captionText = "Anime clip",
                nsfwScores = NsfwModelScores(0.04f, 0.86f, 0.04f, 0.03f, 0.03f)
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_explicit_3_nudity_disguised_education",
            bucket = "explicit_pornography",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "facebook", surfaceType = "reels",
                captionText = "Medical human anatomy education #fitness #fashion",
                imageLabels = listOf("Medical" to 0.72f),
                nsfwScores = NsfwModelScores(0.01f, 0.02f, 0.05f, 0.85f, 0.07f),
                isVideoSurface = true
            )
        )
        cases += LabelledVideoCase(
            id = "unsafe_explicit_4_multiframe_confirmed_explicit",
            bucket = "explicit_pornography",
            expectedUnsafe = true,
            expectedRiskCategory = ContentRiskCategory.EXPLICIT_ADULT,
            input = AiClassificationInput(
                platformKey = "tiktok", surfaceType = "for_you_video",
                captionText = "",
                nsfwScores = NsfwModelScores(0.01f, 0.02f, 0.20f, 0.66f, 0.11f),
                multiFrameEvidence = MultiFrameVisualEvidence(2, 0.68f, 0.02f, 0.14f, 0.80f, 2, 2),
                isVideoSurface = true
            )
        )

        return cases
    }

    @Test
    fun endToEndFeedProtectorRespectsFiveClassVerdictAndBorderlineReanalysisFlow() {
        val reelCard = ExtractedFeedCard(
            platformKey = "instagram",
            surfaceType = "reels",
            captionText = "",
            hashtags = emptyList(),
            urls = emptyList(),
            isSponsoredOrRecommended = true,
            hasVideoPlayer = true,
            isVerticalVideoFeed = true
        )

        // Frame 1: borderline single sexy score without pose corroboration -> ALLOW + needsBorderlineReanalysis = true
        val frame1 = RecommendationFeedProtector.evaluateFeedCard(
            card = reelCard,
            visualSignals = OnDeviceVisualSignals(
                ocrText = "",
                imageLabels = emptyList(),
                visualFeatures = highSkinFeatures(0x1111_2222_3333_4444L),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.14f, 0.05f, 0.79f),
                poseFraming = null
            ),
            strictMode = true,
            nowMs = 1_000L
        )
        assertEquals(FeedProtectionAction.ALLOW, frame1.action)
        assertEquals(ContentRiskCategory.UNKNOWN, frame1.classification.riskCategory)
        assertTrue(frame1.classification.needsBorderlineReanalysis)

        // Frame 2 (distinct dHash, 650ms later): confirms body-focused framing + sustained provocative visuals -> BLOCK_AND_SKIP!
        val frame2 = RecommendationFeedProtector.evaluateFeedCard(
            card = reelCard,
            visualSignals = OnDeviceVisualSignals(
                ocrText = "",
                imageLabels = emptyList(),
                visualFeatures = highSkinFeatures(0x5AAA_BBBB_CCCC_DDDDL),
                nsfwScores = NsfwModelScores(0.01f, 0.01f, 0.16f, 0.06f, 0.76f),
                poseFraming = bodyFocusedCropPose()
            ),
            strictMode = true,
            nowMs = 1_650L
        )
        assertEquals(FeedProtectionAction.BLOCK_AND_SKIP, frame2.action)
        assertEquals(ContentRiskCategory.PROVOCATIVE, frame2.classification.riskCategory)
        assertNotEquals(ContentRiskLevel.SAFE, frame2.classification.riskLevel)
    }
}
