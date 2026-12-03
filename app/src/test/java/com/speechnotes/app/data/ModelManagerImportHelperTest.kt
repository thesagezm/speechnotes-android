package com.speechnotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The raw: document-id shape the picker hands to [ModelManagerImportHelper.
 * openSourceStream]'s last fallback (FILE-PICKER-1). The downloads provider
 * documents a file as `raw:/storage/emulated/0/Download/book.epub`; the
 * fallback is the path behind the `raw:` prefix, and a document that is NOT
 * a raw: one (the normal `25:` media/download id) must yield null so the
 * file is never guessed from a document id.
 */
class ModelManagerImportHelperTest {

    @Test
    fun `rawDocumentPrefixYieldsTheFilePath`() {
        assertEquals(
            "/storage/emulated/0/Download/book.epub",
            ModelManagerImportHelper.rawDocumentPath("raw:/storage/emulated/0/Download/book.epub"),
        )
    }

    @Test
    fun `aMediaDocumentIdIsNotARawPath`() {
        assertNull(ModelManagerImportHelper.rawDocumentPath("25"))
        assertNull(ModelManagerImportHelper.rawDocumentPath("msf:42"))
        assertNull(ModelManagerImportHelper.rawDocumentPath("downloads:13"))
        assertNull(ModelManagerImportHelper.rawDocumentPath("raw:"))
        assertNull(ModelManagerImportHelper.rawDocumentPath("raw:"))
    }

    @Test
    fun `aRelativeRawTargetIsRefused`() {
        // "raw:relative/path" names nothing the filesystem can serve — a
        // guess here would create a wrong path, not a fallback.
        assertNull(ModelManagerImportHelper.rawDocumentPath("raw:relative/path"))
        assertNull(ModelManagerImportHelper.rawDocumentPath("raw:"))
    }

    @Test
    fun `aDeepPathSurvives`() {
        assertEquals(
            "/storage/emulated/0/Books/TEXTBOOK OF PEADIATRICS/vol 1/ch 3.epub",
            ModelManagerImportHelper.rawDocumentPath(
                "raw:/storage/emulated/0/Books/TEXTBOOK OF PEADIATRICS/vol 1/ch 3.epub",
            ),
        )
    }
}