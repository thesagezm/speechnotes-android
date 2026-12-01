package com.speechnotes.app.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SelectionOffsetMapper: the bridge between "the reader selected this" and
 * "the engine starts reading here". The surfaces and the engine never read
 * the same bytes, so the mapper's whole job is to survive the difference
 * (whitespace) and refuse everything else.
 *
 * The cases are ported from speechnotes-ios's
 * `Packages/SpeechLogic/Tests/SpeechLogicTests/SelectionOffsetMapperTests.swift`
 * — the iOS reference is the contract, so both platforms resolve the same
 * passage to the same offset.
 */
class SelectionOffsetMapperTest {

    // MARK: - The happy path

    @Test
    fun exactBlockMapsToItsOwnOffset() {
        // "The first sentence. " is 20 UTF-16 units, so the second sentence
        // starts at 20.
        val speech = "The first sentence. The second sentence. The third sentence."
        val block = "The second sentence."
        assertEquals(20, SelectionOffsetMapper.speechOffset(block, 0, speech))
    }

    @Test
    fun intraBlockOffsetIsAdded() {
        // "Alpha " is 6 units; "beta " starts at 6, so "gamma" starts at 11.
        val speech = "Alpha beta gamma delta."
        val block = "beta gamma"
        assertEquals(11, SelectionOffsetMapper.speechOffset(block, 5, speech))
    }

    @Test
    fun offsetAtTheEndOfTheBlockResolves() {
        // "Alpha beta" ends at 10 — the space before "gamma" in the speech
        // text.
        val speech = "Alpha beta gamma."
        val block = "Alpha beta"
        assertEquals(10, SelectionOffsetMapper.speechOffset(block, block.length, speech))
    }

    // MARK: - Whitespace differences (the reason this module exists)

    @Test
    fun newlinesInTheBlockMatchSpacesInTheSpeechText() {
        val speech = "One two three four five."
        val block = "two\nthree\nfour"
        // The speech text holds "two three four" starting after "One ".
        assertEquals(4, SelectionOffsetMapper.speechOffset(block, 0, speech))
    }

    @Test
    fun collapsedWhitespaceRunDoesNotShiftLaterOffsets() {
        val speech = "One two three."
        val block = "One   two"
        // The block's "w" (offset 7 — the run occupies 3, 4 and 5) is the
        // speech text's "w" at 5: the collapsed run must not move it.
        assertEquals(5, SelectionOffsetMapper.speechOffset(block, 7, speech))
    }

    @Test
    fun leadingAndTrailingWhitespaceIsIgnored() {
        val speech = "The body of the article."
        val block = "\n\n  The body of the article.  \n"
        assertEquals(0, SelectionOffsetMapper.speechOffset(block, 0, speech))
    }

    @Test
    fun nonBreakingSpaceIsTreatedAsWhitespace() {
        val speech = "one two three"
        val block = "one\u00A0two"
        assertEquals(0, SelectionOffsetMapper.speechOffset(block, 0, speech))
    }

    // MARK: - Refusals

    @Test
    fun unknownBlockIsNull() {
        assertNull(
            SelectionOffsetMapper.speechOffset(
                "a sentence the engine never said", 0, "The engine said something else entirely.",
            ),
        )
    }

    @Test
    fun outOfRangeBlockOffsetIsNull() {
        assertNull(SelectionOffsetMapper.speechOffset("short", 99, "short text"))
    }

    @Test
    fun negativeBlockOffsetIsNull() {
        assertNull(SelectionOffsetMapper.speechOffset("short", -1, "short text"))
    }

    @Test
    fun emptyInputsAreNull() {
        assertNull(SelectionOffsetMapper.speechOffset("", 0, "text"))
        assertNull(SelectionOffsetMapper.speechOffset("text", 0, ""))
    }

    // MARK: - The selected-text fallback

    @Test
    fun selectedTextFallbackFindsThePassage() {
        val speech = "The quick brown fox jumps over the lazy dog."
        // "The quick " is 10 units.
        assertEquals(10, SelectionOffsetMapper.speechOffset("brown fox", speech))
    }

    @Test
    fun selectedTextFallbackIsNullWhenAbsent() {
        assertNull(SelectionOffsetMapper.speechOffset("not in here", "something else"))
    }

    @Test
    fun selectedTextFallbackSurvivesWhitespaceDifferences() {
        val speech = "The quick brown fox"
        assertEquals(4, SelectionOffsetMapper.speechOffset("quick\nbrown", speech))
    }

    // MARK: - The real pipeline (the DOM block against the EXTRACTED text)

    @Test
    fun mapsADomBlockOntoTheExtractedChapterText() {
        // What the reader actually does: the web surface reports the DOM's
        // own block text (indented, multi-line), the engine reads the
        // chapter's EXTRACTED text (one collapsed paragraph per block).
        val xhtml = "<html><body><p>First paragraph.</p><p>Second paragraph here.</p></body></html>"
        val speech = XhtmlText.plainText(xhtml)
        val domBlock = "  Second paragraph\n   here.  "
        val offset = SelectionOffsetMapper.speechOffset(domBlock, 0, speech)
        assertNotNull("the DOM block must be found in the extracted text", offset)
        val at = requireNotNull(offset)
        assertTrue(
            "the offset must land on the second paragraph",
            speech.substring(at).startsWith("Second paragraph here."),
        )
    }
}
