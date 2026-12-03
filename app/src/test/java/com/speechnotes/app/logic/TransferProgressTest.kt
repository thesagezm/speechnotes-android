package com.speechnotes.app.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins for the one fraction rule every transfer surface reports through
 * (PROGRESS-INDICATORS). The contract that matters: an unknown total is NOT
 * a zero-fraction — a bar that shows 0% while bytes move reads as "it is
 * stuck", and a bar that shows 80% with no bytes behind it lies.
 */
class TransferProgressTest {

    @Test
    fun `unknownTotalHasNoFraction`() {
        assertNull(TransferProgress.fraction(0, 0))
        assertNull(TransferProgress.fraction(512, 0))
        assertNull(TransferProgress.fraction(512, -1))
        assertFalse(TransferProgress.isDeterminate(512, 0))
    }

    @Test
    fun `knownTotalYieldsItsFraction`() {
        assertEquals(0.0, TransferProgress.fraction(0, 1000)!!, 1e-9)
        assertEquals(0.5, TransferProgress.fraction(500, 1000)!!, 1e-9)
        assertEquals(1.0, TransferProgress.fraction(1000, 1000)!!, 1e-9)
        assertTrue(TransferProgress.isDeterminate(1, 1))
    }

    @Test
    fun `overshootClampsToOne`() {
        // A Content-Length that lied, or a resumed transfer that came back
        // differently: the flow stays in range so a bar cannot overflow.
        assertEquals(1.0, TransferProgress.fraction(5000, 1000)!!, 1e-9)
        assertEquals(100, TransferProgress.percent(TransferProgress.fraction(5000, 1000))!!)
    }

    @Test
    fun `negativeDoneIsZeroNotNegative`() {
        // received == -1 is the receiver's "the peer hung up" marker.
        assertEquals(0.0, TransferProgress.fraction(-1, 1000)!!, 1e-9)
        assertEquals(0, TransferProgress.percent(TransferProgress.fraction(-1, 1000))!!)
    }

    @Test
    fun `percentRoundsToTheNearestWholeNumber`() {
        assertNull(TransferProgress.percent(null))
        assertEquals(0, TransferProgress.percent(0.0))
        assertEquals(0, TransferProgress.percent(TransferProgress.fraction(0, 3)))
        assertEquals(33, TransferProgress.percent(TransferProgress.fraction(1, 3)))
        assertEquals(67, TransferProgress.percent(TransferProgress.fraction(2, 3)))
        assertEquals(100, TransferProgress.percent(TransferProgress.fraction(3, 3)))
        assertEquals(50, TransferProgress.percent(0.5))
        assertEquals(99, TransferProgress.percent(0.986))
    }

    @Test
    fun `percentOutOfRangeInputIsCoerced`() {
        assertEquals(0, TransferProgress.percent(-0.5))
        assertEquals(100, TransferProgress.percent(1.9))
    }

    @Test
    fun `progressSampleCarriesItsLabelAndUnit`() {
        val bytes = ProgressSample("Ulysses.m4b", 30, 100)
        assertEquals(0.3, bytes.fraction!!, 1e-9)
        assertEquals(30, bytes.percent!!)
        assertFalse(bytes.indeterminate)
    }

    @Test
    fun `progressSampleWithAnUnknownTotalIsIndeterminate`() {
        // The BookDrop receive of a file whose sender declared no size, and
        // the first frames of an import copy before the size is known.
        val unknown = ProgressSample("notes.jex", 4096, 0)
        assertNull(unknown.fraction)
        assertNull(unknown.percent)
        assertTrue(unknown.indeterminate)
    }

    @Test
    fun `progressSampleReportsCompletionNotAlmost`() {
        val last = ProgressSample("book.epub", 4, 4)
        assertEquals(1.0, last.fraction!!, 1e-9)
        assertEquals(100, last.percent!!)
    }
}