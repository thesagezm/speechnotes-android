package com.speechnotes.app.ocr

import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The text side of the OCR engine — a port of speechnotes-linux's
 * `crates/sn-doc/src/rapidocr.rs` (the line ordering, the script vote, the
 * sentence-space repair and the paragraph join).
 *
 * Pure Kotlin on purpose: no `android.` imports, so every rule below is
 * pinned by JVM tests.
 */
object OcrText {

    /**
     * The floats behind an ONNX Runtime output tensor, flattened row-major.
     *
     * ORT Java's carrier changed twice, and both changes bite:
     *  - 1.30 hands a float tensor back as a primitive array, but a
     *    MULTI-DIMENSIONAL one as a NESTED array (`float[][][][]` for the
     *    detector's probability map), not a flat `float[]`;
     *  - older versions handed back a `FloatBuffer`.
     * A cast to one shape alone therefore fails on whichever version the
     * app is not built against — which is exactly how the first page on
     * the device died with "the OCR graph's output is not float".
     *
     * Pure, so the rule is pinned by JVM tests rather than discovered on a
     * device.
     */
    fun tensorFloats(value: Any?): FloatArray? {
        val out = ArrayList<Float>()
        if (!collectFloats(value, out)) return null
        return out.toFloatArray()
    }

    /** Walks a tensor carrier — nested arrays included — into one flat list. */
    private fun collectFloats(value: Any?, out: MutableList<Float>): Boolean = when (value) {
        is FloatArray -> {
            for (v in value) out.add(v)
            true
        }
        is DoubleArray -> {
            for (v in value) out.add(v.toFloat())
            true
        }
        is FloatBuffer -> {
            val data = FloatArray(value.remaining())
            value.get(data)
            for (v in data) out.add(v)
            true
        }
        is Array<*> -> {
            for (v in value) if (!collectFloats(v, out)) return false
            true
        }
        is Number -> {
            out.add(value.toFloat())
            true
        }
        else -> false
    }

    /** One recognised line of text, its confidence, and its box in the page image's pixels. */
    data class Line(
        val text: String,
        val score: Float,
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
    ) {
        fun cy(): Float = (y0 + y1) / 2f
        fun height(): Float = y1 - y0
    }

    /** The script a page's lines are written in — which recogniser reads them. */
    enum class Script { Latin, Cjk }

    /**
     * The page's script, and the evidence for it. The first lines are read by
     * both recognisers; the votes settle which one reads the rest.
     */
    class PageScript {
        var chosen: Script? = null
            private set
        var latin: Int = 0
            private set
        var cjk: Int = 0
            private set

        /** The recogniser this page's lines go to. */
        fun current(): Script = chosen ?: Script.Latin

        /** Records what the two recognisers made of a line. */
        fun vote(latin: Boolean, cjk: Boolean) {
            if (latin) this.latin++
            if (cjk) this.cjk++
            if (chosen == null && this.latin + this.cjk >= PROBE_LINES) {
                chosen = if (this.cjk > this.latin) Script.Cjk else Script.Latin
            }
        }
    }

    /** How many lines both recognisers read before the page settles. */
    const val PROBE_LINES = 5

    /** Whether the text holds a letter of the Latin alphabet. */
    fun hasAsciiLetters(text: String): Boolean = text.any { it in 'a'..'z' || it in 'A'..'Z' }

    /** Whether the text is mostly CJK — the Chinese recogniser's own script. */
    fun cjkMajority(text: String): Boolean {
        var cjk = 0
        var other = 0
        for (c in text) {
            if (c.isWhitespace()) continue
            if (isCjk(c)) cjk++ else other++
        }
        return cjk > 0 && cjk * 2 >= other
    }

    /**
     * The CJK blocks: Han, the extension A, the compatibility block, the CJK
     * punctuation and the fullwidth forms.
     */
    fun isCjk(c: Char): Boolean {
        val v = c.code
        return v in 0x2E80..0x2FFF || v in 0x3000..0x303F || v in 0x3400..0x4DBF ||
            v in 0x4E00..0x9FFF || v in 0xF900..0xFAFF || v in 0xFF00..0xFFEF
    }

    /**
     * The line's reading, from the two recognisers and what they said about
     * its script.
     */
    fun pick(
        en: Pair<String, Float>?,
        zh: Pair<String, Float>?,
        latin: Boolean,
        cjk: Boolean,
    ): Pair<String, Float> {
        if (cjk) zh?.let { return it }
        if (latin) en?.let { return it }
        return when {
            en != null && zh != null -> if (zh.second > en.second) zh else en
            en != null -> en
            zh != null -> zh
            else -> Pair("", 0f)
        }
    }

