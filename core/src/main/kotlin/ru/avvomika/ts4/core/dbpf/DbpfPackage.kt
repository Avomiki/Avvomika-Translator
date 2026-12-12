package ru.avvomika.ts4.core.dbpf

import ru.avvomika.ts4.core.io.ByteReader
import ru.avvomika.ts4.core.io.ByteWriter
import ru.avvomika.ts4.core.io.DataSource
import ru.avvomika.ts4.core.io.FormatException
import java.io.OutputStream

/** One record of the DBPF index. */
data class IndexEntry(
    val key: ResourceKey,
    val offset: Long,
    val fileSize: Int,
    val memSize: Int,
    val compression: Int,
    val committed: Int,
) {
    val isDeleted: Boolean get() = compression == Compression.DELETED
}

/**
 * Reader of The Sims 4 DBPF 2.1 packages. Content is read lazily from [source].
 * Format reference: voky1/sims4-translator (MIT) packer/dbpf.py, S4PI, S4TK.
 */
class DbpfPackage private constructor(private val source: DataSource, val entries: List<IndexEntry>, val header: Header) : AutoCloseable {

    data class Header(val major: Int, val minor: Int, val userMajor: Int, val userMinor: Int, val created: Long, val modified: Long, val indexCount: Int, val indexPosition: Long, val indexSize: Int)

    /** Live (not deleted) entries. */
    val resources: List<IndexEntry> get() = entries.filter { !it.isDeleted }

    fun stblEntries(): List<IndexEntry> = resources.filter { it.key.type == ResourceKey.STBL_TYPE }

    fun readRaw(e: IndexEntry): ByteArray = source.read(e.offset, e.fileSize)

    fun readContent(e: IndexEntry): ByteArray {
        val raw = readRaw(e)
        val data = Compression.decompress(e.compression, raw, e.memSize)
        if (e.compression != Compression.NONE && e.memSize > 0 && data.size != e.memSize) {
            throw FormatException("Decompressed size mismatch for ${e.key}: ${data.size} != ${e.memSize}")
        }
        return data
    }

    override fun close() = source.close()

    companion object {
        const val HEADER_SIZE = 96
        private val MAGIC = byteArrayOf('D'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(), 'F'.code.toByte())

        fun isDbpf(source: DataSource): Boolean = source.size >= HEADER_SIZE && source.read(0, 4).contentEquals(MAGIC)

        /** Opens and parses the index. Throws [FormatException] on malformed files; never crashes the app. */
        fun open(source: DataSource): DbpfPackage {
            try {
                if (source.size < HEADER_SIZE) throw FormatException("File is too small to be a package")
                val h = ByteReader(source.read(0, HEADER_SIZE))
                if (!h.bytes(4).contentEquals(MAGIC)) throw FormatException("Not a DBPF package (missing DBPF signature)")
                val major = h.i32(); val minor = h.i32()
                if (major != 2) throw FormatException("Unsupported DBPF version $major.$minor (The Sims 4 uses 2.1)")
                val userMajor = h.i32(); val userMinor = h.i32()
                h.skip(4)
                val created = h.u32(); val modified = h.u32()
                h.skip(4)
                val count = h.i32()
                val posLow = h.u32()
                val indexSize = h.i32()
                h.skip(16)
                val posHigh = h.u32()
                val indexPos = if (posHigh != 0L) posHigh else posLow
                val header = Header(major, minor, userMajor, userMinor, created, modified, count, indexPos, indexSize)
                if (count < 0 || count > 10_000_000) throw FormatException("Corrupt index count $count")
                if (count == 0 || indexPos == 0L) return DbpfPackage(source, emptyList(), header)
                if (indexPos < 0 || indexPos >= source.size) throw FormatException("Index position outside file")
                val maxIndex = 4 + 12 + count.toLong() * 32
                val len = minOf(maxIndex, source.size - indexPos).toInt()
                val r = ByteReader(source.read(indexPos, len))
                val flags = r.i32()
                val cType = if (flags and 1 != 0) r.i32() else 0
                val cGroup = if (flags and 2 != 0) r.i32() else 0
                val cInstHi = if (flags and 4 != 0) r.u32() else 0L
                val list = ArrayList<IndexEntry>(count)
                repeat(count) {
                    val type = if (flags and 1 != 0) cType else r.i32()
                    val group = if (flags and 2 != 0) cGroup else r.i32()
                    val instHi = if (flags and 4 != 0) cInstHi else r.u32()
                    val instLo = r.u32()
                    val offset = r.u32()
                    val sizeRaw = r.u32()
                    val memSize = r.u32()
                    var comp = Compression.NONE
                    var committed = 1
                    if (sizeRaw and 0x80000000L != 0L) {
                        comp = r.u16(); committed = r.u16()
                    }
                    val fileSize = (sizeRaw and 0x7FFFFFFFL)
                    val key = ResourceKey(type, group, (instHi shl 32) or instLo)
                    if (comp != Compression.DELETED && offset + fileSize > source.size) {
                        throw FormatException("Resource $key points outside of file")
                    }
                    list.add(IndexEntry(key, offset, fileSize.toInt(), memSize.toInt(), comp, committed))
                }
                return DbpfPackage(source, list, header)
            } catch (e: FormatException) {
                throw e
            } catch (e: Exception) {
                throw FormatException("Cannot read package: ${e.message}", e)
            }
        }
    }
}

