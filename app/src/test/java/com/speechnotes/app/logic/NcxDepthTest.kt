package com.speechnotes.app.logic

import com.speechnotes.app.model.Book
import com.speechnotes.app.model.BookTocEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * LINUX-TOC-PORT: the NCX parent-chain depth (and the EPUB3 nav's <ol>
 * nesting) must survive the parse, because the Contents sheet indents by it.
 *
 * BEFORE this fix `NcxDelegate` walked `getElementsByTagName("navPoint")` —
 * a FLAT list, so a nested table-of-contents came out with every row at
 * depth 0 and the sheet rendered N identical, unindented rows. That is
 * exactly what a 400-row medical-professional table of contents looks like
 * on the reader, and the user's report behind the unit.
 *
 * Pins a nested NCX with the shape Linux commits `75f1ce9` pins
 * (`a_nested_ncx_keeps_every_row_its_own_label_and_its_own_depth`):
 * Volume 1 / Part I / Chapter 1 / Section 1, depths 0..3.
 */
class NcxDepthTest {

    /** Builds a one-file EPUB whose OPF points at [ncxText]. */
    private fun ncxEpub(ncxText: String): ByteArray {
        val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>Nested TOC</dc:title>
  </metadata>
  <manifest>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="c1"/>
    <itemref idref="c2"/>
  </spine>
</package>"""
        val container = """<?xml version="1.0" encoding="UTF-8"?>
<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"""
        val ch1 = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>1</title></head><body><p>Body one.</p></body></html>"""
        val ch2 = ch1.replace("Body one.", "Body two.")
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"));
            zip.write("application/epub+zip".toByteArray()); zip.closeEntry()
            fun add(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("META-INF/container.xml", container)
            add("OEBPS/content.opf", opf)
            add("OEBPS/toc.ncx", ncxText)
            add("OEBPS/ch1.xhtml", ch1)
            add("OEBPS/ch2.xhtml", ch2)
        }
        return out.toByteArray()
    }

    private val nestedNcx = """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head/>
  <docTitle><text>Nested TOC</text></docTitle>
  <navMap>
    <navPoint id="vol1" playOrder="1">
      <navLabel><text>Volume 1</text></navLabel>
      <content src="ch1.xhtml"/>
      <navPoint id="part1" playOrder="2">
        <navLabel><text>Part I</text></navLabel>
        <content src="ch1.xhtml#part1"/>
        <navPoint id="ch1" playOrder="3">
          <navLabel><text>Chapter 1</text></navLabel>
          <content src="ch1.xhtml#ch1"/>
          <navPoint id="sec1" playOrder="4">
            <navLabel><text>Section 1</text></navLabel>
            <content src="ch1.xhtml#sec1"/>
          </navPoint>
        </navPoint>
      </navPoint>
    </navPoint>
    <navPoint id="ch2" playOrder="5">
      <navLabel><text>Chapter 2</text></navLabel>
      <content src="ch2.xhtml"/>
    </navPoint>
  </navMap>
</ncx>"""

    /** A flat NCX — every row must still be depth 0 (no invented nesting). */
    private val flatNcx = """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head/>
  <docTitle><text>Flat TOC</text></docTitle>
  <navMap>
    <navPoint id="a" playOrder="1"><navLabel><text>Alpha</text></navLabel><content src="ch1.xhtml"/></navPoint>
    <navPoint id="b" playOrder="2"><navLabel><text>Beta</text></navLabel><content src="ch2.xhtml"/></navPoint>
  </navMap>
</ncx>"""

    @Test
    fun `a nested ncx keeps every row its own label and its own depth`() {
        val zip = ZipReader.parse(ncxEpub(nestedNcx))!!
        val info = EpubParser.parse(zip)
        val labels = info.toc.map { it.label to it.depth }
        assertEquals(
            listOf(
                "Volume 1" to 0,
                "Part I" to 1,
                "Chapter 1" to 2,
                "Section 1" to 3,
                "Chapter 2" to 0,
            ),
            labels,
        )
    }

