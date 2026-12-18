package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/** A comic on this device: opened from disk, or downloaded for offline reading. */
class FileByteSource(fs: FileSystem, path: Path, private val io: CoroutineDispatcher) : ByteSource {
    private val file = fs.openReadOnly(path)
    override val size: Long = file.size()

    override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) = withContext(io) {
        val buf = ByteArray(minOf(256L * 1024, length).toInt())
        var done = 0L
        while (done < length) {
            val n = file.read(offset + done, buf, 0, minOf(buf.size.toLong(), length - done).toInt())
            if (n <= 0) throw CorruptArchive("The file ends early")
            sink(buf, n); done += n
        }
    }

    override fun close() = file.close()
}
