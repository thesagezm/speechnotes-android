package com.speechnotes.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The geometry behind the OCR engine, pinned against speechnotes-linux's
 * own tests (crates/sn-doc/src/rapidocr.rs, `mod tests`). Those nine tests
 * are the parity contract: if the geometry drifts, the recogniser receives
 * shredded rows and the page reads blank.
 */
class OcrGeometryTest {

    private fun close(a: Float, b: Float): Boolean = abs(a - b) < 0.6f

    private fun dist(a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
        val dx = a.first - b.first
        val dy = a.second - b.second
        return sqrt(dx * dx + dy * dy)
    }

    @Test
    fun a_min_area_rect_of_an_axis_aligned_cloud_is_the_cloud() {
        val pts = ArrayList<Pair<Float, Float>>()
        for (x in 10..50) for (y in 20..40) pts.add(x.toFloat() to y.toFloat())
        val quad = OcrGeometry.minAreaRect(OcrGeometry.convexHull(pts))
        val b = quad.bounds()
        assertTrue("x0 ${b[0]}", close(b[0], 10f))
        assertTrue("y0 ${b[1]}", close(b[1], 20f))
        assertTrue("x1 ${b[2]}", close(b[2], 50f))
        assertTrue("y1 ${b[3]}", close(b[3], 40f))
    }

    @Test
    fun a_rotated_block_gets_a_rotated_rect() {
        // A 40×20 block rotated 30°: the min-area rect must be ~40×20, not
        // the 45×45 axis-aligned bounds.
        val pts = ArrayList<Pair<Float, Float>>()
        val cx = 100f
        val cy = 100f
        val ang = Math.toRadians(30.0).toFloat()
        for (i in 0..39) {
            for (j in 0..19) {
                val x = i - 20f
                val y = j - 10f
                pts.add(
                    (cx + x * cos(ang) - y * sin(ang)) to
                        (cy + x * sin(ang) + y * cos(ang)),
                )
            }
        }
        val quad = OcrGeometry.minAreaRect(OcrGeometry.convexHull(pts))
        // The rect's own diagonal — corner to corner, not the axis-aligned
        // bounds', which a rotation inflates — stays √(40²+20²).
        val p = quad.pts
        val diag = maxOf(dist(p[0], p[2]), dist(p[1], p[3]))
        val want = sqrt(40f * 40f + 20f * 20f)
        // The grid-quantized hull's stair steps shave the corners a little.
        assertTrue("diagonal $diag vs $want", abs(diag - want) < 1.5f)
    }

    @Test
    fun unclip_grows_a_rect_by_the_ratio() {
        val quad = OcrGeometry.Quad(
            Pair(10f, 10f), Pair(50f, 10f), Pair(50f, 30f), Pair(10f, 30f),
        )
        val b = OcrGeometry.unclip(quad, 1.6f).bounds()
        // d = area·ratio/perimeter = 800·1.6/120 ≈ 10.7 on every side.
        assertTrue("x0 ${b[0]}", close(b[0], 10f - 10.7f))
        assertTrue("x1 ${b[2]}", close(b[2], 50f + 10.7f))
        assertTrue("y0 ${b[1]}", close(b[1], 10f - 10.7f))
        assertTrue("y1 ${b[3]}", close(b[3], 30f + 10.7f))
    }

    @Test
    fun a_warped_upright_quad_returns_the_upright_pixels() {
        val img = leftWhiteRightBlack(40, 20)
        val quad = OcrGeometry.Quad(
            Pair(5f, 5f), Pair(35f, 5f), Pair(35f, 15f), Pair(5f, 15f),
        )
        val warped = OcrGeometry.warpQuad(img, quad, 30, 10)
        // Left half white, right half black — the warp is the identity map
        // onto the sub-rectangle.
        val left = warped[5 * 30 * 3].toInt() and 0xFF
        val right = warped[5 * 30 * 3 + 29 * 3].toInt() and 0xFF
        assertTrue("left pixel $left", left > 200)
        assertTrue("right pixel $right", right < 60)
    }

