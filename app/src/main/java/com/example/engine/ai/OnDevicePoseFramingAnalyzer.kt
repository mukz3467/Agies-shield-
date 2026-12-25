package com.example.engine.ai

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-JVM landmark enum for deterministic offline pose & camera-framing geometry utilities.
 */
enum class BodyJoint {
    NOSE,
    LEFT_EYE,
    RIGHT_EYE,
    LEFT_SHOULDER,
    RIGHT_SHOULDER,
    LEFT_ELBOW,
    RIGHT_ELBOW,
    LEFT_HIP,
    RIGHT_HIP,
    LEFT_KNEE,
    RIGHT_KNEE,
    LEFT_ANKLE,
    RIGHT_ANKLE
}

/**
 * Normalized `[0..1]` landmark point within the analyzed card/video frame.
 */
data class NormalizedJointPoint(
    val x: Float,
    val y: Float,
    val confidence: Float
)

/**
 * Pure-Kotlin geometric posture/framing helper.
 *
 * Heavy runtime ML Kit BlazePose inference was intentionally removed from the live Accessibility
 * loop to dramatically reduce APK size, RAM usage, and OEM battery kills on 4 GB devices.
 */
object OnDevicePoseFramingAnalyzer {

    private const val MIN_VISIBLE_CONFIDENCE = 0.50f

