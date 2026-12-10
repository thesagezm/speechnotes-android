package com.speechnotes.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shape of an OCR run over a book: the batch size, the pages each
 * batch covers, and what the progress line says.
 */
class OcrJobTest {

    @Test
    fun batches_cover_every_page_in_order() {
        val batches = OcrJob.batches(30)
        assertEquals(3, batches.size)
        assertEquals(0..11, batches[0])
        assertEquals(12..23, batches[1])
        assertEquals(24..29, batches[2])
        // Every page is in exactly one batch.
        val pages = batches.flatMap { it.toList() }
        assertEquals((0 until 30).toList(), pages)
    }

    @Test
    fun batches_handle_the_awkward_sizes() {
        assertTrue(OcrJob.batches(0).isEmpty())
        assertEquals(listOf(0..0), OcrJob.batches(1))
        val exact = OcrJob.batches(24)
        assertEquals(2, exact.size)
        assertEquals(0..11, exact[0])
        assertEquals(12..23, exact[1])
        // A batch size of one is degenerate but legal.
        assertEquals(listOf(0..0, 1..1), OcrJob.batches(2, batchSize = 1))
    }

    @Test
    fun a_stopped_run_keeps_what_it_read() {
        // Twelve pages in, the job is stopped: the line the reader shows
        // says how far it got, and it is no longer running.
        val stopped = com.speechnotes.app.ocr.OcrJob.Progress(done = 12, total = 300, running = false)
        assertEquals("Recognized 12 of 300 pages", stopped.label())
        assertEquals(12f / 300f, stopped.fraction, 0.0001f)
    }

    @Test
    fun a_running_run_names_the_page_it_is_on() {
        val running = com.speechnotes.app.ocr.OcrJob.Progress(done = 12, total = 300, running = true)
        assertEquals("Recognizing page 12 of 300", running.label())
    }

    @Test
    fun a_finished_run_says_so() {
        val done = com.speechnotes.app.ocr.OcrJob.Progress(done = 300, total = 300, running = false)
        assertEquals("Recognized all 300 pages", done.label())
        assertEquals(1f, done.fraction, 0.0001f)
    }

    @Test
    fun the_fraction_never_leaves_zero_to_one() {
        val over = com.speechnotes.app.ocr.OcrJob.Progress(done = 400, total = 300, running = true)
        assertEquals(1f, over.fraction, 0.0001f)
        val empty = com.speechnotes.app.ocr.OcrJob.Progress(done = 0, total = 0, running = false)
        assertEquals(0f, empty.fraction, 0.0001f)
        assertFalse(empty.running)
    }

    @Test
    fun twelve_pages_is_roughly_ten_seconds_of_work() {
        // The reason the batch is twelve, pinned so a change to it is a
        // decision rather than a drift: at a second a page (a scan on a
        // phone) that is a batch short enough to Stop between, long enough
        // that the bookkeeping is not the cost.
        assertEquals(12, OcrJob.BATCH_PAGES)
    }

    @Test
    fun the_button_starts_a_run_that_never_began() {
        assertEquals(OcrJob.Action.START, OcrJob.actionFor(null))
    }

    @Test
    fun the_button_stops_a_run_in_flight() {
        assertEquals(
            OcrJob.Action.STOP,
            OcrJob.actionFor(OcrJob.Progress(done = 17, total = 60, running = true)),
        )
    }

    @Test
    fun the_button_continues_a_stopped_run() {
        // "Resume" continues and keeps what it read — a stopped run is not
        // a finished one.
        assertEquals(
            OcrJob.Action.RESUME,
            OcrJob.actionFor(OcrJob.Progress(done = 22, total = 60, running = false)),
        )
    }

    @Test
    fun the_button_starts_over_when_every_page_was_read() {
        // "Re-run" throws the pages away and reads them again — the case
        // where the run read them with the wrong model.
        assertEquals(
            OcrJob.Action.RERUN,
            OcrJob.actionFor(OcrJob.Progress(done = 60, total = 60, running = false)),
        )
    }

    @Test
    fun a_run_with_no_pages_is_not_a_finished_run() {
        assertEquals(
            OcrJob.Action.RESUME,
            OcrJob.actionFor(OcrJob.Progress(done = 0, total = 0, running = false)),
        )
    }
}