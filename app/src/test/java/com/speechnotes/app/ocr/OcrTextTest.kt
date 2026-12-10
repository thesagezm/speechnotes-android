package com.speechnotes.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The text side of the OCR engine, pinned against speechnotes-linux's own
 * tests (crates/sn-doc/src/rapidocr.rs, `mod tests`) plus the rules the
 * port pulled out of the recogniser: the CTC decode, the sentence-space
 * repair and the paragraph join.
 */
class OcrTextTest {

    // MARK: - The Linux pins

    @Test
    fun ctc_ordering_sorts_rows_then_columns() {
        val lines = mutableListOf(
            OcrText.Line("right", 1f, 100f, 10f, 140f, 20f),
            OcrText.Line("left", 1f, 10f, 12f, 50f, 22f),
            OcrText.Line("second row", 1f, 10f, 40f, 80f, 50f),
        )
        OcrText.orderLines(lines)
        assertEquals("left", lines[0].text)
        assertEquals("right", lines[1].text)
        assertEquals("second row", lines[2].text)
    }

    @Test
    fun a_line_of_han_characters_is_chinese_and_a_line_of_english_is_not() {
        assertTrue(OcrText.cjkMajority("新生儿糖尿病母亲"))
        assertFalse(OcrText.cjkMajority("Newborn of diabetic mother"))
        // A stray misread character does not make an English line Chinese.
        assertFalse(OcrText.cjkMajority("Growth 生长"))
        assertFalse(OcrText.cjkMajority(""))
    }

    @Test
    fun the_english_reading_wins_a_latin_line_and_the_chinese_one_a_han_line() {
        // The Chinese graph reads English welded into one run, and the
        // English graph has no Han classes at all: the two together name
        // the page's script.
        val en = Pair("Growth rate is nearly equal", 0.98f)
        val zh = Pair("Growthrateisnearlyequal", 0.96f)
        val (text, score) = OcrText.pick(en, zh, latin = true, cjk = false)
        assertEquals("Growth rate is nearly equal", text)
        assertTrue(kotlin.math.abs(score - 0.98f) < 0.001f)

        val en2 = Pair("lnll", 0.62f)
        val zh2 = Pair("新生儿糖尿病母亲", 0.97f)
        val (text2, score2) = OcrText.pick(en2, zh2, latin = false, cjk = true)
        assertEquals("新生儿糖尿病母亲", text2)
        assertTrue(kotlin.math.abs(score2 - 0.97f) < 0.001f)
    }

    @Test
    fun the_page_settles_on_its_script_after_a_few_lines() {
        val page = OcrText.PageScript()
        repeat(4) { page.vote(latin = true, cjk = false) }
        assertEquals(OcrText.Script.Latin, page.current())
        assertNull("four lines do not settle it yet", page.chosen)
        page.vote(latin = true, cjk = false)
        assertEquals(OcrText.Script.Latin, page.chosen)

        val cjkPage = OcrText.PageScript()
        cjkPage.vote(latin = false, cjk = true)
        cjkPage.vote(latin = true, cjk = false)
        cjkPage.vote(latin = false, cjk = true)
        cjkPage.vote(latin = false, cjk = true)
        cjkPage.vote(latin = false, cjk = true)
        assertEquals(OcrText.Script.Cjk, cjkPage.chosen)
    }

    // MARK: - The CTC decode

    @Test
    fun the_ctc_decode_reads_the_dictionary_and_collapses_repeats() {
        // Three classes of dictionary plus PaddleOCR's appended space class:
        // class 0 blank, class 1 "a", class 2 "b", class 3 space.
        val dict = listOf("a", "b", "c")
        val classes = 4
        val steps = 4
        val logits = FloatArray(steps * classes)
        // step 0: "a"
        logits[0 * classes + 1] = 0.9f
        // step 1: "a" again — a repeat collapses to one character
        logits[1 * classes + 1] = 0.7f
        // step 2: blank — skipped
        logits[2 * classes + 0] = 0.99f
        // step 3: the space class
        logits[3 * classes + 3] = 0.8f
        val (text, score) = OcrText.decodeCtc(logits, steps, classes, dict)
        assertEquals("a ", text)
        assertTrue("score $score", kotlin.math.abs(score - 0.85f) < 0.001f)
    }

    @Test
    fun the_ctc_decode_reads_a_dictionary_without_a_space_class() {
        val dict = listOf("x", "y")
        val classes = 2
        val logits = FloatArray(2 * classes)
        logits[0 * classes + 1] = 0.6f // "x"
        logits[1 * classes + 0] = 0.9f // blank
        val (text, score) = OcrText.decodeCtc(logits, 2, classes, dict)
        assertEquals("x", text)
        assertTrue("score $score", kotlin.math.abs(score - 0.6f) < 0.001f)
    }

    @Test
    fun the_ctc_decode_refuses_a_model_that_disagrees_with_its_dictionary() {
        // Fewer classes than dictionary lines: the model and the dictionary
        // are not the same model — the line reads as nothing rather than as
        // the wrong characters.
        val (text, score) = OcrText.decodeCtc(FloatArray(4), 1, 2, listOf("a", "b", "c"))
        assertEquals("", text)
        assertEquals(0f, score, 0.0001f)
    }

    @Test
    fun the_ctc_decode_of_nothing_is_nothing() {
        val (text, score) = OcrText.decodeCtc(FloatArray(0), 0, 0, listOf("a"))
        assertEquals("", text)
        assertEquals(0f, score, 0.0001f)
    }

