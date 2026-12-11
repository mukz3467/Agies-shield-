package com.example

import com.example.engine.ai.NsfwModelScores
import com.example.engine.video.DeviceVideoAction
import com.example.engine.video.DeviceWideVideoProtector
import com.example.engine.video.LocalVideoLibraryScanner
import com.example.engine.video.SavedVideoVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

class UnifiedVideoRiskRegressionTest {

    @Before
    fun resetPlaybackHistory() {
        DeviceWideVideoProtector.resetPackageHistory()
    }

    private fun scores(
        porn: Float = 0.02f,
        hentai: Float = 0.01f,
        neutral: Float,
        sexy: Float,
        drawings: Float = 0.01f
    ) = NsfwModelScores(
        drawings = drawings,
        hentai = hentai,
        neutral = neutral,
        porn = porn,
        sexy = sexy
    )

    @Test
    fun savedVideoRequiresSustainedSexyEvidenceAcrossDistinctSamples() {
        val sustainedSuggestive = listOf(
            scores(neutral = 0.10f, sexy = 0.86f),
            scores(neutral = 0.09f, sexy = 0.87f),
            scores(neutral = 0.08f, sexy = 0.88f),
            scores(neutral = 0.70f, sexy = 0.20f)
        )

        val result = LocalVideoLibraryScanner.evaluateSampledVideoFrames(sustainedSuggestive)

        assertEquals(SavedVideoVerdict.FLAGGED_EXPLICIT, result.verdict)
        assertEquals(3, result.flaggedFrameCount)
    }

    @Test
    fun sustainedBorderlineSuggestiveFramesAreDetectedAfterThreeDistinctSamples() {
        val borderlineSuggestive = listOf(
            scores(neutral = 0.20f, sexy = 0.79f),
            scores(neutral = 0.19f, sexy = 0.80f),
            scores(neutral = 0.18f, sexy = 0.81f),
            scores(neutral = 0.72f, sexy = 0.18f)
        )

        val result = LocalVideoLibraryScanner.evaluateSampledVideoFrames(borderlineSuggestive)

        assertEquals(SavedVideoVerdict.FLAGGED_EXPLICIT, result.verdict)
        assertEquals(3, result.flaggedFrameCount)
    }

    @Test
    fun oneHighSexyFrameDoesNotFlagAnOtherwiseOrdinarySavedVideo() {
        val oneNoisyFrame = listOf(
            scores(neutral = 0.08f, sexy = 0.90f),
            scores(neutral = 0.78f, sexy = 0.12f),
            scores(neutral = 0.76f, sexy = 0.14f),
            scores(neutral = 0.74f, sexy = 0.16f)
        )

        val result = LocalVideoLibraryScanner.evaluateSampledVideoFrames(oneNoisyFrame)

        assertEquals(SavedVideoVerdict.SAFE, result.verdict)
        assertEquals(0, result.flaggedFrameCount)
    }

    @Test
    fun ordinaryVideoScoresDoNotMeetSustainedSuggestiveThreshold() {
        val ordinaryFrames = listOf(
            scores(neutral = 0.24f, sexy = 0.72f),
            scores(neutral = 0.28f, sexy = 0.68f),
            scores(neutral = 0.31f, sexy = 0.65f),
            scores(neutral = 0.76f, sexy = 0.14f)
        )

        val result = LocalVideoLibraryScanner.evaluateSampledVideoFrames(ordinaryFrames)

        assertEquals(SavedVideoVerdict.SAFE, result.verdict)
    }

    @Test
    fun deviceWidePlaybackBlocksOnlyAfterThreeDistinctStrongSexyFrames() {
        val pkg = "test.devicewide.suggestive"
        val samples = listOf(
            0x0FL to scores(neutral = 0.10f, sexy = 0.86f),
            0xF0L to scores(neutral = 0.09f, sexy = 0.87f),
            0xF00L to scores(neutral = 0.08f, sexy = 0.88f)
        )

        var verdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = pkg,
            frameHash = samples[0].first,
            nsfwScores = samples[0].second
        )
        for (sample in samples.drop(1)) {
            verdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
                packageName = pkg,
                frameHash = sample.first,
                nsfwScores = sample.second
            )
        }

        assertEquals(DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK, verdict.action)
        assertEquals(3, verdict.distinctExplicitFrames)
    }

    @Test
    fun deviceWidePlaybackDoesNotBlockOnOneSexyFrame() {
        val pkg = "test.devicewide.singleframe"
        val verdict = DeviceWideVideoProtector.evaluatePlaybackFrame(
            packageName = pkg,
            frameHash = 0xABCDEF01L,
            nsfwScores = scores(neutral = 0.08f, sexy = 0.90f)
        )

        assertNotEquals(DeviceVideoAction.BLOCK_AND_CONCEAL_PLAYBACK, verdict.action)
    }
}