/** A resource to be written into a new package. */
sealed class WriteEntry {
    abstract val key: ResourceKey

    /** New content; it will be zlib-compressed like Sims 4 Studio / the original Translator do. */
    class Content(override val key: ResourceKey, val data: ByteArray, val compress: Boolean = true) : WriteEntry()

    /** Raw copy of an existing resource, byte-for-byte (keeps original compression). */
    class Raw(override val key: ResourceKey, val raw: ByteArray, val memSize: Int, val compression: Int, val committed: Int = 1) : WriteEntry()
}

object DbpfWriter {
    /**
     * Writes a DBPF 2.1 package. Duplicate keys are rejected (the game would only load one of them).
     */
    fun write(out: OutputStream, entries: List<WriteEntry>) {
        val seen = HashSet<ResourceKey>()
        for (e in entries) if (!seen.add(e.key)) throw IllegalArgumentException("Duplicate resource ${e.key}")

        class Prepared(val key: ResourceKey, val bytes: ByteArray, val memSize: Int, val compression: Int, val committed: Int)
        val prepared = entries.map { e ->
            when (e) {
                is WriteEntry.Content -> if (e.compress) Prepared(e.key, Compression.deflate(e.data), e.data.size, Compression.ZLIB, 1)
                else Prepared(e.key, e.data, e.data.size, Compression.NONE, 1)
                is WriteEntry.Raw -> Prepared(e.key, e.raw, e.memSize, e.compression, e.committed)
            }
        }
        var offset = DbpfPackage.HEADER_SIZE.toLong()
        val offsets = prepared.map { p -> val o = offset; offset += p.bytes.size; o }
        if (offset > 0xFFFFFFFFL) throw IllegalArgumentException("Package would exceed 4 GB")
        val indexPos = offset

        val idx = ByteWriter(4 + prepared.size * 32)
        idx.u32(0) // flags: no constant fields
        prepared.forEachIndexed { i, p ->
            idx.u32(p.key.type)
            idx.u32(p.key.group)
            idx.u32((p.key.instance ushr 32))
            idx.u32(p.key.instance and 0xFFFFFFFFL)
            idx.u32(offsets[i])
            idx.u32((p.bytes.size.toLong() and 0x7FFFFFFFL) or 0x80000000L)
            idx.u32(p.memSize)
            idx.u16(p.compression)
            idx.u16(p.committed)
        }
        val index = idx.toByteArray()

        val h = ByteWriter(DbpfPackage.HEADER_SIZE)
        h.bytes("DBPF".toByteArray(Charsets.US_ASCII))
        h.u32(2); h.u32(1)          // file version 2.1
        h.u32(0); h.u32(0)          // user version
        h.u32(0)                    // unused
        h.u32(0); h.u32(0)          // created / modified
        h.u32(0)                    // index major version
        h.u32(prepared.size)        // index entry count
        h.u32(0)                    // index position (low, unused in 2.1)
        h.u32(index.size)           // index size
        h.u32(0); h.u32(0); h.u32(0)
        h.u32(3)                    // index minor version
        h.u32(indexPos)             // index position
        h.zeros(DbpfPackage.HEADER_SIZE - h.size)
        out.write(h.toByteArray())
        for (p in prepared) out.write(p.bytes)
        out.write(index)
        out.flush()
    }
}
