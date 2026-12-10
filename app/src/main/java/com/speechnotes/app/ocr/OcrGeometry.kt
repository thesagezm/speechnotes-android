package com.speechnotes.app.ocr

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The geometry behind the OCR engine — a port of speechnotes-linux's
 * `crates/sn-doc/src/rapidocr.rs` (the hull / min-area-rect / unclip /
 * homography block and the detection post-processing).
 *
 * Pure Kotlin on purpose: no `android.` imports, so every rule below is
 * pinned by JVM tests. The Linux crate's own tests (a min-area rect of an
 * axis-aligned cloud, a rotated block, the unclip ratio, the upright warp,
 * the corner order that survives a tilt) are the parity contract and are
 * ported one-for-one to `OcrGeometryTest`.
 */
object OcrGeometry {

    /** An ordered quadrilateral in pixel coordinates (screen space: y down). */
    data class Quad(val pts: List<Pair<Float, Float>>) {

        constructor(p0: Pair<Float, Float>, p1: Pair<Float, Float>, p2: Pair<Float, Float>, p3: Pair<Float, Float>) :
            this(listOf(p0, p1, p2, p3))

        /** The axis-aligned bounds: (x0, y0, x1, y1). */
        fun bounds(): FloatArray {
            var x0 = Float.MAX_VALUE
            var y0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            var y1 = -Float.MAX_VALUE
            for (p in pts) {
                x0 = min(x0, p.first)
                y0 = min(y0, p.second)
                x1 = max(x1, p.first)
                y1 = max(y1, p.second)
            }
            return floatArrayOf(x0, y0, x1, y1)
        }

        /** The polygon area (shoelace, absolute). */
        fun area(): Float {
            var a = 0f
            for (i in pts.indices) {
                val j = (i + 1) % pts.size
                a += pts[i].first * pts[j].second - pts[j].first * pts[i].second
            }
            return abs(a / 2f)
        }

        /** The polygon perimeter. */
        fun perimeter(): Float {
            var per = 0f
            for (i in pts.indices) {
                val j = (i + 1) % pts.size
                val dx = pts[j].first - pts[i].first
                val dy = pts[j].second - pts[i].second
                per += sqrt(dx * dx + dy * dy)
            }
            return per
        }
    }

    /**
     * Intersection-over-union of two axis-aligned bounds — the duplicate-box
     * suppression the detector runs after scoring.
     */
    fun iou(a: FloatArray, b: FloatArray): Float {
        val iw = max(0f, min(a[2], b[2]) - max(a[0], b[0]))
        val ih = max(0f, min(a[3], b[3]) - max(a[1], b[1]))
        val inter = iw * ih
        val areaA = (a[2] - a[0]) * (a[3] - a[1])
        val areaB = (b[2] - b[0]) * (b[3] - b[1])
        val denom = max(1e-6f, areaA + areaB - inter)
        return inter / denom
    }

    /**
     * Convex hull, Andrew's monotone chain. Collinear points collapse.
     * Port of the Linux `convex_hull`.
     */
    fun convexHull(points: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val pts = points.sortedWith(compareBy({ it.first }, { it.second })).distinct()
        if (pts.size < 3) return pts
        val lower = ArrayList<Pair<Float, Float>>()
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<Pair<Float, Float>>()
        for (p in pts.reversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        lower.addAll(upper)
        return lower
    }

    private fun cross(o: Pair<Float, Float>, a: Pair<Float, Float>, b: Pair<Float, Float>): Float =
        (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)

    /**
     * The minimum-area rectangle around a convex hull: rotate calipers along
     * each hull edge, keep the covering box with the least area. The four
     * corners come back in hull order.
     */
    fun minAreaRect(hull: List<Pair<Float, Float>>): Quad {
        if (hull.isEmpty()) return Quad(List(4) { Pair(0f, 0f) })
        if (hull.size == 1) {
            val p = hull[0]
            return Quad(List(4) { p })
        }
        var bestArea = Float.MAX_VALUE
        var best = List(4) { hull[0] }
        for (i in hull.indices) {
            val a = hull[i]
            val b = hull[(i + 1) % hull.size]
            val dx = b.first - a.first
            val dy = b.second - a.second
            val len = sqrt(dx * dx + dy * dy)
            if (len < 1e-6f) continue
            val ux = dx / len
            val uy = dy / len
            val vx = -uy
            val vy = ux
            var uMin = Float.MAX_VALUE
            var uMax = -Float.MAX_VALUE
            var vMin = Float.MAX_VALUE
            var vMax = -Float.MAX_VALUE
            for (p in hull) {
                val u = p.first * ux + p.second * uy
                val v = p.first * vx + p.second * vy
                uMin = min(uMin, u)
                uMax = max(uMax, u)
                vMin = min(vMin, v)
                vMax = max(vMax, v)
            }
            val area = (uMax - uMin) * (vMax - vMin)
            if (area < bestArea) {
                bestArea = area
                best = listOf(
                    corner(uMin, vMin, ux, uy, vx, vy),
                    corner(uMax, vMin, ux, uy, vx, vy),
                    corner(uMax, vMax, ux, uy, vx, vy),
                    corner(uMin, vMax, ux, uy, vx, vy),
                )
            }
        }
        return Quad(best)
    }

    private fun corner(u: Float, v: Float, ux: Float, uy: Float, vx: Float, vy: Float) =
        Pair(u * ux + v * vx, u * uy + v * vy)

    /**
     * Inflate a rectangle outward by Laplace's approximation — the offset that
     * grows the area by `ratio` — so the recognition crop keeps whole glyphs
     * instead of shaving their edges (PaddleOCR's `unclip`).
     */
    fun unclip(quad: Quad, ratio: Float): Quad {
        val area = quad.area()
        val per = max(1e-6f, quad.perimeter())
        val d = area * ratio / per
        val p = quad.pts
        val out = ArrayList<Pair<Float, Float>>(4)
        for (i in 0..3) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val n1 = edgeNormal(prev, cur)
            val n2 = edgeNormal(cur, next)
            val e1 = lineThrough(cur, n1, d)
            val e2 = lineThrough(cur, n2, d)
            out.add(lineIntersection(e1, e2) ?: cur)
        }
        return Quad(out)
    }

