package ru.avvomika.ts4.core.stbl

import ru.avvomika.ts4.core.io.ByteReader
import ru.avvomika.ts4.core.io.ByteWriter
import ru.avvomika.ts4.core.io.FormatException

/** One STBL record. key is an unsigned 32-bit FNV hash stored in Int; it is never recalculated. */
data class StblEntry(val key: Int, val value: String, val flags: Int = 0) {
    val keyHex: String get() = "0x%08X".format(key.toLong() and 0xFFFFFFFFL)
}

/**
 * The Sims 4 string table (resource type 0x220557DA), version 5.
 * Order of entries and duplicate keys (if any) are preserved exactly.
 */
class StringTable(val entries: List<StblEntry>, val version: Int = 5) {

    fun toMap(): LinkedHashMap<Int, String> {
        val m = LinkedHashMap<Int, String>(entries.size * 2)
        for (e in entries) m.putIfAbsent(e.key, e.value)
        return m
    }

    fun encode(): ByteArray {
        val encoded = entries.map { it to it.value.toByteArray(Charsets.UTF_8) }
        for ((e, b) in encoded) {
            if (b.size > 0xFFFF) throw FormatException("String ${e.keyHex} is too long for STBL (${b.size} bytes, max 65535)")
        }
        val stringsLength = encoded.sumOf { it.second.size.toLong() + 1 }
        val w = ByteWriter(32 + encoded.sumOf { it.second.size + 7 })
        w.bytes(MAGIC)
        w.u16(5)
        w.u8(0)                    // isCompressed
        w.u64(entries.size.toLong())
        w.u16(0)                   // reserved
        w.u32(stringsLength)
        for ((e, b) in encoded) {
            w.u32(e.key)
            w.u8(e.flags)
            w.u16(b.size)
            w.bytes(b)
        }
        return w.toByteArray()
    }

    companion object {
        val MAGIC = "STBL".toByteArray(Charsets.US_ASCII)

        fun isStbl(data: ByteArray) = data.size >= 4 && data.copyOfRange(0, 4).contentEquals(MAGIC)

        fun decode(data: ByteArray): StringTable {
            val r = ByteReader(data)
            if (!r.bytes(4).contentEquals(MAGIC)) throw FormatException("Not a string table (missing STBL signature)")
            val version = r.u16()
            if (version != 5) throw FormatException("Unsupported STBL version $version")
            r.u8() // compressed flag, unused by the game
            val count = r.u64()
            if (count < 0 || count > 5_000_000) throw FormatException("Corrupt STBL entry count $count")
            r.skip(2)
            r.u32() // total strings length
            val list = ArrayList<StblEntry>(count.toInt())
            val decoder = Charsets.UTF_8.newDecoder()
            for (i in 0 until count.toInt()) {
                val key = r.i32()
                val flags = r.u8()
                val len = r.u16()
                val bytes = r.bytes(len)
                val text = try {
                    decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                } catch (e: java.nio.charset.CharacterCodingException) {
                    String(bytes, Charsets.UTF_8) // lenient fallback, invalid sequences become U+FFFD
                }
                list.add(StblEntry(key, text, flags))
            }
            return StringTable(list, version)
        }
    }
}