        /**
         * Pure-JVM geometric interpreter mapping normalized `[0..1]` body landmarks into
         * camera-framing and posture descriptors.
         */
        fun analyzeNormalizedLandmarks(
            landmarks: Map<BodyJoint, NormalizedJointPoint>
        ): PoseFramingSignals {
            val confidentPoints = landmarks.filterValues { it.confidence >= MIN_VISIBLE_CONFIDENCE }
            if (confidentPoints.size < 3) {
                return PoseFramingSignals(
                    personDetected = false,
                    isPoseDetectorActive = true,
                    meanLandmarkConfidence = landmarks.values.map { it.confidence }.average().toFloat().takeIf { !it.isNaN() } ?: 0f
                )
            }

            val nose = confidentPoints[BodyJoint.NOSE]
            val leftEye = confidentPoints[BodyJoint.LEFT_EYE]
            val rightEye = confidentPoints[BodyJoint.RIGHT_EYE]
            val leftShoulder = confidentPoints[BodyJoint.LEFT_SHOULDER]
            val rightShoulder = confidentPoints[BodyJoint.RIGHT_SHOULDER]
            val leftHip = confidentPoints[BodyJoint.LEFT_HIP]
            val rightHip = confidentPoints[BodyJoint.RIGHT_HIP]
            val leftKnee = confidentPoints[BodyJoint.LEFT_KNEE]
            val rightKnee = confidentPoints[BodyJoint.RIGHT_KNEE]
            val leftAnkle = confidentPoints[BodyJoint.LEFT_ANKLE]
            val rightAnkle = confidentPoints[BodyJoint.RIGHT_ANKLE]

            val meanConf = confidentPoints.values.map { it.confidence }.average().toFloat().coerceIn(0f, 1f)

            val facePoints = listOfNotNull(nose, leftEye, rightEye)
            val faceClearlyInFrame = facePoints.any { pt ->
                pt.confidence >= 0.55f && pt.y in 0.05f..0.62f && pt.x in 0.05f..0.95f
            }

            val shoulderPts = listOfNotNull(leftShoulder, rightShoulder)
            val hipPts = listOfNotNull(leftHip, rightHip)
            val kneePts = listOfNotNull(leftKnee, rightKnee)
            val anklePts = listOfNotNull(leftAnkle, rightAnkle)

            val shoulderCenterX = shoulderPts.map { it.x }.average().toFloat().takeIf { !it.isNaN() } ?: 0.5f
            val shoulderCenterY = shoulderPts.map { it.y }.average().toFloat().takeIf { !it.isNaN() } ?: 0.30f
            val hipCenterX = hipPts.map { it.x }.average().toFloat().takeIf { !it.isNaN() } ?: shoulderCenterX
            val hipCenterY = hipPts.map { it.y }.average().toFloat().takeIf { !it.isNaN() } ?: (shoulderCenterY + 0.25f)

            val shoulderWidth = if (leftShoulder != null && rightShoulder != null) {
                abs(rightShoulder.x - leftShoulder.x)
            } else {
                0f
            }
            val hipWidth = if (leftHip != null && rightHip != null) {
                abs(rightHip.x - leftHip.x)
            } else {
                0f
            }

            val torsoVerticalSpan = if (shoulderPts.isNotEmpty() && hipPts.isNotEmpty()) {
                abs(hipCenterY - shoulderCenterY)
            } else {
                0f
            }
            val torsoHorizontalOffset = if (shoulderPts.isNotEmpty() && hipPts.isNotEmpty()) {
                abs(hipCenterX - shoulderCenterX)
            } else {
                0f
            }
            val torsoLength = hypot(torsoHorizontalOffset.toDouble(), torsoVerticalSpan.toDouble()).toFloat()

            // Lower-body span (hips -> knees)
            val lowerBodySpan = if (hipPts.isNotEmpty() && kneePts.isNotEmpty()) {
                val kneeY = kneePts.map { it.y }.average().toFloat()
                abs(kneeY - hipCenterY)
            } else {
                0f
            }

            // Estimate vertical coverage of the torso+hip zone inside the viewport
            val torsoHipPoints = shoulderPts + hipPts + kneePts
            val torsoViewportCoverage = if (torsoHipPoints.size >= 2) {
                val minY = torsoHipPoints.minOf { it.y }.coerceIn(0f, 1f)
                val maxY = torsoHipPoints.maxOf { it.y }.coerceIn(0f, 1f)
                (maxY - minY).coerceIn(0f, 1f)
            } else {
                0f
            }

            // 1. Body-focused camera framing detection:
            // Head/face absent or edge-cropped while hips/torso dominate the center of the viewport,
            // OR extreme close-up of chest/hips filling >55% of frame width/height.
            val hasTorsoOrHipAnchors = hipPts.isNotEmpty() && (shoulderPts.isNotEmpty() || kneePts.isNotEmpty())
            val isHeadExcludedTorsoCrop = !faceClearlyInFrame &&
                hasTorsoOrHipAnchors &&
                (torsoViewportCoverage >= 0.36f || hipWidth >= 0.30f || lowerBodySpan >= 0.24f)

            var bodyFocusedScore = 0f
            if (isHeadExcludedTorsoCrop) {
                bodyFocusedScore += 0.62f
                if (torsoViewportCoverage >= 0.50f) bodyFocusedScore += 0.16f
                if (hipWidth >= 0.36f || (shoulderWidth > 0.05f && hipWidth >= shoulderWidth * 1.15f)) {
                    bodyFocusedScore += 0.14f
                }
            } else if (hasTorsoOrHipAnchors) {
                // Close-up framing where hips/thighs occupy the central hero zone even if face is barely visible
                val hipDominatesShoulders = shoulderWidth > 0.08f && hipWidth >= shoulderWidth * 1.32f && hipWidth >= 0.34f
                val veryCloseTorsoCrop = torsoViewportCoverage >= 0.56f && anklePts.isEmpty() && hipCenterY in 0.42f..0.82f
                if (hipDominatesShoulders) bodyFocusedScore += 0.44f
                if (veryCloseTorsoCrop && !faceClearlyInFrame) bodyFocusedScore += 0.32f
                else if (veryCloseTorsoCrop && (nose?.y ?: 0f) < 0.09f) bodyFocusedScore += 0.28f
            }
            bodyFocusedScore = bodyFocusedScore.coerceIn(0f, 1f)

            // 2. Suggestive / bent-over / arched-back / crouched hip-prominent pose geometry
            val isDeepForwardHingeOrBentOver = shoulderPts.isNotEmpty() && hipPts.isNotEmpty() &&
                torsoLength >= 0.10f &&
                (
                    // Horizontal bent-over / arched stance: hips & shoulders near same vertical level with horizontal offset
                    (torsoVerticalSpan <= torsoLength * 0.52f && torsoHorizontalOffset >= 0.14f) ||
                        // Deep crouched/twerk stance: shoulders drop close to hip plane while knees bend wide
                        (torsoVerticalSpan < 0.13f && kneePts.isNotEmpty() && hipCenterY in 0.35f..0.82f)
                    )

            val isExtremeHipTiltOrArch = shoulderPts.isNotEmpty() && hipPts.isNotEmpty() &&
                torsoVerticalSpan > 0.08f &&
                (torsoHorizontalOffset / torsoVerticalSpan) >= 0.68f &&
                torsoViewportCoverage >= 0.30f

            val isBentOverOrArched = isDeepForwardHingeOrBentOver || isExtremeHipTiltOrArch

            var suggestivePoseScore = 0f
            if (isDeepForwardHingeOrBentOver) suggestivePoseScore += 0.64f
            else if (isExtremeHipTiltOrArch) suggestivePoseScore += 0.52f
            if (isHeadExcludedTorsoCrop && hipPts.isNotEmpty()) suggestivePoseScore += 0.18f
            if (shoulderWidth > 0.06f && hipWidth >= shoulderWidth * 1.30f) suggestivePoseScore += 0.16f
            suggestivePoseScore = suggestivePoseScore.coerceIn(0f, 1f)

            // 3. Ordinary upright / athletic / portrait / full-body stance
            val uprightTorso = shoulderPts.isNotEmpty() && hipPts.isNotEmpty() &&
                (hipCenterY - shoulderCenterY) >= 0.15f &&
                torsoHorizontalOffset <= (hipCenterY - shoulderCenterY) * 0.45f

            val normalPortraitHeadAndShoulders = faceClearlyInFrame &&
                shoulderPts.isNotEmpty() &&
                hipPts.isEmpty() &&
                !isHeadExcludedTorsoCrop

            var athleticUprightScore = 0f
            if (faceClearlyInFrame) athleticUprightScore += 0.36f
            if (uprightTorso) athleticUprightScore += 0.38f
            if (normalPortraitHeadAndShoulders) athleticUprightScore += 0.42f
            if (anklePts.isNotEmpty() && faceClearlyInFrame) athleticUprightScore += 0.18f // Full-body shot (sports/dance/fashion)
            if (isHeadExcludedTorsoCrop || isBentOverOrArched) athleticUprightScore *= 0.25f
            athleticUprightScore = athleticUprightScore.coerceIn(0f, 1f)

            val isUprightNeutralOrAthletic = athleticUprightScore >= 0.65f &&
                !isHeadExcludedTorsoCrop &&
                !isBentOverOrArched

            return PoseFramingSignals(
                personDetected = true,
                isPoseDetectorActive = true,
                bodyFocusedFramingScore = bodyFocusedScore,
                suggestivePoseScore = suggestivePoseScore,
                athleticOrUprightScore = athleticUprightScore,
                isHeadExcludedTorsoCrop = isHeadExcludedTorsoCrop,
                isBentOverOrArchedPose = isBentOverOrArched,
                isUprightNeutralOrAthletic = isUprightNeutralOrAthletic,
                torsoViewportCoverage = torsoViewportCoverage,
                hipCenterX = hipCenterX.coerceIn(0f, 1f),
                hipCenterY = hipCenterY.coerceIn(0f, 1f),
                shoulderCenterX = shoulderCenterX.coerceIn(0f, 1f),
                shoulderCenterY = shoulderCenterY.coerceIn(0f, 1f),
                meanLandmarkConfidence = meanConf
            )
        }
}
