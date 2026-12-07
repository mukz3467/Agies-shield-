package com.example.engine.ai

import android.graphics.Bitmap

/**
 * Low-RAM, pure-Kotlin on-device frame feature extractor.
 * Computes YCbCr + HSV skin-tone ratios, concentrated central-frame exposure ratio,
 * and a 64-bit perceptual difference hash (dHash) so identical frames hit the LRU cache
 * and skip redundant ML Kit inference.
 */
object VisualFrameAnalyzer {

    private const val SAMPLE_WIDTH = 64
    private const val SAMPLE_HEIGHT = 64

    fun analyzeBitmap(source: Bitmap): VisualFrameFeatures {
        val scaled = if (source.width != SAMPLE_WIDTH || source.height != SAMPLE_HEIGHT) {
            Bitmap.createScaledBitmap(source, SAMPLE_WIDTH, SAMPLE_HEIGHT, true)
        } else {
            source
        }
        val pixels = IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT)
        scaled.getPixels(pixels, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
        if (scaled !== source) {
            scaled.recycle()
        }
        return analyzePixels(pixels, SAMPLE_WIDTH, SAMPLE_HEIGHT)
    }

    /**
     * Pure JVM-testable pixel feature extraction over ARGB_8888 pixel arrays.
     */
    fun analyzePixels(pixels: IntArray, width: Int, height: Int): VisualFrameFeatures {
        if (pixels.isEmpty() || width <= 0 || height <= 0) {
            return VisualFrameFeatures(0f, 0f, 0f, 0L)
        }

        var totalPixels = 0
        var skinPixels = 0
        var centerPixels = 0
        var centerSkinPixels = 0
        var viewportPixels = 0
        var viewportSkinPixels = 0
        var lumaSum = 0.0

        val cellTotal = IntArray(9)
        val cellSkin = IntArray(9)

        val cxStart = (width * 0.22f).toInt()
        val cxEnd = (width * 0.78f).toInt()
        val cyStart = (height * 0.18f).toInt()
        val cyEnd = (height * 0.82f).toInt()

        // Active social media viewport (ignores top app bar/status bar and bottom nav/caption chrome)
        val vpYStart = (height * 0.12f).toInt()
        val vpYEnd = (height * 0.78f).toInt().coerceAtLeast(vpYStart + 1)
        val vpHeight = (vpYEnd - vpYStart).coerceAtLeast(1)

        for (y in 0 until height) {
            val rowOffset = y * width
            val inCenterY = y in cyStart until cyEnd
            val inViewportY = y in vpYStart until vpYEnd
            val gridRow = if (inViewportY) {
                (((y - vpYStart) * 3) / vpHeight).coerceIn(0, 2)
            } else {
                -1
            }

            for (x in 0 until width) {
                val argb = pixels[rowOffset + x]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF

                totalPixels++
                val luma = 0.299 * r + 0.587 * g + 0.114 * b
                lumaSum += luma

                val isSkin = isSkinToneRgb(r, g, b)
                if (isSkin) {
                    skinPixels++
                }
                if (inCenterY && x in cxStart until cxEnd) {
                    centerPixels++
                    if (isSkin) {
                        centerSkinPixels++
                    }
                }
                if (inViewportY) {
                    viewportPixels++
                    if (isSkin) viewportSkinPixels++
                    val gridCol = ((x * 3) / width).coerceIn(0, 2)
                    val cellIdx = gridRow * 3 + gridCol
                    cellTotal[cellIdx]++
                    if (isSkin) cellSkin[cellIdx]++
                }
            }
        }

        var peakCellSkinRatio = 0f
        for (i in 0 until 9) {
            if (cellTotal[i] > 0) {
                val ratio = cellSkin[i].toFloat() / cellTotal[i].toFloat()
                if (ratio > peakCellSkinRatio) peakCellSkinRatio = ratio
            }
        }

        val skinRatio = if (totalPixels > 0) skinPixels.toFloat() / totalPixels else 0f
        val centerSkinRatio = if (centerPixels > 0) centerSkinPixels.toFloat() / centerPixels else 0f
        val viewportSkinRatio = if (viewportPixels > 0) viewportSkinPixels.toFloat() / viewportPixels else 0f
        val avgLuma = if (totalPixels > 0) (lumaSum / totalPixels / 255.0).toFloat() else 0f
        val dHash = computePerceptualDHash(pixels, width, height)

        return VisualFrameFeatures(
            skinPixelRatio = skinRatio.coerceIn(0f, 1f),
            centralSkinClusterRatio = centerSkinRatio.coerceIn(0f, 1f),
            averageLuma = avgLuma.coerceIn(0f, 1f),
            frameHash = dHash,
            mediaViewportSkinRatio = viewportSkinRatio.coerceIn(0f, 1f),
            peakGridCellSkinRatio = peakCellSkinRatio.coerceIn(0f, 1f)
        )
    }

    /**
     * Standard YCbCr + RGB dominance skin-tone classifier (Chai & Ngan + Kovac criteria)
     * tuned across light, medium, and deep human skin tones while rejecting flat gray/blue walls.
     */
    internal fun isSkinToneRgb(r: Int, g: Int, b: Int): Boolean {
        if (r < 45 || g < 25 || b < 15) return false
        if (r <= g || r <= b) return false
        val maxChannel = maxOf(r, g, b)
        val minChannel = minOf(r, g, b)
        if (maxChannel - minChannel < 15) return false

        val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
        val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
        return cb in 77.0..127.0 && cr in 133.0..173.0
    }

    /**
     * Computes a compact 64-bit difference hash (9x8 grayscale grid) so duplicate frames in
     * paused or slowly changing videos hit the cache cleanly.
     */
    internal fun computePerceptualDHash(pixels: IntArray, width: Int, height: Int): Long {
        if (width < 9 || height < 8) return 0L
        var hash = 0L
        var bit = 0
        for (row in 0 until 8) {
            val sy = (row * height) / 8
            for (col in 0 until 8) {
                val sx1 = (col * width) / 9
                val sx2 = ((col + 1) * width) / 9
                val l1 = pixelLuma(pixels[sy * width + sx1])
                val l2 = pixelLuma(pixels[sy * width + sx2])
                if (l1 > l2) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    private fun pixelLuma(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }
}
