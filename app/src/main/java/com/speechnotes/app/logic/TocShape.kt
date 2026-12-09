package com.speechnotes.app.logic

import com.speechnotes.app.model.Book
import com.speechnotes.app.model.BookTocEntry

/**
 * The TOC-shape revision that a manifest's rows were parsed under.
 *
 * TOC depth (BookTocEntry.depth) landed in revision
 * [CURRENT] — Android's NCX/nav delegate used to flatten every row, so
 * every book imported before it carries a table of contents that is
 * genuinely flat as far as anyone can tell. Because "flat" and "flat by
 * data loss" look identical on the shelf, the reader has to re-parse those
 * books once to find out (see Book.tocVersion).
 */
object TocShape {

    /** The revision whose parse carries a real per-row parent-chain depth. */
    const val CURRENT: Int = 1

    /**
     * True when [book] was parsed before depth existed, so its Contents
     * sheet is rendering a nested table flat and the file should be
     * re-parsed once.
     *
     * Only EPUBs: the doc formats' readers (a MOBI's CNCX, an FB2's section
     * tree) already produced depth, and PDF rows come from an outline walk
     * that also carried it. An empty TOC is never "stale" — there is
     * nothing to indent either way, and re-parsing an EPUB to learn that
     * its table is genuinely empty is work for no result.
     */
    fun needsBackfill(book: Book): Boolean =
        book.format == Book.FORMAT_EPUB &&
            book.toc.isNotEmpty() &&
            book.tocVersion < CURRENT

    /**
     * Copy the depth of a freshly parsed table onto the STORED rows.
     *
     * The stored rows stay the truth for labels and destinations — the
     * re-parse only ever supplies depth, so it can never silently rewrite
     * the shelf. Returns null when the two tables disagree in size (the
     * file on disk is not the file that was imported), and the caller
     * keeps the old table.
     *
     * THE KEY IS THE FULL HREF, fragment included. Stripping the fragment
     * collapses every anchored row of the same chapter onto one map entry
     * (Volume 1 / Part I / Chapter 1 / Section 1 all live in ch1.xhtml),
     * so the last row's depth won and the whole chapter came out at one
     * level. A row whose stored href is null (its spine match failed at
     * import) falls back to its position — the re-parse walks the same file
     * in the same order.
     */
    fun mergeDepth(
        stored: List<BookTocEntry>,
        parsed: List<EpubTocEntry>,
    ): List<BookTocEntry>? {
        if (stored.size != parsed.size) return null
        val depthByHref = parsed.associate { it.href to it.depth }
        return stored.mapIndexed { i, entry ->
            val depth = entry.href?.let { depthByHref[it] } ?: parsed.getOrNull(i)?.depth
            entry.copy(depth = depth ?: entry.depth)
        }
    }
}