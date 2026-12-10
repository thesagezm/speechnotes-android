package com.speechnotes.app.logic

import java.io.File

/**
 * The app's private-file layout. Ported from the iOS app's
 * FileManager paths (Documents/…). Everything lives under the app's
 * filesDir so the app needs no storage permissions.
 */
object AppFiles {

    lateinit var root: File

    /** Application context for asset reads (the G2P dictionaries live in assets). */
    var context: android.content.Context? = null

    fun init(filesDir: File, appContext: android.content.Context? = null) {
        context = appContext ?: context
        root = filesDir
        notesImagesDir.mkdirs()
        booksDir.mkdirs()
        exportsDir.mkdirs()
        bookDropIncomingDir.mkdirs()
        kokoroDir.mkdirs()
        supertonicDir.mkdirs()
        supertonicOnnxDir.mkdirs()
        supertonicStylesDir.mkdirs()
        phononDir.mkdirs()
        phononOnnxDir.mkdirs()
        phononVoicesDir.mkdirs()
        nanoEdgeDir.mkdirs()
        nanoEdgeVoicesDir.mkdirs()
        ocrDir.mkdirs()
    }

    val notesImagesDir: File get() = File(root, "note-images")
    val booksDir: File get() = File(root, "Books")
    val exportsDir: File get() = File(root, "Exports")
    /** Where BookDrop uploads spill + land before the router moves them. */
    val bookDropIncomingDir: File get() = File(root, "BookDrop/incoming")

    /** Per-model directories. */
    val kokoroDir: File get() = File(root, "KokoroOnnx")
    val supertonicDir: File get() = File(root, "Supertonic")
    val supertonicOnnxDir: File get() = File(root, "Supertonic/onnx")
    val supertonicStylesDir: File get() = File(root, "Supertonic/voice_styles")
    /** Gradium Phonon (31M English streaming TTS) — iOS Documents/Phonon parity. */
    val phononDir: File get() = File(root, "Phonon")
    val phononOnnxDir: File get() = File(root, "Phonon/onnx")
    val phononVoicesDir: File get() = File(root, "Phonon/voices")
    /**
     * nano-edge-tts (drmhse's distilled Kokoro decoder) — speechnotes-linux
     * parity: one directory for the two graphs + tokenizer, voices/ beside
     * them (sn-tts manager.rs dir "nano-edge-tts", layout voices/<voice>.bin).
     */
    val nanoEdgeDir: File get() = File(root, "NanoEdge")
    val nanoEdgeVoicesDir: File get() = File(root, "NanoEdge/voices")
    /**
     * RapidOCR's models — the page detector, the English recogniser and the
     * CJK fallback (speechnotes-linux's OCR ModelSet, engine "ocr").
     */
    val ocrDir: File get() = File(root, "Ocr")

    fun notesFile() = File(root, "notes.json")
    fun notesBackupFile() = File(root, "notes.backup.json")
    /** The passphrase-wrapped master key (Joplin KeyV1), itself wrapped under the Keystore. */
    fun vaultKeyFile() = File(root, "vault.key")
    fun notebooksFile() = File(root, "notebooks.json")
    fun notebooksBackupFile() = File(root, "notebooks.backup.json")
    fun bookmarksFile() = File(root, "bookmarks.json")

    fun bookDirectory(id: String): File {
        val dir = File(booksDir, id)
        dir.mkdirs()
        return dir
    }

    fun bookOriginalFile(id: String, ext: String): File = File(bookDirectory(id), "original.$ext")
    fun bookCoverFile(id: String): File = File(bookDirectory(id), "cover.jpg")
    fun bookManifestFile(id: String): File = File(bookDirectory(id), "manifest.json")
    fun bookSpeechTextFile(id: String, chapterIndex: Int): File =
        File(File(bookDirectory(id), "text"), "%04d.txt".format(chapterIndex))

    /**
     * The headless-doc (DocFamily) chapter speech cache, contract-versioned:
     * v3 = the publisher-TOC chapter split (FMT-3 — the CNCX offsets are
     * RAW-text coordinates, so a mobi/azw3 is now cut at the publisher's own
     * chapter boundaries; the v2 caches hold the PRE-FMT-3 bodies — the
     * wrong paragraphs — and must stop matching); v2 = XhtmlText wraps
     * multi-root fragments before the SAX parse (FMT-VERIFY-1 — v1 caches
     * hold first-paragraph truncations); PDF OCR caches, which cost minutes
     * to rebuild, are deliberately NOT versioned and stay where they are.
     */
    fun bookDocSpeechTextFile(id: String, chapterIndex: Int): File =
        File(File(bookDirectory(id), "text"), "doc-v3-%04d.txt".format(chapterIndex))
    fun bookSpeechOffsetsFile(id: String, chapterIndex: Int): File =
        File(File(bookDirectory(id), "text"), "%04d.pages.json".format(chapterIndex))

    /**
     * One page's recognized text — the per-page OCR cache.
     *
     * The cache is what makes a scanned book usable: recognition is the
     * slowest thing the app does (a second or more per page), and a chapter
     * that re-OCRs its twenty pages every time the narration advances is
     * why the move to the next chapter used to take so long. One file per
     * page, so a stopped job keeps everything it already read and the next
     * one continues where it stopped.
     */
    fun bookOcrPageFile(id: String, page: Int): File =
        File(File(bookDirectory(id), "ocr"), "%05d.txt".format(page))

    fun bookExists(id: String): Boolean = File(booksDir, id).exists()

    fun bookIds(): List<String> =
        booksDir.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()

    fun directorySize(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun booksDirectorySize(): Long = directorySize(booksDir)

    /** Atomic write: temp file + rename, so a crash never truncates. */
    fun atomicWrite(file: File, content: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