    /**
     * The rec model drops the space after a sentence period now and then
     * ("cervix.Note"): restore one where a 3+-letter lowercase run runs
     * straight into a dot and a capitalised word. Shorter runs ("e.g.",
     * "x.Ray") and everything a digit or lowercase letter follows ("3.14",
     * "file.txt") stay untouched, and an uppercase before the dot ("MMR.Vax")
     * is no sentence either.
     */
    fun restoreSentenceSpaces(text: String): String {
        val chars = text.toList()
        val out = StringBuilder(text.length + 2)
        for (i in chars.indices) {
            val c = chars[i]
            out.append(c)
            if (c == '.' &&
                i + 2 < chars.size &&
                chars[i + 1].isUpperCase() && chars[i + 1].code < 128 &&
                chars[i + 2].isLetter()
            ) {
                var run = 0
                while (run < i && chars[i - 1 - run].isLowerCase() && chars[i - 1 - run].code < 128) run++
                if (run >= 3) out.append(' ')
            }
        }
        return out.toString()
    }

    /**
     * Sort lines top-to-bottom, left-to-right: rows are boxes whose centres
     * sit within 60% of the smaller box's height; rows sort by centre, boxes
     * within a row by left edge.
     */
    fun orderLines(lines: MutableList<Line>) {
        lines.sortBy { it.cy() }
        var start = 0
        while (start < lines.size) {
            val rowCy = lines[start].cy()
            val rowH = lines[start].height()
            var end = start + 1
            while (end < lines.size && abs(lines[end].cy() - rowCy) < 0.6f * rowH) end++
            lines.subList(start, end).sortBy { it.x0 }
            start = end
        }
    }

    /**
     * One page's OCR text: the lines' own reading order, blank lines between
     * paragraphs. A vertical gap over 80% of the body-size line height starts
     * a new paragraph.
     */
    fun joinLines(lines: List<Line>): String {
        val out = StringBuilder()
        val body = bodySize(lines)
        for ((i, line) in lines.withIndex()) {
            if (i > 0) {
                val gap = line.y0 - lines[i - 1].y1
                if (gap > body * 0.8f) out.append('\n')
                out.append('\n')
            }
            out.append(line.text.trim())
        }
        return out.toString()
    }

    /** The modal line height, the OCR page's stand-in for a body font size. */
    fun bodySize(lines: List<Line>): Float {
        val tally = HashMap<Int, Int>()
        for (l in lines) {
            val h = l.height().roundToInt()
            tally[h] = (tally[h] ?: 0) + 1
        }
        val best = tally.entries.maxByOrNull { it.value } ?: return 20f
        return best.key.toFloat()
    }

    /**
     * Greedy CTC decode: best class per step, repeats collapsed, blanks
     * skipped. Class 0 is the blank; the dictionary's line `i` is class
     * `i + 1`. PaddleOCR's `use_space_char` appends one space class, which
     * has no dictionary line of its own — when the graph reports more
     * classes than the dictionary has lines, the last class is that space.
     *
     * Returns the text and the mean probability of the frames that carried
     * a character — the recogniser's confidence in the line.
     */
    fun decodeCtc(
        logits: FloatArray,
        steps: Int,
        classes: Int,
        dict: List<String>,
    ): Pair<String, Float> {
        if (steps == 0 || classes == 0) return Pair("", 0f)
        val dictLen = dict.size
        val spaceClass = when {
            classes > dictLen -> true
            classes == dictLen -> false
            else -> return Pair("", 0f) // model and dictionary disagree
        }
        val text = StringBuilder()
        var total = 0f
        var frames = 0
        var prev = 0
        for (t in 0 until steps) {
            val rowStart = t * classes
            var best = 0
            var bestP = 0f
            for (i in 0 until classes) {
                val p = logits[rowStart + i]
                if (p > bestP) {
                    bestP = p
                    best = i
                }
            }
            if (best != 0 && best != prev) {
                if (spaceClass && best == classes - 1) {
                    text.append(' ')
                } else if (best - 1 in dict.indices) {
                    text.append(dict[best - 1])
                }
                total += bestP
                frames++
            }
            prev = best
        }
        val score = if (frames == 0) 0f else total / frames
        return Pair(text.toString(), score)
    }
}
