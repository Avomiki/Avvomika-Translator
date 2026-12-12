package ru.avvomika.ts4.core.io

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Random-access read-only data source. Packages are read through this so that large mods
 * are never loaded fully into memory (important on tablets).
 */
interface DataSource : AutoCloseable {
    val size: Long
    fun read(offset: Long, length: Int): ByteArray
}

class ByteArraySource(private val data: ByteArray) : DataSource {
    override val size: Long get() = data.size.toLong()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > data.size) throw FormatException("Read outside data: $offset+$length > ${data.size}")
        return data.copyOfRange(offset.toInt(), offset.toInt() + length)
    }
    override fun close() {}
}

/** Works for java.io.File (desktop) and for Android ParcelFileDescriptor channels. */
class ChannelSource(private val channel: FileChannel, private val onClose: () -> Unit = {}) : DataSource {
    override val size: Long = channel.size()
    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > size) throw FormatException("Read outside file: $offset+$length > $size")
        val bb = ByteBuffer.allocate(length)
        var p = offset
        while (bb.hasRemaining()) {
            val n = channel.read(bb, p)
            if (n < 0) throw FormatException("Unexpected end of file")
            p += n
        }
        return bb.array()
    }
    override fun close() { channel.close(); onClose() }

    companion object {
        fun open(file: File): ChannelSource {
            val raf = RandomAccessFile(file, "r")
            return ChannelSource(raf.channel) { raf.close() }
        }
    }
}