    @Test
    fun a_tilted_line_warps_upright_whatever_order_the_corners_came_in() {
        // A line slanting down to the right, its corners handed over in the
        // order that sorts the bottom-left corner first — the input the
        // lexicographic corner order turned into a bowtie and shredded.
        val img = leftWhiteRightBlack(40, 20)
        val lt = Pair(6f, 4f)
        val rt = Pair(34f, 6f)
        val rb = Pair(33f, 16f)
        val lb = Pair(5f, 14f)
        val orders = listOf(
            listOf(lt, rt, rb, lb),
            listOf(lb, lt, rt, rb),
            listOf(rb, lb, lt, rt),
            listOf(rt, rb, lb, lt),
            listOf(lb, rb, rt, lt),
        )
        for (order in orders) {
            val warped = OcrGeometry.warpQuad(img, OcrGeometry.Quad(order), 30, 10)
            fun at(x: Int, y: Int): Int = warped[(y * 30 + x) * 3].toInt() and 0xFF
            assertTrue("top-left white, order $order", at(2, 5) > 200)
            assertTrue("bottom-left white, order $order", at(2, 9) > 200)
            assertTrue("top-right black, order $order", at(27, 5) < 60)
            assertTrue("bottom-right black, order $order", at(27, 9) < 60)
        }
    }

    @Test
    fun corner_order_names_the_corners_by_geometry() {
        // A quad tilted the other way: the bottom-left corner has the
        // SMALLEST x, so a lexicographic order names it "top-left" and the
        // homography becomes a bowtie.
        val pts = listOf(
            Pair(5f, 14f),  // bottom-left, smallest x
            Pair(6f, 4f),   // top-left
            Pair(34f, 6f),  // top-right
            Pair(33f, 16f), // bottom-right
        )
        val ordered = OcrGeometry.orderCorners(pts)
        assertEquals(Pair(6f, 4f), ordered[0])   // top-left
        assertEquals(Pair(34f, 6f), ordered[1])  // top-right
        assertEquals(Pair(33f, 16f), ordered[2]) // bottom-right
        assertEquals(Pair(5f, 14f), ordered[3])  // bottom-left
    }

    @Test
    fun iou_measures_the_overlap() {
        val a = floatArrayOf(0f, 0f, 10f, 10f)
        assertEquals(1f, OcrGeometry.iou(a, a), 0.001f)
        assertEquals(0f, OcrGeometry.iou(a, floatArrayOf(20f, 20f, 30f, 30f)), 0.001f)
        // Half-overlapping squares: intersection 50, union 150.
        assertEquals(1f / 3f, OcrGeometry.iou(a, floatArrayOf(5f, 0f, 15f, 10f)), 0.001f)
    }

    @Test
    fun dilation_grows_a_region_and_components_find_it() {
        val w = 8
        val h = 8
        val map = FloatArray(w * h)
        map[3 * w + 3] = 0.9f
        map[3 * w + 4] = 0.9f
        val bin = OcrGeometry.dilate(map, w, h, 0.3f)
        // A 3×3 dilate around two adjacent pixels is a 4×3 block.
        var on = 0
        for (v in bin) if (v) on++
        assertEquals(12, on)
        val comps = OcrGeometry.components(bin, w, h)
        assertEquals(1, comps.size)
        assertEquals(12, comps[0].size)
        // The score is the mean probability over the component's own pixels:
        // two hot pixels out of twelve.
        val score = OcrGeometry.compScore(map, w, comps[0])
        assertTrue("score $score", kotlin.math.abs(score - 0.15f) < 0.001f)
    }

    @Test
    fun a_completely_empty_map_has_no_components() {
        val map = FloatArray(16)
        val bin = OcrGeometry.dilate(map, 4, 4, 0.3f)
        assertTrue(OcrGeometry.components(bin, 4, 4).isEmpty())
    }

    /** A 40×20 image whose left half is white and whose right half is black. */
    private fun leftWhiteRightBlack(w: Int, h: Int): RgbImage {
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
        return RgbImage(w, h, data)
    }
}
