package com.speechnotes.app.logic

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipException

/**
 * Minimal read-only ZIP reader for EPUB containers. Ported from
 * ZipReader.swift (speechnotes-ios): walks the central directory once and
 * serves entries by name.
 *
 * LARGE-BOOK-1: THE ARCHIVE IS NEVER WHOLE IN MEMORY. The reader used to
 * take the entire file as a `ByteArray` and hold every entry's DECOMPRESSED
 * bytes in a map, so a 419 MB EPUB heap-allocated its whole body twice
 * (the raw bytes, then the inflated entries) on a 192 MB-growth-limit heap
 * and the import died with "Failed to allocate a 419577192 byte
 * allocation" — the shelf said "Could not read that EPUB" and the user's
 * BookDrop history ("accepts small files but not large files") is exactly
 * this family.
 *
 * Now the central directory is the only thing held in memory (one record
 * per entry), and a payload is read and inflated ONLY when a caller asks
 * for that entry. `open(file)` reads straight off the disk through a
 * `RandomAccessFile`, so importing a 419 MB EPUB costs the central
 * directory plus the handful of small entries the parser actually reads
 * (container.xml, the OPF, the NCX/nav, the cover).
 *
 * `parse(data)` still exists and still serves a whole byte array — the doc
 * converters (DocumentParsers, DocumentSlides, BookHtmlParser,
 * ServedBookDoc) are handed bytes they have already read, and their
 * archives are small by construction.
 */
