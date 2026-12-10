package com.speechnotes.app.ocr

/**
 * The shape of an OCR run over a book.
 *
 * Recognition is the slowest thing the app does — a scanned page costs a
 * second or more — so the run is deliberately NOT "the whole book at
 * once": it goes in small batches, publishes where it is, and can be
 * stopped at any page. Everything here is pure so the rules are pinned by
 * JVM tests.
 */
object OcrJob {

    /**
     * How many pages a batch recognizes before the job yields and
     * publishes its progress.
     *
     * Twelve pages is about ten seconds of work on a scan: long enough
     * that the per-page work is not drowned by bookkeeping, short enough
     * that a Stop lands within a second or two.
     */
    const val BATCH_PAGES = 12

    /**
     * The page ranges the job walks, in order. Empty for an empty
     * document.
     */
    fun batches(pageCount: Int, batchSize: Int = BATCH_PAGES): List<IntRange> {
        if (pageCount <= 0 || batchSize <= 0) return emptyList()
        val out = ArrayList<IntRange>()
        var start = 0
        while (start < pageCount) {
            val end = minOf(start + batchSize - 1, pageCount - 1)
            out.add(start..end)
            start = end + 1
        }
        return out
    }

    /**
     * Where the run is. Null while no run is going on.
     *
     * [done] counts the pages that have been READ (cached pages count —
     * they are read, they just cost nothing this time), [total] the pages
     * the document has.
     */
    data class Progress(val done: Int, val total: Int, val running: Boolean) {

        /** How far along the run is, 0..1. */
        val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)

        /** The line the reader shows. */
        fun label(): String = when {
            running -> "Recognizing page $done of $total"
            done >= total && total > 0 -> "Recognized all $total pages"
            else -> "Recognized $done of $total pages"
        }
    }

    /**
     * What the one button in the OCR row does.
     *
     * One button, one job: a run that never started starts; a run in flight
     * stops; a run that was stopped halfway continues and keeps what it
     * read; a run that finished everything starts over from scratch (its
     * pages are thrown away and read again — the case where the pages were
     * read with the wrong model).
     */
    enum class Action { START, RESUME, RERUN, STOP }

    /** The button's job, given where the run stands. */
    fun actionFor(progress: Progress?): Action = when {
        progress == null -> Action.START
        progress.running -> Action.STOP
        progress.total > 0 && progress.done >= progress.total -> Action.RERUN
        else -> Action.RESUME
    }
}