    /** Outward unit normal of the edge a → b (screen coordinates, y down). */
    private fun edgeNormal(a: Pair<Float, Float>, b: Pair<Float, Float>): Pair<Float, Float> {
        val dx = b.first - a.first
        val dy = b.second - a.second
        val len = max(1e-6f, sqrt(dx * dx + dy * dy))
        return Pair(dy / len, -dx / len)
    }

    /** The line through `p` along direction `dir`, offset by `d` along `n`. */
    private fun lineThrough(
        p: Pair<Float, Float>,
        n: Pair<Float, Float>,
        d: Float,
    ): Pair<Pair<Float, Float>, Pair<Float, Float>> =
        Pair(Pair(p.first + n.first * d, p.second + n.second * d), Pair(-n.second, n.first))

    /** Intersection of two (point, direction) lines. */
    private fun lineIntersection(
        l1: Pair<Pair<Float, Float>, Pair<Float, Float>>,
        l2: Pair<Pair<Float, Float>, Pair<Float, Float>>,
    ): Pair<Float, Float>? {
        val (p1, d1) = l1
        val (p2, d2) = l2
        val den = d1.first * d2.second - d1.second * d2.first
        if (abs(den) < 1e-9f) return null
        val t = ((p2.first - p1.first) * d2.second - (p2.second - p1.second) * d2.first) / den
        return Pair(p1.first + d1.first * t, p1.second + d1.second * t)
    }

    /**
     * Order four corners top-left, top-right, bottom-right, bottom-left.
     *
     * The x+y / y−x rule names each corner by geometry, not by axis luck: a
     * lexicographic sort names the top-left corner by smallest (x, y), which
     * is only the top-left while the quad's left edge is exactly vertical —
     * a line tilted the other way sorts its bottom-left corner first, the
     * "diagonal" joins two adjacent corners, the homography becomes a bowtie
     * and the recogniser answers blank. The Linux crate measured 4 of 13
     * readable lines lost this way on a real deck.
     */
    fun orderCorners(pts: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        fun key(p: Pair<Float, Float>) = p.first + p.second
        val tl = pts.minByOrNull { key(it) } ?: pts[0]
        val br = pts.maxByOrNull { key(it) } ?: pts[0]
        val tr = pts.minByOrNull { it.second - it.first } ?: pts[0]
        val bl = pts.maxByOrNull { it.second - it.first } ?: pts[0]
        return listOf(tl, tr, br, bl)
    }

