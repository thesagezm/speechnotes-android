package com.speechnotes.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page sizing rule and the resampler.
 *
 * The render scale is what keeps the OCR path to ONE rasterisation: the
 * page is drawn straight at the size the detector wants, so the detector
 * never resamples two megapixels of print away.
 */
class OcrResizeTest {

    @Test
    fun a_page_is_rendered_at_the_detectors_short_side() {
        // A 612×792 pt page (US Letter): the short side is scaled up to the
        // detector's 736 px, the long side stays under 2000.
        val scale = OcrResize.renderScaleFor(612f, 792f)
        assertEquals(736f / 612f, scale, 0.0001f)
        assertTrue("short ${612f * scale}", 612f * scale >= 736f)
        assertTrue("long ${792f * scale}", 792f * scale <= 2000f)
    }

    @Test
    fun a_long_page_is_capped_by_its_long_side() {
        // 612×2000 pt: scaling the short side to 736 would push the long
        // side past 2000, so the long side rules.
        val scale = OcrResize.renderScaleFor(612f, 2000f)
        assertTrue("long ${2000f * scale}", 2000f * scale <= 2000f)
        assertTrue("short ${612f * scale}", 612f * scale <= 2000f)
    }

    @Test
    fun a_tiny_page_is_not_scaled_without_bound() {
        val scale = OcrResize.renderScaleFor(10f, 10f)
        assertEquals(4f, scale, 0.0001f)
    }

    @Test
    fun a_broken_page_box_falls_back_to_the_old_scale() {
        assertEquals(2f, OcrResize.renderScaleFor(0f, 0f), 0.0001f)
        assertEquals(2f, OcrResize.renderScaleFor(-1f, 100f), 0.0001f)
    }

    @Test
    fun the_resampler_keeps_the_picture() {
        // A solid grey image resized down and back up stays grey: a broken
        // filter would smear the edges into the background.
        val src = RgbImage.filled(64, 64, 128, 128, 128)
        val small = OcrResize.lanczos3(src, 32, 32)
        assertEquals(32, small.width)
        assertEquals(32, small.height)
        val p = (16 * 32 + 16) * 3
        assertTrue("r ${small.data[p]}", small.data[p].toInt() and 0xFF in 120..136)
        assertTrue("g ${small.data[p + 1]}", small.data[p + 1].toInt() and 0xFF in 120..136)
        assertTrue("b ${small.data[p + 2]}", small.data[p + 2].toInt() and 0xFF in 120..136)
    }

    @Test
    fun the_resampler_keeps_a_hard_edge() {
        // Left half white, right half black: a lanczos pass overshoots a
        // little at the edge but must not blur the boundary away.
        val w = 64
        val h = 64
        val data = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (x < w / 2) 255.toByte() else 0
                val p = (y * w + x) * 3
                data[p] = v
                data[p + 1] = v
                data[p + 2] = v
            }
        }
        val small = OcrResize.lanczos3(RgbImage(w, h, data), 32, 32)
        val left = small.data[(16 * 32 + 8) * 3].toInt() and 0xFF
        val right = small.data[(16 * 32 + 24) * 3].toInt() and 0xFF
        assertTrue("left $left", left > 200)
        assertTrue("right $right", right < 60)
    }
}
