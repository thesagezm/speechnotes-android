package com.speechnotes.app.model

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * Book manifest — the persisted shape of an imported book. JSON field names
 * match the iOS app.
 */
@Serializable
data class Book(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val author: String? = null,
    val format: String = FORMAT_EPUB,
    /** Chapter labels from the spine / outline / headings / page ranges. */
    val chapters: List<BookChapter> = emptyList(),
    /** TOC rows (label, chapter index) for the reader's sidebar. */
    val toc: List<BookTocEntry> = emptyList(),
    /**
     * LINUX-TOC-PORT: the TOC-shape revision that produced [toc].
     *
     * TOC depth (BookTocEntry.depth) landed after books were already on the
     * shelf, so an existing manifest carries rows that are all depth 0 — the
     * reader would render a nested table flat forever. The mismatch is
     * caught once, on reader open, by a one-off Dispatchers.IO re-parse of
     * the file, and the revision is stamped here so the work happens exactly
     * once per book.
     *
     * THE DEFAULT IS 0, NOT THE CURRENT REVISION, and that is the whole
     * trick: a manifest written before this field existed has no value for
     * it, so it decodes to 0 — "parsed before depth existed" — and the
     * back-fill runs. Defaulting to the current revision would have made
     * every old book look already-fixed and the back-fill would never fire
     * for exactly the books that need it. A fresh import stamps the current
     * revision explicitly, because its rows were parsed WITH depth.
     */
    val tocVersion: Int = 0,
    /** 1-based last-opened chapter. */
    val position: Int = 1,
    /** Fraction within the chapter (EPUB CFI-backed on iOS; plain here). */
    val positionFraction: Double = 0.0,
    val hasCover: Boolean = false,
    val importError: String? = null,
    /** PDF: where pdfChapters came from (outline/headings/pages). */
    val pdfChapterSource: String? = null,
    /** Audiobook: per-file chapter list, when any. */
    val audioChapters: List<AudioChapter> = emptyList(),
    /** EPUB reader state. */
    val theme: String = "white",
    val fontSize: Int = 100,
    /** Last CFI (EPUB) — restored on reopen. */
    val cfi: String? = null,
    /**
     * epub: spine (chapter) count, snapshotted at import. iOS's
     * Book.spineCount — the shelf card's "N ch" meta and the reader's
     * chapter-stepper bounds read it, because the reader's own spine total
     * only arrives after the first relocation.
     */
    val spineCount: Int? = null,
    /**
     * Recycle bin (iOS Book.deletedAt): epoch millis when soft-deleted, null
     * while on the shelf. The book directory stays on disk for
     * RECYCLE_RETENTION_DAYS, so a mis-tap on a 3 GB audiobook is
     * recoverable; purge() is the one real removal.
     */
    val deletedAt: Long? = null,
    /**
     * Per-book Force-OCR toggle (iOS Book.forceOCR, v1.8.x): when true, PDF
     * chapter text comes from ML Kit recognition even where a native text
     * layer exists.
     *
     * DIVERGENCE from iOS: the iOS Book is Core Data / file-backed and its
     * Books are NOT JSON-interchangeable with the Android manifest — the
     * Android JSON field names here ("forceOCR"/"pdfIsScanned") are Android
     * local (the JSON contract with iOS covers notes + preference keys, not
     * book manifests).
     */
    val forceOCR: Boolean = false,
    /**
     * Set once a chapter had to be OCRed (no usable text layer — the
     * scanned-CamScanner shape). Drives the shelf's "Scanned — OCR" badge.
     */
    val pdfIsScanned: Boolean = false,
) {
    companion object {
        const val FORMAT_EPUB = "epub"
        const val FORMAT_PDF = "pdf"
        const val FORMAT_AUDIO = "audio"

        const val RECYCLE_RETENTION_DAYS = 30
    }

    val isDeleted: Boolean get() = deletedAt != null

    val recycleDaysRemaining: Int?
        get() {
            val binned = deletedAt ?: return null
            val days = ((System.currentTimeMillis() - binned) / 86_400_000L).toInt()
            return maxOf(0, RECYCLE_RETENTION_DAYS - days)
        }

    val formatLabel: String
        get() = when {
            format == FORMAT_EPUB -> "EPUB"
            format == FORMAT_PDF -> "PDF"
            format == FORMAT_AUDIO -> "Audiobook"
            // A headless doc format's label is its own extension — the
            // file's name is the format (mobi/azw3/fb2/rtf/html/txt/…).
            com.speechnotes.app.logic.DocFamily.isDocumentExtension(format) -> format.uppercase()
            else -> "Book"
        }
}

/** One speech unit of a book. */
@Serializable
data class BookChapter(
    val label: String,
    /** EPUB: spine href. PDF: 0-based start page. Audio: 0-based chapter index. */
    val href: String? = null,
    val startPage: Int = 0,
    val endPage: Int = 0,
)

/** TOC row for the reader sidebar.
 *
 *  [depth] carries the book's own nesting (a MOBI's CNCX levels, an FB2's
 *  section tree) so the contents list can indent the way the book did.
 *  [href] carries a book TOC's own target (the anchored EPUB href) when the
 *  row's destination is finer than a whole chapter — the Contents sheet
 *  jumps by href then, with [chapterIndex] as the fallback.
 *
 *  Both fields are Android-local: book manifests are not an iOS JSON
 *  contract (see Book.forceOCR). */
@Serializable
data class BookTocEntry(
    val label: String,
    val chapterIndex: Int,
    val depth: Int = 0,
    val href: String? = null,
)

/** Audiobook chapter from chpl/ID3 metadata. */
@Serializable
data class AudioChapter(val title: String, val startMs: Long, val endMs: Long)
