package com.speechnotes.app.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The speech-extraction contract over the shapes the app actually feeds it:
 * single-root documents AND the multi-root XHTML fragments the headless
 * doc parsers hand over as chapters (BookMobiParser, BookRtfParser, …).
 */
class XhtmlTextTest {

    @Test
    fun multi_root_fragment_extracts_every_paragraph() {
        // FMT-VERIFY-1 (Waydroid): the parse died at the second root and the
        // chapter's speech text was its first paragraph — the RTF diary spoke
        // only "January 4" of a four-paragraph chapter.
        val fragment = "<p>January 4</p>" +
            "<p>The pass opened after three days of snow.</p>" +
            "<p>January 9</p>" +
            "<p>The postman\u2019s dog follows the sled to the bend.</p>"
        val (text, completed) = XhtmlText.extract(fragment)
        assertTrue("fragment parse must complete", completed)
        assertTrue(text.contains("January 4"))
        assertTrue(text.contains("The pass opened after three days of snow."))
        assertTrue("later paragraphs must survive the second root", text.contains("January 9"))
        assertTrue(text.contains("The postman\u2019s dog follows the sled to the bend."))
    }

    @Test
    fun mobi_style_fragment_with_entities_extracts_completely() {
        // The mobi corpus shape: three roots, a numeric entity mid-text.
        val fragment = "<p>Chapter Three — The Letter</p>" +
            "<p>Dear stranger, the letter began. It spoke of debts that predated the town.&#39;</p>"
        val (text, completed) = XhtmlText.extract(fragment)
        assertTrue(completed)
        assertTrue(text.contains("Chapter Three — The Letter"))
        assertTrue(text.contains("debts that predated the town."))
        // The numeric entity resolved rather than leaking raw.
        assertTrue(!text.contains("&#39;"))
    }

    @Test
    fun declared_document_parses_untouched() {
        val doc = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><h1>One</h1><p>Body text.</p></body></html>"
        val (text, completed) = XhtmlText.extract(doc)
        assertTrue(completed)
        assertTrue(text.contains("One"))
        assertTrue(text.contains("Body text."))
    }

    @Test
    fun doctype_document_parses_untouched() {
        val doc = "<!DOCTYPE html>\n<html><body><p>Simple body.</p></body></html>"
        val (text, completed) = XhtmlText.extract(doc)
        assertTrue(completed)
        assertEquals("Simple body.", text.trim())
    }

    @Test
    fun undeclared_full_html_document_still_extracts() {
        // Real-world saves sometimes carry <html> without a declaration —
        // wrapping puts it inside <body>, which SAX reads without complaint.
        val doc = "<html><body><p>Nested but legal.</p></body></html>"
        val (text, completed) = XhtmlText.extract(doc)
        assertTrue(completed)
        assertTrue(text.contains("Nested but legal."))
    }

    @Test
    fun genuinely_broken_markup_stays_incomplete_not_thrown() {
        // The wrapper must not turn a hard failure into a crash — the old
        // partial-result contract (completed=false) still holds.
        val broken = "<p>Starts fine</p><p><unclosed>gibberish"
        val (text, completed) = XhtmlText.extract(broken)
        assertEquals(false, completed)
        assertTrue(text.contains("Starts fine"))
    }
}
