package app.fukreader.engine.archive

import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal actual fun inflate(src: ByteArray, offset: Int, length: Int, size: Int): ByteArray {
    val inflater = Inflater(true)
    try {
        inflater.setInput(src, offset, length)
        val out = ByteArray(size)
        var at = 0
        while (at < size) {
            val n = inflater.inflate(out, at, size - at)
            if (n == 0 && (inflater.finished() || inflater.needsInput())) throw CorruptArchive("Page data ends early")
            at += n
        }
        return out
    } catch (e: DataFormatException) {
        throw CorruptArchive("Damaged page data")
    } finally { inflater.end() }
}

internal actual fun crc32(data: ByteArray): Long = CRC32().apply { update(data) }.value
