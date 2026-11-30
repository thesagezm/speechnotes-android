package com.speechnotes.app.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parsers against REAL calibre output — the fixtures elsewhere are
 * byte-wise hand-builds, but the books users actually import come from
 * calibre's converter. These files are the smallest calibre corpus that
 * exercises each parser's real branch: the hybrid MOBI6+KF8 pick, the KF8
 * flow splitter, the EPUB3 nav with ANCHORED hrefs (the fragment the TOC
 * fix must strip), htmlz's STORED zip.
 */
class CalibreRealFileTest {

    private fun read(name: String): ByteArray =
        javaClass.getResourceAsStream("/calibre/$name")!!.readBytes()

    @Test
    fun aRealCalibreHybridMobiParses() {
        val doc = BookMobiParser.parse(read("the-road.mobi"))
        // FMT-3: the CNCX offsets are RAW-text byte coordinates (the
        // <a filepos=…> values of the book's own contents), so the cuts
        // must be taken on the joined text before prepare() eats the
        // head/style bodies and the pagebreaks. Cutting the prepared text
        // instead drifted every cut 152 bytes early: chapter one opened
        // on chapter three's heading and chapter two's body was the
        // contents page itself. Both pins below hold the fix.
        assertEquals(3, doc.chapters.size)
        assertEquals(listOf("Chapter One — The Gate", "Chapter Two — The River", "Chapter Three — The Letter"), doc.chapters.mapNotNull { it.title })
        assertTrue("text decoded", doc.chapters[0].html.contains("farmer watched"))
        assertTrue(
            "the next chapter's heading must not leak into this body",
            !doc.chapters[0].html.contains("Chapter Two — The River"),
        )
        assertTrue(doc.chapters[1].html.contains("river ran backwards"))
        assertEquals(listOf("Chapter One — The Gate", "Chapter Two — The River", "Chapter Three — The Letter"), doc.toc.map { it.label })
    }

    @Test
    fun aRealCalibreAzw3Parses() {
        val doc = BookMobiParser.parse(read("the-road.azw3"))
        // Same raw-offset fix as the MOBI6 sibling: three publisher-cut
        // chapters now, titles from the publisher's own words. The third
        // chapter runs to the end of the text, so it carries the trailing
        // contents page — the file's, not the parse's.
        assertEquals(3, doc.chapters.size)
        assertEquals(listOf("Chapter One — The Gate", "Chapter Two — The River", "Chapter Three — The Letter"), doc.chapters.mapNotNull { it.title })
        assertTrue("text decoded", doc.chapters[1].html.contains("river ran backwards"))
        assertTrue(doc.chapters[2].html.contains("Dear stranger"))
    }

    @Test
    fun aRealCalibreEpubTocResolvesThroughTheSpineGate() {
        val zip = ZipReader.parse(read("the-road.epub"))!!
        val info = EpubParser.parse(zip)
        assertTrue("spine exists", info.spine.isNotEmpty())
        assertTrue("toc exists", info.toc.isNotEmpty())
        // Calibre's EPUB3 nav anchors deep into split files — the import
        // path matches the spine with the fragment stripped (the TOC fix).
        for (entry in info.toc) {
            val stem = entry.href.substringBefore('#')
            assertTrue(
                "toc href '$entry.href' has a spine entry for '$stem'",
                info.spine.contains(stem),
            )
        }
    }

    @Test
    fun aRealGutenbergTxtChapterizes() {
        val doc = BookTxtParser.parse(read("gutenberg-style.txt"))
        // The reference keeps the Gutenberg preamble as chapter 0 (verified
        // byte-identical against the Rust probe on this file) and chapterizes
        // the three "Chapter I/II/III." running headings after it.
        assertNull(doc.chapters[0].title)
        assertEquals("Chapter I. The Gate", doc.chapters[1].title)
        assertEquals(4, doc.chapters.size)
        assertTrue(doc.chapters[3].html.contains("Dear stranger"))
    }

    @Test
    fun aRealRtfParses() {
        val doc = BookRtfParser.parse(read("notes.rtf"))
        // No \info group in this file, so doc.title stays null (the Rust's
        // behavior — verified) — but the emphasis-heading heuristic made the
        // bold larger-font opening paragraph the chapter's title.
        assertNull(doc.title)
        assertEquals("Road Diary", doc.chapters[0].title)
        assertTrue(doc.chapters[0].html.contains("postman"))
    }

    @Test
    fun aRealFb2Parses() {
        val doc = BookFb2Parser.parse(read("story.fb2"))
        assertEquals("The Signal Lamp", doc.title)
        assertEquals("Ada", doc.author?.substringBefore(' ') ?: doc.author?.let { it.split(" ").first() })
        assertEquals(2, doc.chapters.size)
        assertEquals("One: The Tower", doc.chapters[0].title)
    }

    @Test
    fun aRealHtmlParses() {
        val doc = BookHtmlParser.parse(read("plain.html"))
        assertEquals("Field Notes", doc.title)
        assertTrue(doc.chapters.isNotEmpty())
    }

    @Test
    fun aRealHtmlzParses() {
        val doc = BookHtmlParser.parseHtmlz(read("field-notes.htmlz"))
        assertEquals("Field Notes", doc.title)
        assertEquals("W. Marsh", doc.author)
    }

    @Test
    fun theServedDocAnswersTheWholeCorpus() {
        for (pair in listOf(
            "the-road.mobi" to "mobi",
            "the-road.azw3" to "azw3",
            "gutenberg-style.txt" to "txt",
            "notes.rtf" to "rtf",
            "story.fb2" to "fb2",
            "plain.html" to "html",
            "field-notes.htmlz" to "htmlz",
        )) {
            val served = ServedBookDoc.parse(pair.second, read(pair.first))
            assertNotNull(served.read("chapter-0"))
            assertEquals("text/html", served.mimeFor("chapter-0"))
        }
    }
}