    /**
     * Homography mapping `src` corners onto `dst` corners (both TL,TR,BR,BL),
     * solved as an 8×8 linear system by Gaussian elimination with partial
     * pivoting.
     */
    fun homography(
        src: List<Pair<Float, Float>>,
        dst: List<Pair<Float, Float>>,
    ): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0..3) {
            val x = dst[i].first.toDouble()
            val y = dst[i].second.toDouble()
            val u = src[i].first.toDouble()
            val v = src[i].second.toDouble()
            a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (col in 0..7) {
            var piv = col
            for (r in col + 1..7) {
                if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            }
            val swap = a[col]
            a[col] = a[piv]
            a[piv] = swap
            val d = a[col][col]
            if (abs(d) < 1e-12) continue
            for (j in col..8) a[col][j] /= d
            for (r in 0..7) {
                if (r != col && a[r][col] != 0.0) {
                    val f = a[r][col]
                    for (j in col..8) a[r][j] -= f * a[col][j]
                }
            }
        }
        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0,
        )
    }

    /** Applies a homography to a point. */
    fun apply(h: DoubleArray, x: Float, y: Float): Pair<Float, Float> {
        var d = h[6] * x + h[7] * y + h[8]
        if (abs(d) < 1e-9) d = 1e-9
        return Pair(
            ((h[0] * x + h[1] * y + h[2]) / d).toFloat(),
            ((h[3] * x + h[4] * y + h[5]) / d).toFloat(),
        )
    }

    /**
     * Warp the quadrilateral out of the image into a w×h upright rectangle:
     * a homography from the quad's corners, bilinear-sampled. The output is
     * RGB, row-major, three bytes per pixel.
     */
    fun warpQuad(img: RgbImage, quad: Quad, w: Int, h: Int): ByteArray {
        val ordered = orderCorners(quad.pts)
        val rect = listOf(
            Pair(0f, 0f),
            Pair(w.toFloat(), 0f),
            Pair(w.toFloat(), h.toFloat()),
            Pair(0f, h.toFloat()),
        )
        // homography(a, b) solves the map b → a; sampling needs
        // output-pixel → source-pixel, i.e. rect → quad.
        val inv = homography(ordered, rect)
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val (sx, sy) = apply(inv, x + 0.5f, y + 0.5f)
                val base = (y * w + x) * 3
                out[base] = sample(img, sx, sy, 0)
                out[base + 1] = sample(img, sx, sy, 1)
                out[base + 2] = sample(img, sx, sy, 2)
            }
        }
        return out
    }

    /** Bilinear RGB sample; out-of-bounds reads clamp. */
    fun sample(img: RgbImage, x: Float, y: Float, c: Int): Byte {
        val x0 = floor(x.toDouble()).toInt()
        val y0 = floor(y.toDouble()).toInt()
        val fx = x - x0
        val fy = y - y0
        fun px(xx: Int, yy: Int): Float {
            val cx = xx.coerceIn(0, img.width - 1)
            val cy = yy.coerceIn(0, img.height - 1)
            // The buffer holds UNSIGNED colour bytes; a Kotlin Byte is
            // signed, so 255 arrives as -1 and every bright pixel would
            // read as black-to-negative.
            return (img.data[(cy * img.width + cx) * 3 + c].toInt() and 0xFF).toFloat()
        }
        val top = px(x0, y0) * (1f - fx) + px(x0 + 1, y0) * fx
        val bot = px(x0, y0 + 1) * (1f - fx) + px(x0 + 1, y0 + 1) * fx
        return (top * (1f - fy) + bot * fy).roundToInt().coerceIn(0, 255).toByte()
    }

    /**
     * The probability map binarised at `thresh` and dilated by one pixel —
     * detection works on grown regions so thin strokes survive.
     */
    fun dilate(map: FloatArray, w: Int, h: Int, thresh: Float): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (map[y * w + x] >= thresh) {
                    for (dy in 0..2) {
                        for (dx in 0..2) {
                            val nx = x + dx - 1
                            val ny = y + dy - 1
                            if (nx in 0 until w && ny in 0 until h) out[ny * w + nx] = true
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * Connected components (4-neighbour, iterative — recursion would blow the
     * stack on a full-page region). Each component is its pixel list.
     */
    fun components(bin: BooleanArray, w: Int, h: Int): List<IntArray> {
        val seen = BooleanArray(w * h)
        val out = ArrayList<IntArray>()
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (!bin[start] || seen[start]) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            val pts = ArrayList<Int>(64)
            while (top > 0) {
                val i = stack[--top]
                val x = i % w
                val y = i / w
                pts.add(i)
                fun push(nx: Int, ny: Int) {
                    if (nx in 0 until w && ny in 0 until h) {
                        val idx = ny * w + nx
                        if (bin[idx] && !seen[idx]) {
                            seen[idx] = true
                            stack[top++] = idx
                        }
                    }
                }
                push(x + 1, y)
                push(x - 1, y)
                push(x, y + 1)
                push(x, y - 1)
            }
            if (pts.isNotEmpty()) out.add(pts.toIntArray())
        }
        return out
    }

    /**
     * Mean detection probability over a component's own pixels — PaddleOCR's
     * "fast" score. (A rect-grid sample over the bounding box was tried
     * first and diluted toward zero: a line box is mostly whitespace.)
     */
    fun compScore(map: FloatArray, w: Int, comp: IntArray): Float {
        if (comp.isEmpty()) return 0f
        var sum = 0f
        for (i in comp) sum += map[i]
        return sum / comp.size
    }
}

/**
 * A plain RGB image in memory: three bytes per pixel, row-major.
 * The Android layer fills it from a `Bitmap`; the pure tests build one by
 * hand. It exists so the geometry stays free of `android.graphics`.
 */
class RgbImage(val width: Int, val height: Int, val data: ByteArray) {
    init {
        require(data.size >= width * height * 3) { "RgbImage data too small" }
    }

    companion object {
        /** A solid-colour image — handy for tests. */
        fun filled(width: Int, height: Int, r: Int, g: Int, b: Int): RgbImage {
            val data = ByteArray(width * height * 3)
            var i = 0
            while (i < data.size) {
                data[i] = r.toByte()
                data[i + 1] = g.toByte()
                data[i + 2] = b.toByte()
                i += 3
            }
            return RgbImage(width, height, data)
        }
    }
}
