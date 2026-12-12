package ru.avvomika.ts4.core.io

import java.io.ByteArrayOutputStream

/** Little-endian reader over a byte array with bounds checks (throws [FormatException] on truncation). */
class ByteReader(private val buf: ByteArray, start: Int = 0, private val end: Int = buf.size) {
    var pos: Int = start

    val remaining: Int get() = end - pos

    private fun need(n: Int) {
        if (n < 0 || pos + n > end) throw FormatException("Unexpected end of data at $pos (need $n bytes, have ${end - pos})")
    }

    fun u8(): Int { need(1); return buf[pos++].toInt() and 0xFF }
    fun u16(): Int { need(2); val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8); pos += 2; return v }
    fun u32(): Long {
        need(4)
        val v = (buf[pos].toLong() and 0xFF) or
            ((buf[pos + 1].toLong() and 0xFF) shl 8) or
            ((buf[pos + 2].toLong() and 0xFF) shl 16) or
            ((buf[pos + 3].toLong() and 0xFF) shl 24)
        pos += 4
        return v
    }
    fun i32(): Int = u32().toInt()
    fun u64(): Long { val lo = u32(); val hi = u32(); return (hi shl 32) or lo }
    fun bytes(n: Int): ByteArray { need(n); val r = buf.copyOfRange(pos, pos + n); pos += n; return r }
    fun skip(n: Int) { need(n); pos += n }
}

/** Little-endian growable writer. */
class ByteWriter(initial: Int = 1024) {
    private val out = ByteArrayOutputStream(initial)
    val size: Int get() = out.size()
    fun u8(v: Int) { out.write(v and 0xFF) }
    fun u16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
    fun u32(v: Long) { for (i in 0 until 4) out.write(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun u32(v: Int) = u32(v.toLong() and 0xFFFFFFFFL)
    fun u64(v: Long) { for (i in 0 until 8) out.write(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun bytes(b: ByteArray) { out.write(b) }
    fun zeros(n: Int) { repeat(n) { out.write(0) } }
    fun toByteArray(): ByteArray = out.toByteArray()
}

class FormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

fun Long.hex8(): String = "%08X".format(this and 0xFFFFFFFFL)
fun Int.hex8(): String = "%08X".format(this.toLong() and 0xFFFFFFFFL)
fun Long.hex16(): String = "%016X".format(this)
