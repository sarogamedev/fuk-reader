package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority

/** Random access to the bytes of one .cbz, wherever it lives. */
interface ByteSource {
    val size: Long

    /** Streams exactly [length] bytes from [offset]; [sink] gets a reused buffer and the valid byte count. */
    suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit)
}

suspend fun ByteSource.read(offset: Long, length: Long, priority: Priority): ByteArray {
    val out = ByteArray(length.toInt())
    var at = 0
    stream(offset, length, priority) { buf, n -> buf.copyInto(out, at, 0, n); at += n }
    if (at != out.size) throw CorruptArchive("Expected ${out.size} bytes, got $at")
    return out
}

open class CorruptArchive(message: String) : Exception(message)