    @Test
    fun `a nested ncx keeps every row in document order`() {
        // Depth must be counted off the parent chain, NOT off a
        // document-order index: a nested row at position 4 can be depth 3.
        val zip = ZipReader.parse(ncxEpub(nestedNcx))!!
        val info = EpubParser.parse(zip)
        assertEquals("Section 1", info.toc[3].label)
        assertEquals(3, info.toc[3].depth)
    }

    @Test
    fun `a nested ncx resolves every href and keeps its fragment`() {
        val zip = ZipReader.parse(ncxEpub(nestedNcx))!!
        val info = EpubParser.parse(zip)
        assertEquals("OEBPS/ch1.xhtml", info.toc[0].href)
        assertEquals("OEBPS/ch1.xhtml#part1", info.toc[1].href)
        assertEquals("OEBPS/ch1.xhtml#ch1", info.toc[2].href)
        assertEquals("OEBPS/ch1.xhtml#sec1", info.toc[3].href)
        assertEquals("OEBPS/ch2.xhtml", info.toc[4].href)
    }

    @Test
    fun `a flat ncx still reports every row at depth zero`() {
        val zip = ZipReader.parse(ncxEpub(flatNcx))!!
        val info = EpubParser.parse(zip)
        assertTrue("a flat NCX must not invent nesting", info.toc.all { it.depth == 0 })
        assertEquals(listOf("Alpha", "Beta"), info.toc.map { it.label })
    }

