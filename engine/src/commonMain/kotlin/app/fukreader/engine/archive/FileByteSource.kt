package app.fukreader.engine.archive

import app.fukreader.engine.drive.Priority
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/** A .cbz on this device: opened from disk, or downloaded for offline reading. */
class FileByteSource(private val fs: FileSystem, private val path: Path, private val io: CoroutineDispatcher) : ByteSource {
    override val size: Long = fs.metadata(path).size ?: 0

    override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) = withContext(io) {
        val buf = ByteArray(256 * 1024)
        fs.openReadOnly(path).use { file ->
            var done = 0L
            while (done < length) {
                val n = file.read(offset + done, buf, 0, minOf(buf.size.toLong(), length - done).toInt())
                if (n <= 0) throw CorruptArchive("The file ends early")
                sink(buf, n); done += n
            }
        }
    }
}
