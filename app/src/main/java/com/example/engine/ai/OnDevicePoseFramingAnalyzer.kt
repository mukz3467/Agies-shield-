package com.example.engine.ai

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure-JVM landmark enum for deterministic offline pose & camera-framing geometry tests.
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
 * Offline on-device Pose & Camera-Framing analyzer powered by Google ML Kit Base Pose Detection
 * (`com.google.mlkit:pose-detection`, bundled BlazePose Lite CPU model — zero cloud uploads,
 * 4 GB RAM safe).
 *
 * Purpose:
 * - Complements the static MobileNetV2 NSFW CNN so Aegis Shield can distinguish:
 *   1. Ordinary upright / athletic / portrait / cultural-dance framing (face + upright torso visible),
 *   2. Body-focused camera framing (head/face excluded or edge-clipped while torso/hips fill frame),
 *   3. Suggestive / bent-over / arched-back / rear-facing hip-dominant poses.
 * - Exposes hip & shoulder center coordinates per frame so [MultiFrameVisualAggregator] can measure
 *   rhythmic hip oscillation vs full-body athletic/cultural dance movement across distinct frames.
 * - Pose geometry NEVER triggers blocking on its own; it only corroborates or dampens other signals.
 */
class OnDevicePoseFramingAnalyzer : AutoCloseable {

    @Volatile
    private var detector: PoseDetector? = null

    @Volatile
    private var permanentlyUnavailable = false

    private fun ensureDetector(): PoseDetector? {
        if (permanentlyUnavailable) return null
        detector?.let { return it }
        return synchronized(this) {
            if (permanentlyUnavailable) return@synchronized null
            detector ?: runCatching {
                val options = PoseDetectorOptions.Builder()
                    .setDetectorMode(PoseDetectorOptions.SINGLE_IMAGE_MODE)
                    .build()
                PoseDetection.getClient(options)
            }.onFailure { err ->
                Log.w(TAG, "ML Kit Pose Detector unavailable on this device", err)
                permanentlyUnavailable = true
            }.getOrNull()?.also { detector = it }
        }
    }

    /**
     * Runs offline BlazePose Lite inference on a downscaled software [bitmap] and converts the
     * detected body landmarks into [PoseFramingSignals].
     * Returns `null` if pose detection is unavailable or failed (never fabricates signals).
     */
    suspend fun analyzeBitmap(bitmap: Bitmap): PoseFramingSignals? {
        if (bitmap.isRecycled || bitmap.width < 32 || bitmap.height < 32) return null
        val client = ensureDetector() ?: return null
        return runCatching {
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            val pose = client.process(inputImage).awaitOrThrow()
            extractSignalsFromPose(pose, bitmap.width.toFloat(), bitmap.height.toFloat())
        }.onFailure { err ->
            Log.w(TAG, "On-device pose detection inference failed", err)
        }.getOrNull()
    }

    fun releaseForMemoryPressure() {
        synchronized(this) {
            runCatching { detector?.close() }
            detector = null
        }
    }

    override fun close() {
        releaseForMemoryPressure()
    }

    private fun extractSignalsFromPose(pose: Pose, width: Float, height: Float): PoseFramingSignals {
        if (width <= 0f || height <= 0f) {
            return PoseFramingSignals(personDetected = false, isPoseDetectorActive = true)
        }
        val mapped = HashMap<BodyJoint, NormalizedJointPoint>(16)

        fun mapLandmark(joint: BodyJoint, type: Int) {
            val lm = pose.getPoseLandmark(type) ?: return
            val conf = lm.inFrameLikelihood.coerceIn(0f, 1f)
            if (conf < 0.25f) return
            mapped[joint] = NormalizedJointPoint(
                x = (lm.position.x / width).coerceIn(-0.15f, 1.15f),
                y = (lm.position.y / height).coerceIn(-0.15f, 1.15f),
                confidence = conf
            )
        }

        mapLandmark(BodyJoint.NOSE, PoseLandmark.NOSE)
        mapLandmark(BodyJoint.LEFT_EYE, PoseLandmark.LEFT_EYE)
        mapLandmark(BodyJoint.RIGHT_EYE, PoseLandmark.RIGHT_EYE)
        mapLandmark(BodyJoint.LEFT_SHOULDER, PoseLandmark.LEFT_SHOULDER)
        mapLandmark(BodyJoint.RIGHT_SHOULDER, PoseLandmark.RIGHT_SHOULDER)
        mapLandmark(BodyJoint.LEFT_ELBOW, PoseLandmark.LEFT_ELBOW)
        mapLandmark(BodyJoint.RIGHT_ELBOW, PoseLandmark.RIGHT_ELBOW)
        mapLandmark(BodyJoint.LEFT_HIP, PoseLandmark.LEFT_HIP)
        mapLandmark(BodyJoint.RIGHT_HIP, PoseLandmark.RIGHT_HIP)
        mapLandmark(BodyJoint.LEFT_KNEE, PoseLandmark.LEFT_KNEE)
        mapLandmark(BodyJoint.RIGHT_KNEE, PoseLandmark.RIGHT_KNEE)
        mapLandmark(BodyJoint.LEFT_ANKLE, PoseLandmark.LEFT_ANKLE)
        mapLandmark(BodyJoint.RIGHT_ANKLE, PoseLandmark.RIGHT_ANKLE)

        return analyzeNormalizedLandmarks(mapped)
    }

    private suspend fun <T> Task<T>.awaitOrThrow(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { ex ->
            if (cont.isActive) cont.resumeWith(Result.failure(ex))
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("Pose task cancelled")))
        }
    }

    companion object {
        private const val TAG = "OnDevicePoseFraming"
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
}