    @Test
    fun `the nav delegate counts ol nesting as depth`() {
        // The EPUB3 nav route takes precedence when a manifest carries a
        // `nav` item; it must carry depth the same way.
        val nav = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Nav</title></head>
<body>
  <nav epub:type="toc">
    <ol>
      <li><a href="ch1.xhtml">Volume 1</a>
        <ol>
          <li><a href="ch1.xhtml#p1">Part I</a>
            <ol>
              <li><a href="ch1.xhtml#c1">Chapter 1</a>
                <ol>
                  <li><a href="ch1.xhtml#s1">Section 1</a></li>
                </ol>
              </li>
            </ol>
          </li>
        </ol>
      </li>
    </ol>
    <ol>
      <li><a href="ch2.xhtml">Chapter 2</a></li>
    </ol>
  </nav>
</body>
</html>"""
        val entries = EpubParser.NavDelegate.run(nav)
        assertEquals(
            listOf(
                "Volume 1" to 0,
                "Part I" to 1,
                "Chapter 1" to 2,
                "Section 1" to 3,
                "Chapter 2" to 0,
            ),
            entries.map { it.label to it.depth },
        )
    }

    @Test
    fun `an unreadable ncx yields no rows rather than a crash`() {
        val zip = ZipReader.parse(ncxEpub("<ncx"))!!
        // The NCX route fails, and there is no nav route either, so the TOC
        // is simply empty — never a partial table and never an exception.
        assertTrue(EpubParser.parse(zip).toc.isEmpty())
    }
}

/**
 * The one-shot back-fill rule: which stored manifests are stale, and which
 * are not worth re-parsing at all.
 */
class TocShapeTest {

    private fun book(
        format: String,
        toc: List<BookTocEntry>,
        tocVersion: Int,
    ) = com.speechnotes.app.model.Book(
        id = "b1",
        format = format,
        toc = toc,
        tocVersion = tocVersion,
    )

    private val nested = listOf(
        BookTocEntry("Volume 1", 0, depth = 0, href = "ch1.xhtml"),
        BookTocEntry("Part I", 0, depth = 1, href = "ch1.xhtml#p1"),
    )

    @Test
    fun `a pre-depth epub needs the backfill`() {
        assertTrue(TocShape.needsBackfill(book(Book.FORMAT_EPUB, nested, tocVersion = 0)))
    }

    @Test
    fun `a current epub does not`() {
        // Stamped once, and never re-parsed again.
        assertTrue(!TocShape.needsBackfill(book(Book.FORMAT_EPUB, nested, tocVersion = TocShape.CURRENT)))
    }

    @Test
    fun `an empty toc is never stale`() {
        // There is nothing to indent either way — re-parsing an EPUB to
        // learn that its table is genuinely empty is work for no result.
        assertTrue(!TocShape.needsBackfill(book(Book.FORMAT_EPUB, emptyList(), tocVersion = 0)))
    }

    @Test
    fun `non-epub formats never need it`() {
        // MOBI/FB2/PDF readers already produced depth, so a stored flat
        // table there is the book's own shape, not data loss.
        assertTrue(!TocShape.needsBackfill(book("mobi", nested, tocVersion = 0)))
        assertTrue(!TocShape.needsBackfill(book(Book.FORMAT_PDF, nested, tocVersion = 0)))
    }

    @Test
    fun `a manifest with no version field decodes as stale`() {
        // THE DEFAULT IS 0, NOT THE CURRENT REVISION. A manifest written
        // before tocVersion existed has no value for it, so it decodes to
        // the default — and that default has to mean "parsed before depth
        // existed", or the back-fill never fires for exactly the books
        // that need it.
        val decoded = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
        }.decodeFromString<Book>(
            """{"id":"b1","format":"epub","toc":[{"label":"Volume 1","chapterIndex":0}]}""",
        )
        assertEquals(0, decoded.tocVersion)
        assertTrue(TocShape.needsBackfill(decoded))
    }

    @Test
    fun `the backfill merges depth by the full href fragment included`() {
        // THE KEY IS THE FULL HREF. Four rows of the same chapter
        // (Volume 1 / Part I / Chapter 1 / Section 1 all live in
        // ch1.xhtml) must keep their OWN depth — keying by the href
        // without its fragment collapses them onto one row's depth and
        // the whole chapter comes out at one level.
        val stored = listOf(
            BookTocEntry("Volume 1", 0, depth = 0, href = "OEBPS/ch1.xhtml"),
            BookTocEntry("Part I", 0, depth = 0, href = "OEBPS/ch1.xhtml#part1"),
            BookTocEntry("Chapter 1", 0, depth = 0, href = "OEBPS/ch1.xhtml#ch1"),
            BookTocEntry("Section 1", 0, depth = 0, href = "OEBPS/ch1.xhtml#sec1"),
            BookTocEntry("Chapter 2", 1, depth = 0, href = "OEBPS/ch2.xhtml"),
        )
        val parsed = listOf(
            EpubTocEntry("Volume 1", "OEBPS/ch1.xhtml", depth = 0),
            EpubTocEntry("Part I", "OEBPS/ch1.xhtml#part1", depth = 1),
            EpubTocEntry("Chapter 1", "OEBPS/ch1.xhtml#ch1", depth = 2),
            EpubTocEntry("Section 1", "OEBPS/ch1.xhtml#sec1", depth = 3),
            EpubTocEntry("Chapter 2", "OEBPS/ch2.xhtml", depth = 0),
        )
        val merged = TocShape.mergeDepth(stored, parsed)!!
        assertEquals(listOf(0, 1, 2, 3, 0), merged.map { it.depth })
        // The stored labels and destinations are untouched.
        assertEquals(stored.map { it.label }, merged.map { it.label })
        assertEquals(stored.map { it.href }, merged.map { it.href })
    }

    @Test
    fun `the backfill keeps the old table when the row counts disagree`() {
        val stored = listOf(BookTocEntry("Volume 1", 0, depth = 0, href = "ch1.xhtml"))
        val parsed = listOf(
            EpubTocEntry("Volume 1", "ch1.xhtml", depth = 0),
            EpubTocEntry("Part I", "ch1.xhtml#p1", depth = 1),
        )
        assertEquals(null, TocShape.mergeDepth(stored, parsed))
    }

    @Test
    fun `a stored row with no href falls back to its position`() {
        val stored = listOf(
            BookTocEntry("Volume 1", 0, depth = 0, href = null),
            BookTocEntry("Chapter 2", 1, depth = 0, href = null),
        )
        val parsed = listOf(
            EpubTocEntry("Volume 1", "ch1.xhtml", depth = 0),
            EpubTocEntry("Chapter 2", "ch2.xhtml", depth = 0),
        )
        val merged = TocShape.mergeDepth(stored, parsed)!!
        assertEquals(listOf(0, 0), merged.map { it.depth })
    }
}