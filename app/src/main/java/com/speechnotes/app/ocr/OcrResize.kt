package com.speechnotes.app.ocr

import kotlin.math.ceil
import kotlin.math.floor

/**
 * A separable Lanczos3 resampler.
 *
 * The Linux engine resizes with Lanczos3 (`image::imageops::FilterType::Lanczos3`),
 * which keeps the thin strokes of small print alive; a box filter blurs them
 * into the background and the detector loses whole words. Android's own
 * filtered `Bitmap` scale is bilinear, so the OCR path does its own.
 *
 * Pure Kotlin (no `android.` imports): the OCR geometry stays testable on the
 * JVM. The PDF path usually never calls this — a page is rendered straight
 * to the detector's target size — but an imported note image does.
 */
object OcrResize {

    private const val A = 3.0

    /**
     * The page detector's comfort zone: the short side is scaled up to at
     * least 736 px and the long side is capped at 2000 px. A PDF page is
     * rendered straight to that size, so the detector never has to resample
     * two megapixels it was handed.
     */
    const val DET_LIMIT_SIDE = 736
    const val DET_MAX_SIDE = 2000

    /**
     * The render scale a PDF page should be rasterised at for the detector:
     * the short side lands at 736 px or more, the long side never passes
     * 2000 px. Rendering at the detector's own size is the difference
     * between one render and a render plus a resample.
     *
     * The page box is in PDF points (1/72 inch); the scale is the usual
     * pixels-per-point multiplier, so a 612×792 pt page lands at
     * 1224×1584 px — the detector's window, reached in one pass.
     */
    fun renderScaleFor(pageWidthPt: Float, pageHeightPt: Float): Float {
        if (pageWidthPt <= 0f || pageHeightPt <= 0f) return 2f
        val shortSide = minOf(pageWidthPt, pageHeightPt)
        val longSide = maxOf(pageWidthPt, pageHeightPt)
        var scale = DET_LIMIT_SIDE / shortSide
        if (longSide * scale > DET_MAX_SIDE) scale = DET_MAX_SIDE / longSide
        return scale.coerceIn(0.5f, 4f)
    }

    /**
     * Resize an RGB image to [outW]×[outH] with Lanczos3.
     */
    fun lanczos3(src: RgbImage, outW: Int, outH: Int): RgbImage {
        if (src.width == outW && src.height == outH) return src
        if (outW <= 0 || outH <= 0) return RgbImage(1, 1, ByteArray(3))

        // Horizontal pass into a float buffer, vertical pass out of it.
        val ratioX = src.width.toDouble() / outW.toDouble()
        val ratioY = src.height.toDouble() / outH.toDouble()

        val mid = FloatArray(outW * src.height * 3)
        for (y in 0 until src.height) {
            for (x in 0 until outW) {
                val (start, weights) = weightsFor(x, ratioX, src.width)
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in weights.indices) {
                    val sx = start + i
                    val w = weights[i]
                    val p = (y * src.width + sx) * 3
                    // Unsigned colour bytes: a Kotlin Byte is signed, so 255
                    // arrives as -1 and the resample darkens the page.
                    r += w * (src.data[p].toInt() and 0xFF)
                    g += w * (src.data[p + 1].toInt() and 0xFF)
                    b += w * (src.data[p + 2].toInt() and 0xFF)
                }
                val o = (y * outW + x) * 3
                mid[o] = r
                mid[o + 1] = g
                mid[o + 2] = b
            }
        }

        val out = ByteArray(outW * outH * 3)
        for (y in 0 until outH) {
            val (start, weights) = weightsFor(y, ratioY, src.height)
            for (x in 0 until outW) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (i in weights.indices) {
                    val sy = start + i
                    val w = weights[i]
                    val p = (sy * outW + x) * 3
                    r += w * mid[p]
                    g += w * mid[p + 1]
                    b += w * mid[p + 2]
                }
                val o = (y * outW + x) * 3
                out[o] = r.coerceIn(0f, 255f).toInt().toByte()
                out[o + 1] = g.coerceIn(0f, 255f).toInt().toByte()
                out[o + 2] = b.coerceIn(0f, 255f).toInt().toByte()
            }
        }
        return RgbImage(outW, outH, out)
    }

    /**
     * The filter's scale: when the image is shrinking, the kernel has to
     * reach proportionally further into the source, or the downscale throws
     * away detail the kernel never saw. This is the usual Lanczos
     * "filterScale = max(1, ratio)" rule.
     */
    private fun filterScale(ratio: Double): Double = if (ratio > 1.0) ratio else 1.0

    /**
     * The source columns (and their weights) for one destination column.
     */
    private fun weightsFor(
        index: Int,
        ratio: Double,
        srcSize: Int,
    ): Pair<Int, FloatArray> {
        val center = (index + 0.5) * ratio
        val scale = filterScale(ratio)
        val support = A * scale
        val start = floor(center - support).toInt().coerceIn(0, srcSize - 1)
        val end = ceil(center + support).toInt().coerceIn(start + 1, srcSize)
        val count = end - start
        val weights = FloatArray(count)
        var total = 0f
        for (i in 0 until count) {
            // The distance from the destination pixel's centre, in SOURCE
            // pixels, divided by the filter scale — the kernel's own units.
            val x = ((start + i + 0.5) - center) / scale
            val w = lanczos(x)
            weights[i] = w
            total += w
        }
        if (total != 0f) {
            for (i in 0 until count) weights[i] /= total
        }
        return Pair(start, weights)
    }

    /** The Lanczos3 kernel. */
    private fun lanczos(x: Double): Float {
        if (x == 0.0) return 1f
        val ax = kotlin.math.abs(x)
        if (ax >= A) return 0f
        val pix = Math.PI * x
        return (A * kotlin.math.sin(pix) * kotlin.math.sin(pix / A) /
            (pix * pix)).toFloat()
    }
}
