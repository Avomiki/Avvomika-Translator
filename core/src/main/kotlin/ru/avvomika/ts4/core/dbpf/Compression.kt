package ru.avvomika.ts4.core.dbpf

import ru.avvomika.ts4.core.io.FormatException
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater

object Compression {
    const val NONE = 0x0000
    const val ZLIB = 0x5A42
    const val REFPACK_INTERNAL = 0xFFFF
    const val REFPACK_STREAMABLE = 0xFFFE
    const val DELETED = 0xFFE0

    fun decompress(type: Int, data: ByteArray, expectedSize: Int): ByteArray = when (type) {
        NONE -> data
        ZLIB -> inflate(data, expectedSize)
        REFPACK_INTERNAL, REFPACK_STREAMABLE -> RefPack.decode(data)
        DELETED -> throw FormatException("Resource is marked as deleted")
        else -> throw FormatException("Unsupported compression type 0x%04X".format(type))
    }

    fun inflate(data: ByteArray, expectedSize: Int): ByteArray {
        val inf = Inflater()
        try {
            inf.setInput(data)
            val out = ByteArrayOutputStream(if (expectedSize > 0) expectedSize else data.size * 4)
            val buf = ByteArray(64 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                }
                out.write(buf, 0, n)
            }
            if (!inf.finished()) throw FormatException("Truncated zlib stream")
            return out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            throw FormatException("Corrupt zlib data: ${e.message}", e)
        } finally {
            inf.end()
        }
    }

    fun deflate(data: ByteArray, level: Int = Deflater.DEFAULT_COMPRESSION): ByteArray {
        val def = Deflater(level)
        try {
            def.setInput(data)
            def.finish()
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val buf = ByteArray(64 * 1024)
            while (!def.finished()) {
                val n = def.deflate(buf)
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            def.end()
        }
    }
}

/** EA RefPack (QFS) decoder, used by TS4 "internal compression" (0xFFFF) resources. */
object RefPack {
    fun decode(src: ByteArray): ByteArray {
        if (src.size < 5) throw FormatException("RefPack data too short")
        val flags = src[0].toInt() and 0xFF
        if ((src[1].toInt() and 0xFF) != 0xFB) throw FormatException("Invalid RefPack signature")
        var ip = 2
        val sizeBytes = if (flags and 0x80 != 0) 4 else 3
        if (flags and 0x01 != 0) ip += sizeBytes // compressed size field present, skip it
        var outSize = 0
        repeat(sizeBytes) { outSize = (outSize shl 8) or (src[ip++].toInt() and 0xFF) }
        if (outSize < 0 || outSize > 512 * 1024 * 1024) throw FormatException("Unreasonable RefPack size $outSize")
        val out = ByteArray(outSize)
        var op = 0
        fun b(i: Int): Int { if (i >= src.size) throw FormatException("Truncated RefPack stream"); return src[i].toInt() and 0xFF }
        while (ip < src.size) {
            val c0 = b(ip++)
            var plain: Int
            var copy = 0
            var offset = 0
            var stop = false
            when {
                c0 <= 0x7F -> {
                    val c1 = b(ip++)
                    plain = c0 and 0x03
                    copy = ((c0 and 0x1C) shr 2) + 3
                    offset = ((c0 and 0x60) shl 3) + c1 + 1
                }
                c0 <= 0xBF -> {
                    val c1 = b(ip++); val c2 = b(ip++)
                    plain = (c1 and 0xC0) shr 6
                    copy = (c0 and 0x3F) + 4
                    offset = ((c1 and 0x3F) shl 8) + c2 + 1
                }
                c0 <= 0xDF -> {
                    val c1 = b(ip++); val c2 = b(ip++); val c3 = b(ip++)
                    plain = c0 and 0x03
                    copy = ((c0 and 0x0C) shl 6) + c3 + 5
                    offset = ((c0 and 0x10) shl 12) + (c1 shl 8) + c2 + 1
                }
                c0 <= 0xFB -> plain = ((c0 and 0x1F) shl 2) + 4
                else -> { plain = c0 and 0x03; stop = true }
            }
            if (op + plain > out.size || ip + plain > src.size) throw FormatException("Corrupt RefPack literal run")
            System.arraycopy(src, ip, out, op, plain)
            ip += plain; op += plain
            if (copy > 0) {
                if (offset > op || op + copy > out.size) throw FormatException("Corrupt RefPack back-reference")
                for (i in 0 until copy) { out[op] = out[op - offset]; op++ }
            }
            if (stop) break
        }
        if (op != out.size) throw FormatException("RefPack output size mismatch: $op != ${out.size}")
        return out
    }
}
