package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority

/** Random access to the bytes of one .cbz, wherever it lives. */
interface ByteSource {
    val size: Long

    /** Streams exactly [length] bytes from [offset]; [sink] gets a reused buffer and the valid byte count. */
    suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit)

    /** Lets go of the file. Files stay open between reads, because opening one is slow on Android. */
    fun close() = Unit
}

suspend inline fun <T> ByteSource.use(block: (ByteSource) -> T): T = try { block(this) } finally { close() }

suspend fun ByteSource.read(offset: Long, length: Long, priority: Priority): ByteArray {
    val out = ByteArray(length.toInt())
    var at = 0
    stream(offset, length, priority) { buf, n -> buf.copyInto(out, at, 0, n); at += n }
    if (at != out.size) throw CorruptArchive("Expected ${out.size} bytes, got $at")
    return out
}

/** Thrown out of a stream by whoever is reading it, once they have what they came for. */
class Enough : Exception()

open class CorruptArchive(message: String) : Exception(message)
