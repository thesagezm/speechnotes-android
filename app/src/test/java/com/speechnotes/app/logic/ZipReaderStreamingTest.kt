package com.speechnotes.app.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * LARGE-BOOK-1: an EPUB's archive must never be whole in memory.
 *
 * The reader used to take the entire file as a ByteArray and hold every
 * entry's DECOMPRESSED bytes in a map, so a 419 MB EPUB heap-allocated its
 * whole body twice on a 192 MB-growth-limit heap and the import died with
 * "Failed to allocate a 419577192 byte allocation" — the shelf said "Could
 * not read that EPUB", and the user's own BookDrop history ("accepts small
 * files but not large files") is exactly this family.
 *
 * These pins measure the STREAMING property directly: a reader over a file
 * whose payload dwarfs the directory must have read only kilobytes after
 * parsing the directory and after reading a small entry.
 */
class ZipReaderStreamingTest {

    /** A ZIP with one small entry and one big STORED (uncompressed) entry. */
    private fun zipWithBigStoredEntry(bigBytes: Int): ByteArray {
        val big = ByteArray(bigBytes)
        val crc = CRC32().apply { update(big) }.value
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("small.txt"))
            zip.write("small".toByteArray())
            zip.closeEntry()

            val entry = ZipEntry("big.bin")
            entry.method = ZipEntry.STORED
            entry.size = big.size.toLong()
            entry.compressedSize = big.size.toLong()
            entry.crc = crc
            zip.putNextEntry(entry)
            zip.write(big)
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun tempFile(bytes: ByteArray): File {
        val file = File.createTempFile("sn-zip-stream", ".epub")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun `a file backed reader does not read the payload to list its entries`() {
        val bytes = zipWithBigStoredEntry(16 * 1024 * 1024)
        val file = tempFile(bytes)
        val reader = ZipReader.open(file)
        assertNotNull("the archive must open", reader)
        reader!!.use {
            assertEquals(setOf("small.txt", "big.bin"), it.names)
            // The directory alone is kilobytes; the 16 MB payload was NOT
            // pulled off the disk to learn that two entries exist.
            assertTrue(
                "the reader read ${it.bytesRead} bytes of a ${bytes.size}-byte archive",
                it.bytesRead < 1024 * 1024,
            )
        }
    }

    @Test
    fun `reading a small entry does not pull the big one in`() {
        val bytes = zipWithBigStoredEntry(16 * 1024 * 1024)
        val file = tempFile(bytes)
        ZipReader.open(file)!!.use { reader ->
            assertEquals("small", reader.text("small.txt"))
            assertTrue(
                "the reader read ${reader.bytesRead} bytes of a ${bytes.size}-byte archive",
                reader.bytesRead < 1024 * 1024,
            )
        }
    }

    @Test
    fun `the big entry is still readable when it is asked for`() {
        // The streaming must not COST correctness: asking for the payload
        // reads it, exactly, and nothing else.
        val bytes = zipWithBigStoredEntry(4 * 1024 * 1024)
        val file = tempFile(bytes)
        ZipReader.open(file)!!.use { reader ->
            val data = reader.data("big.bin")
            assertNotNull(data)
            assertEquals(4 * 1024 * 1024, data!!.size)
            assertTrue(data.all { it == 0.toByte() })
        }
    }

    @Test
    fun `a deflated payload is inflated only when it is asked for`() {
        // The common EPUB shape: a big chapter that compresses well. The
        // compressed bytes are tiny, but the reader must still not inflate
        // it while listing the directory.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("chapter.xhtml"))
            zip.write(ByteArray(8 * 1024 * 1024))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("tiny.txt"))
            zip.write("tiny".toByteArray())
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        val file = tempFile(bytes)
        ZipReader.open(file)!!.use { reader ->
            assertEquals(setOf("chapter.xhtml", "tiny.txt"), reader.names)
            assertTrue("the reader read ${reader.bytesRead} bytes", reader.bytesRead < 1024 * 1024)
            assertEquals("tiny", reader.text("tiny.txt"))
            assertTrue("the reader read ${reader.bytesRead} bytes", reader.bytesRead < 1024 * 1024)
        }
    }

    @Test
    fun `the file reader and the byte array reader agree`() {
        // Same archive, two doors: the entries and their contents must be
        // identical, or the streaming port changed what the app reads.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write("<container/>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><body>Chapter one</body></html>".toByteArray())
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        val fromBytes = ZipReader.parse(bytes)!!
        val fromFile = ZipReader.open(tempFile(bytes))!!
        assertEquals(fromBytes.names, fromFile.names)
        assertEquals(fromBytes.text("OEBPS/ch1.xhtml"), fromFile.text("OEBPS/ch1.xhtml"))
        assertEquals(fromBytes.data("META-INF/container.xml")!!.toList(), fromFile.data("META-INF/container.xml")!!.toList())
    }

    @Test
    fun `a file that is not a zip opens as nothing`() {
        val file = tempFile("this is not a zip file at all, not even close".toByteArray())
        assertNull(ZipReader.open(file))
        assertNull(ZipReader.open(File("/definitely/not/here.epub")))
    }
}
