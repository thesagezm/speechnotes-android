package com.speechnotes.app.logic

import kotlin.math.roundToInt

/**
 * One long-running transfer's live position, in whatever unit it measures:
 * BYTES for a download or a file copy, ROWS for an archive being packaged or
 * pages being recognized. [label] is what the surface shows beside the bar
 * (a file name, or "Packaging notes…").
 *
 * The app has half a dozen transfer surfaces (model downloads, the book
 * import copy, BookDrop send/receive, the .jex archive, PDF OCR). Every one
 * of them reports through this one shape so a progress surface never has to
 * re-derive the fraction — and never shows a fake one: an unknown total
 * ([TransferProgress.fraction] returning null) is the honest "we cannot say
 * how far along this is" state, and every bar renders it as indeterminate.
 */
data class ProgressSample(
    val label: String,
    val done: Long,
    val total: Long,
) {
    val fraction: Double?
        get() = TransferProgress.fraction(done, total)

    val percent: Int?
        get() = TransferProgress.percent(fraction)

    val indeterminate: Boolean
        get() = fraction == null
}

/** The single byte/row fraction rule every progress surface reports through. */
object TransferProgress {

    /**
     * [done] of [total], as 0.0..1.0 — or null when the total is unknown
     * (0 or negative), which is the only case where a bar must not claim a
     * determinate position. Overshoot clamps to 1.0: a download whose
     * Content-Length lied (or a resumed file whose bytes came back
     * differently) must not push the flow past its range.
     */
    fun fraction(done: Long, total: Long): Double? {
        if (total <= 0L) return null
        val safe = if (done < 0L) 0L else done
        return (safe.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
    }

    /** Whole-percent form of [fraction]; null stays null (indeterminate). */
    fun percent(fraction: Double?): Int? =
        fraction?.let { (it.coerceIn(0.0, 1.0) * 100).roundToInt() }

    /** True when a surface can honestly show a determinate position. */
    fun isDeterminate(done: Long, total: Long): Boolean = total > 0L
}