    // MARK: - The sentence-space repair

    @Test
    fun the_sentence_space_is_restored_after_a_word_and_a_full_stop() {
        assertEquals("cervix. Note", OcrText.restoreSentenceSpaces("cervix.Note"))
        assertEquals("Growth rate. Next", OcrText.restoreSentenceSpaces("Growth rate.Next"))
    }

    @Test
    fun abbreviations_and_file_names_keep_their_dot() {
        // A one-letter run is an abbreviation, not a sentence.
        assertEquals("e.g.Test", OcrText.restoreSentenceSpaces("e.g.Test"))
        // An uppercase before the dot is not a sentence either.
        assertEquals("MMR.Vax", OcrText.restoreSentenceSpaces("MMR.Vax"))
        // A digit after the dot is not a capitalised word.
        assertEquals("3.14Example", OcrText.restoreSentenceSpaces("3.14Example"))
        assertEquals("file.txt", OcrText.restoreSentenceSpaces("file.txt"))
    }

    // MARK: - The page join

    @Test
    fun the_modal_line_height_is_the_body_size() {
        val lines = listOf(
            OcrText.Line("a", 1f, 0f, 0f, 100f, 20f),
            OcrText.Line("b", 1f, 0f, 25f, 100f, 45f),
            OcrText.Line("c", 1f, 0f, 50f, 100f, 70f),
            OcrText.Line("d", 1f, 0f, 80f, 100f, 100f),
        )
        assertEquals(20f, OcrText.bodySize(lines), 0.001f)
    }

    @Test
    fun a_wide_gap_starts_a_new_paragraph() {
        val lines = listOf(
            OcrText.Line("first", 1f, 0f, 0f, 100f, 20f),
            OcrText.Line("tight", 1f, 0f, 22f, 100f, 42f),
            OcrText.Line("far", 1f, 0f, 80f, 100f, 100f),
        )
        val text = OcrText.joinLines(lines)
        assertEquals("first\ntight\n\nfar", text)
    }

    @Test
    fun the_paragraph_rule_is_eighty_percent_of_the_body_height() {
        val lines = listOf(
            OcrText.Line("first", 1f, 0f, 0f, 100f, 20f),
            OcrText.Line("next", 1f, 0f, 35f, 100f, 55f),
        )
        // The gap is 15 px against a 20 px body: 0.75 — inside the rule, so
        // no blank line.
        assertEquals("first\nnext", OcrText.joinLines(lines))
    }

    // MARK: - The script helpers

    @Test
    fun ascii_letters_are_what_the_english_graph_is_asked_for() {
        assertTrue(OcrText.hasAsciiLetters("Growth"))
        assertFalse(OcrText.hasAsciiLetters("新生儿"))
        assertFalse(OcrText.hasAsciiLetters("123 456"))
    }

    // MARK: - The tensor's floats

    @Test
    fun a_float_array_is_read_as_it_is() {
        // ORT Java 1.30 hands a float tensor back as a float[].
        val floats = OcrText.tensorFloats(floatArrayOf(0.5f, -1f, 2f))
        assertTrue(floats != null)
        assertEquals(3, floats!!.size)
        assertEquals(0.5f, floats[0], 0f)
        assertEquals(-1f, floats[1], 0f)
    }

    @Test
    fun a_nested_float_array_is_flattened_row_major() {
        // The device pass died here: ORT hands a MULTI-DIMENSIONAL tensor
        // back as a nested array (float[][][][] for the detector's map),
        // and a flat read would have thrown the page away.
        val nested = arrayOf(
            arrayOf(arrayOf(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f))),
            arrayOf(arrayOf(floatArrayOf(5f, 6f), floatArrayOf(7f, 8f))),
        )
        val floats = OcrText.tensorFloats(nested)
        assertTrue(floats != null)
        assertEquals(8, floats!!.size)
        assertEquals(1f, floats[0], 0f)
        assertEquals(4f, floats[3], 0f)
        assertEquals(8f, floats[7], 0f)
    }

    @Test
    fun a_float_buffer_is_read_too() {
        // Older ORT Java handed the same tensor back as a FloatBuffer.
        val buffer = java.nio.FloatBuffer.wrap(floatArrayOf(1f, 2f))
        val floats = OcrText.tensorFloats(buffer)
        assertTrue(floats != null)
        assertEquals(2, floats!!.size)
        assertEquals(2f, floats[1], 0f)
    }

    @Test
    fun a_double_tensor_is_narrowed_and_a_boxed_one_is_unboxed() {
        val doubles = OcrText.tensorFloats(doubleArrayOf(0.25, 0.5))
        assertTrue(doubles != null)
        assertEquals(0.25f, doubles!![0], 0f)
        val boxed = OcrText.tensorFloats(arrayOf<Any>(1f, 2.5f))
        assertTrue(boxed != null)
        assertEquals(2.5f, boxed!![1], 0f)
    }

    @Test
    fun anything_else_is_not_a_tensor_of_floats() {
        // The device pass died here: ORT's carrier was not the buffer the
        // code expected. Anything that is not numbers says so rather than
        // reading garbage.
        assertNull(OcrText.tensorFloats(null))
        assertNull(OcrText.tensorFloats("not a tensor"))
        assertNull(OcrText.tensorFloats(intArrayOf(1, 2)))
        assertNull(OcrText.tensorFloats(arrayOf<Any>(1f, "two")))
    }
}