class ZipReader private constructor(
    private val source: Source,
    private val entries: Map<String, Entry>,
) : Closeable {

    /**
     * One central-directory record, resolved down to where its payload
     * starts. Sizes are Long because a ZIP64 entry can exceed Int.
     */
    private data class Entry(
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val dataOffset: Long,
    )

    /** A random-access byte source: a byte array, or a file on disk. */
    private interface Source : Closeable {
        val size: Long

        /** [length] bytes at [offset], or null when the range is not there. */
        fun read(offset: Long, length: Int): ByteArray?

        override fun close() {}
    }

    /** A byte array already in memory. */
    private class ByteArraySource(private val data: ByteArray) : Source {
        override val size: Long get() = data.size.toLong()
        var bytesRead: Long = 0

        override fun read(offset: Long, length: Int): ByteArray? {
            if (offset < 0 || length < 0 || offset + length > data.size) return null
            bytesRead += length
            return data.copyOfRange(offset.toInt(), (offset + length).toInt())
        }
    }

    /**
     * A file on disk. The reader seeks to the entry's payload and reads
     * only that range — the archive is never loaded whole.
     */
    private class FileSource(private val raf: RandomAccessFile) : Source {
        override val size: Long get() = raf.length()
        var bytesRead: Long = 0

        @Synchronized
        override fun read(offset: Long, length: Int): ByteArray? {
            if (offset < 0 || length < 0 || offset + length > raf.length()) return null
            val buf = ByteArray(length)
            raf.seek(offset)
            var got = 0
            while (got < length) {
                val n = raf.read(buf, got, length - got)
                if (n <= 0) return null
                got += n
            }
            bytesRead += length
            return buf
        }

        override fun close() {
            runCatching { raf.close() }
        }
    }

    companion object {
        /**
         * Parses [data] as a ZIP. Returns null when the data is not a
         * readable ZIP (missing/partial central directory, corrupt entry).
         */
        fun parse(data: ByteArray): ZipReader? = open(ByteArraySource(data))

        /**
         * Opens [file] as a ZIP WITHOUT reading it into memory: the central
         * directory is walked off the disk and each entry's payload is read
         * only when a caller asks for it.
         *
         * Returns null when the file is not a readable ZIP. The caller owns
         * the result and should close it (it holds an open file handle).
         */
        fun open(file: File): ZipReader? {
            if (!file.isFile) return null
            val raf = try {
                RandomAccessFile(file, "r")
            } catch (e: Exception) {
                return null
            }
            val source = FileSource(raf)
            return try {
                open(source)
            } catch (e: Exception) {
                source.close()
                null
            }
        }

        /** The shared parse: walk the central directory of [source]. */
        private fun open(source: Source): ZipReader? {
            val directory = readDirectory(source)
            if (directory.isNullOrEmpty()) {
                source.close()
                return null
            }
            return ZipReader(source, directory)
        }

        /**
         * Walks the central directory and returns one record per member.
         *
         * The old reader walked a byte array that held the WHOLE archive.
         * Now only the directory itself is touched: the end-of-central-
         * directory record is found by scanning the file's tail, and each
         * member's fixed record is read one at a time.
         */
        private fun readDirectory(source: Source): Map<String, Entry>? {
            val size = source.size
            if (size < 22) return null

            val eocdSignature = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x05, 0x06)
            // The EOCD sits at the very end, after a comment of up to 64 KB.
            val tailLength = minOf(size, 22 + 65535L).toInt()
            val tailOffset = size - tailLength
            val tail = source.read(tailOffset, tailLength) ?: return null
            var eocd = -1
            for (i in tail.size - 22 downTo 0) {
                if (tail[i] == eocdSignature[0] &&
                    tail[i + 1] == eocdSignature[1] &&
                    tail[i + 2] == eocdSignature[2] &&
                    tail[i + 3] == eocdSignature[3]
                ) { eocd = i; break }
            }
            if (eocd < 0) return null
            val eocdAbsolute = tailOffset + eocd

            val bb = ByteBuffer.wrap(tail, eocd, 22).order(ByteOrder.LITTLE_ENDIAN)
            // APPNOTE 4.3.16, in order: signature(4) disk(2) cdDisk(2)
            // thisDiskEntries(2) totalEntries(2) cdSize(4) cdOffset(4)
            // commentLen(2). Both entry counts are TWO bytes.
            bb.getInt() // signature
            bb.short   // disk number
            bb.short   // disk with CD
            bb.short   // entries on this disk
            var totalEntries = bb.short.toInt() and 0xFFFF
            var cdSize = bb.int.toLong() and 0xFFFFFFFFL
            var cdOffset = bb.int.toLong() and 0xFFFFFFFFL
            bb.short   // comment length

            // A ZIP64 archive stores the real CD offset/size in the ZIP64 EOCD
            // record. EPUBs past 4 GB (and a few mislabelled smaller ones) hit
            // this; without it cdOffset is 0xFFFFFFFF and the walk finds
            // nothing. The ZIP64 EOCD locator sits 20 bytes before the EOCD.
            if (cdOffset == 0xFFFFFFFFL || cdOffset < 0 || cdOffset >= size ||
                totalEntries == 0xFFFF || cdSize == 0xFFFFFFFFL
            ) {
                val locator = eocdAbsolute - 20
                if (locator >= 0) {
                    val locatorBytes = source.read(locator, 20)
                    if (locatorBytes != null &&
                        locatorBytes[0].toInt() == 0x50 && locatorBytes[1].toInt() == 0x4B &&
                        locatorBytes[2].toInt() == 0x06 && locatorBytes[3].toInt() == 0x07
                    ) {
                        val zip64Offset = u64(locatorBytes, 8)
                        if (zip64Offset >= 0 && zip64Offset + 56 <= size) {
                            val zip64 = source.read(zip64Offset, 56)
                            if (zip64 != null &&
                                zip64[0].toInt() == 0x50 && zip64[1].toInt() == 0x4B &&
                                zip64[2].toInt() == 0x06 && zip64[3].toInt() == 0x06
                            ) {
                                if (totalEntries == 0xFFFF) totalEntries = u64(zip64, 32).toInt()
                                if (cdSize == 0xFFFFFFFFL) cdSize = u64(zip64, 40)
                                cdOffset = u64(zip64, 48)
                            }
                        }
                    }
                }
            }
            if (cdOffset < 0 || cdOffset >= size) return null

            val map = HashMap<String, Entry>(maxOf(1, totalEntries))
            var cursor = cdOffset
            for (i in 0 until totalEntries) {
                // Read the header with explicit field offsets rather than a
                // sequential ByteBuffer walk. Two of the skipped fields were
                // narrower than the getInt() that consumed them (mod
                // time/date is 2+2, disk-number-start is 2), which shifted
                // every size and pushed localOffset 2 bytes high — so the
                // local-header check failed for EVERY entry and the archive
                // parsed as zero files, i.e. "could not read that EPUB".
                //
                // One bad record must not void the rest either: resync on the
                // next central header instead of aborting.
                val header = source.read(cursor, 46)
                if (header == null) break
                if (header[0].toInt() != 0x50 || header[1].toInt() != 0x4B ||
                    header[2].toInt() != 0x01 || header[3].toInt() != 0x02
                ) {
                    val next = nextCentralHeader(source, cursor + 1)
                    if (next < 0) break
                    cursor = next
                    continue
                }
                val method = u16(header, 10)
                val compressedSize = u32(header, 20)
                val uncompressedSize = u32(header, 24)
                val nameLen = u16(header, 28)
                val extraLen = u16(header, 30)
                val commentLen = u16(header, 32)
                val localOffset = u32(header, 42)
                val nameBytes = source.read(cursor + 46, nameLen)
                if (nameBytes == null) break
                val name = String(nameBytes, Charsets.UTF_8)
                cursor += 46 + nameLen + extraLen + commentLen

                // Directory entry?
                if (name.endsWith("/")) continue
                // Tar/zip-safety: member names must never escape the
                // container namespace. Entries are served by exact-name
                // lookup today, but any future caller that turns a member
                // name into a file path is protected here.
                if (name.startsWith("/") || name.split('/').any { it == ".." }) continue

                val entry = readLocalEntry(source, localOffset, method, compressedSize, uncompressedSize)
                    ?: continue
                map[name] = entry
            }
            if (map.isEmpty()) return null
            return map
        }

        /** Next central-directory-header signature at or after [from]. */
        private fun nextCentralHeader(source: Source, from: Long): Long {
            // Scanned in chunks so a corrupt archive costs a few reads
            // rather than one read per byte.
            val chunk = ByteArray(64 * 1024)
            var at = maxOf(0, from)
            while (at < source.size) {
                val length = minOf(chunk.size.toLong(), source.size - at).toInt()
                val bytes = source.read(at, length) ?: return -1
                for (i in 0..bytes.size - 4) {
                    if (bytes[i].toInt() == 0x50 && bytes[i + 1].toInt() == 0x4B &&
                        bytes[i + 2].toInt() == 0x01 && bytes[i + 3].toInt() == 0x02
                    ) return at + i
                }
                at += bytes.size
            }
            return -1
        }

        /**
         * Resolves a central-directory record to the payload's offset.
         *
         * The CENTRAL directory's compressedSize is authoritative: when a
         * writer streams an entry it sets flag bit 3 (data descriptor) and
         * leaves the sizes in the LOCAL header as zero, so trusting the
         * local copy inflates nothing and the entry silently disappears.
         *
         * The payload itself is NOT read here — only the local header, so a
         * 419 MB archive costs one 30-byte read per member.
         */
        private fun readLocalEntry(
            source: Source,
            localOffset: Long,
            method: Int,
            compressedSize: Long,
            uncompressedSize: Long,
        ): Entry? {
            if (localOffset < 0 || localOffset + 30 > source.size) return null
            // Local header, APPNOTE 4.3.7: sig(4) verNeed(2) flags(2)
            // method(2) modTime(2) modDate(2) crc(4) csize(4) usize(4)
            // nameLen(2) extraLen(2). Same narrow-field trap as the central
            // directory: mod time/date is 2+2, not one int.
            val header = source.read(localOffset, 30) ?: return null
            if (header[0].toInt() != 0x50 || header[1].toInt() != 0x4B ||
                header[2].toInt() != 0x03 || header[3].toInt() != 0x04
            ) return null
            val m = u16(header, 8)
            if (m != method) return null
            val nameLen = u16(header, 26)
            val extraLen = u16(header, 28)
            val localCompressed = u32(header, 18)
            // The CENTRAL directory's compressedSize is authoritative: a writer
            // that streams an entry sets flag bit 3 (data descriptor) and leaves
            // the local sizes as zero, so trusting the local copy inflates
            // nothing and the entry silently disappears.
            val cs = if (compressedSize > 0) compressedSize else localCompressed
            val dataStart = localOffset + 30 + nameLen + extraLen
            if (cs <= 0 || dataStart + cs > source.size) return null
            // A STORED entry's payload IS its uncompressed size; when the
            // directory disagrees the entry is not readable, and the old
            // reader dropped it at parse time.
            if (method == 0 && uncompressedSize != 0xFFFFFFFFL && cs != uncompressedSize) return null
            return Entry(
                method = method,
                compressedSize = cs,
                uncompressedSize = uncompressedSize,
                dataOffset = dataStart,
            )
        }

        private fun tryInflate(compressed: ByteArray): ByteArray? {
            return try {
                // nowrap=true assumes a zlib header, which raw DEFLATE lacks.
                // EPUBs in the wild carry both, so sniff the two-byte header
                // instead of guessing — guessing wrong yields a silently
                // empty string for every chapter.
                val hasZlibHeader = compressed.size >= 2 &&
                    (compressed[0].toInt() and 0x0F) == 8 &&
                    ((compressed[0].toInt() and 0xF0) shr 4) <= 7 &&
                    (((compressed[0].toInt() and 0xFF) shl 8) or (compressed[1].toInt() and 0xFF)) % 31 == 0
                val inflater = java.util.zip.Inflater(!hasZlibHeader)
                inflater.setInput(compressed)
                val out = ByteArrayOutputStream(maxOf(64, compressed.size * 4))
                val buffer = ByteArray(32 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    } else {
                        out.write(buffer, 0, n)
                    }
                }
                inflater.end()
                out.toByteArray()
            } catch (e: ZipException) {
                null
            } catch (e: java.util.zip.DataFormatException) {
                null
            }
        }

        /** Little-endian 16-bit field at [at]. */
        private fun u16(bytes: ByteArray, at: Int): Int =
            (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

        /** Little-endian 32-bit field at [at], unsigned. */
        private fun u32(bytes: ByteArray, at: Int): Long =
            (bytes[at].toLong() and 0xFF) or
                ((bytes[at + 1].toLong() and 0xFF) shl 8) or
                ((bytes[at + 2].toLong() and 0xFF) shl 16) or
                ((bytes[at + 3].toLong() and 0xFF) shl 24)

        /** Little-endian 64-bit field at [at]. */
        private fun u64(bytes: ByteArray, at: Int): Long {
            var value = 0L
            for (i in 0 until 8) {
                value = value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
            }
            return value
        }
    }

    val names: Set<String> get() = entries.keys

    fun has(name: String): Boolean = entries.containsKey(name)

    /** Decoded text for the entry, or null when absent. */
    fun text(name: String): String? = data(name)?.toString(Charsets.UTF_8)

    /** Raw bytes for the entry, or null when absent. */
    fun data(name: String): ByteArray? {
        val entry = entries[name] ?: return null
        val compressedSize = entry.compressedSize
        if (compressedSize <= 0 || compressedSize > Int.MAX_VALUE) return null
        val compressed = source.read(entry.dataOffset, compressedSize.toInt()) ?: return null
        if (compressed.size.toLong() != compressedSize) return null
        return when (entry.method) {
            0 -> compressed
            8 -> tryInflate(compressed)
            else -> null
        }
    }

    /** Case-insensitive name match (some EPUBs carry odd casing). */
    fun textIgnoringCase(name: String): String? {
        data(name)?.let { return it.toString(Charsets.UTF_8) }
        val lower = name.lowercase()
        val key = entries.keys.firstOrNull { it.lowercase() == lower } ?: return null
        return data(key)?.toString(Charsets.UTF_8)
    }

    /**
     * How many bytes this reader has pulled off its source so far — the
     * measure of the streaming property: a reader over a 419 MB archive
     * that has only parsed the central directory has read kilobytes, not
     * megabytes. Exposed for the JVM pin.
     */
    internal val bytesRead: Long
        get() = when (source) {
            is ByteArraySource -> source.bytesRead
            is FileSource -> source.bytesRead
            else -> 0L
        }

    /** Releases the file handle (a no-op for a byte-array source). */
    override fun close() {
        source.close()
    }
}
