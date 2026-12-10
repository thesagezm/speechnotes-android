package com.speechnotes.app.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.speechnotes.app.data.LogStore
import com.speechnotes.app.logic.AppFiles

/**
 * The one OCR door the app opens.
 *
 * RapidOCR (PP-OCRv4 detection + PP-OCRv5 English recognition, the graphs
 * speechnotes-linux reads pages with) when its models are installed; ML Kit's
 * bundled Latin recognizer otherwise. Linux keeps the same shape: RapidOCR
 * first, the old reader behind it, and `available()` as the single gate.
 *
 * The switch is not a preference — it is what is on disk. Installing the OCR
 * models makes every scanned PDF and every imported photo read by the same
 * graphs the Linux app reads them with.
 */
object OcrEngine {

    /** Whether the RapidOCR models are installed and usable. */
    fun rapidOcrInstalled(): Boolean = RapidOcr.isAvailable(AppFiles.ocrDir)

    /** Which engine reads a page right now — for the reader's badge and the logs. */
    fun engineLabel(): String = if (rapidOcrInstalled()) "RapidOCR" else "ML Kit"

    /**
     * Read one page. Returns the page's text, or null when nothing could be
     * read. The caller is already off the main thread.
     */
    suspend fun recognize(bitmap: Bitmap): String? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        if (rapidOcrInstalled()) {
            val text = runCatching {
                val lines = RapidOcr.recognize(AppFiles.ocrDir, bitmap.toRgbImage())
                OcrText.joinLines(lines)
            }.getOrElse { e ->
                LogStore.error("RapidOcr: the page would not read — ${e.message}")
                null
            }
            if (!text.isNullOrBlank()) return text
            // A page RapidOCR could not read is worth one more try with the
            // bundled recognizer: the graphs disagree on photographs more
            // often than they disagree on scans.
            return recognizeWithMlKit(bitmap)
        }
        return recognizeWithMlKit(bitmap)
    }

    /** The bundled recognizer — the fallback, and the reader of the last resort. */
    private suspend fun recognizeWithMlKit(bitmap: Bitmap): String? {
        val recognizer = TextRecognition.getClient(
            TextRecognizerOptions.Builder().build(),
        )
        return try {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                val image = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(image)
                    .addOnSuccessListener { text -> cont.resume(text.text) { _ -> } }
                    .addOnFailureListener { cont.resume(null) { _ -> } }
            }
        } finally {
            runCatching { recognizer.close() }
        }
    }

    /** A bitmap as the engine's plain RGB buffer. */
    fun Bitmap.toRgbImage(): RgbImage {
        val w = width
        val h = height
        val pixels = IntArray(w * h)
        getPixels(pixels, 0, w, 0, 0, w, h)
        val data = ByteArray(w * h * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            val o = i * 3
            data[o] = ((p shr 16) and 0xFF).toByte()
            data[o + 1] = ((p shr 8) and 0xFF).toByte()
            data[o + 2] = (p and 0xFF).toByte()
        }
        return RgbImage(w, h, data)
    }

    /** Closes the ML Kit recognizer, if one is open. */
    fun close() {
        // The fallback opens and closes its recognizer per page; nothing to
        // release here yet — the hook exists so the door stays symmetrical.
    }
}
