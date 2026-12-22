package app.fukreader.engine.cache

import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path

/**
 * Disk cache with a size limit. Least recently used files go first. Safe to delete at any time.
 * The lock only guards the bookkeeping: reading one file never waits for another to be written, or for the first look round the folder.
 */
class PageStore(private val fs: FileSystem, private val root: Path, private val io: CoroutineDispatcher, limit: Long) {
    private val lock = Mutex()
    private val scanning = Mutex()
    /** Marks files being written by this run, so clearing up after an earlier one leaves them alone. */
    private val run = Random.nextInt().toUInt().toString(36)
    private val lru = LinkedHashMap<String, Long>() // relative path -> size, oldest first
    @Volatile private var scanned = false
    private var total = 0L
    var limit: Long = limit
        private set

    suspend fun size(): Long = withContext(io) { scan(); lock.withLock { total } }

    suspend fun setLimit(bytes: Long) = withContext(io) { limit = bytes; scan(); lock.withLock { trim() } }

    suspend fun contains(key: String): Boolean = withContext(io) { if (scanned) lock.withLock { key in lru } else fs.exists(root / key) }

    suspend fun read(key: String): ByteArray? = withContext(io) {
        if (scanned && lock.withLock { key !in lru }) return@withContext null
        val data = runCatching { fs.read(root / key) { readByteArray() } }.getOrNull()
        lock.withLock { total -= lru.remove(key) ?: 0; if (data != null) { lru[key] = data.size.toLong(); total += data.size } }
        data
    }

    suspend fun write(key: String, data: ByteArray) = withContext(io) {
        val path = root / key
        fs.createDirectories(path.parent!!)
        val tmp = path.parent!! / "${path.name}.${Random.nextInt().toUInt()}.$run.tmp"
        fs.write(tmp) { write(data) }
        // Windows won't replace a file somebody is reading. That file has the same page in it.
        try { fs.atomicMove(tmp, path) } catch (e: IOException) { runCatching { fs.delete(tmp) }; if (!fs.exists(path)) throw e }
        lock.withLock { total += data.size - (lru.remove(key) ?: 0); lru[key] = data.size.toLong() }
        scan()
        lock.withLock { trim() }
    }

    suspend fun clear() = withContext(io) { scan(); lock.withLock { if (fs.exists(root)) fs.listRecursively(root).toList().asReversed().forEach { runCatching { fs.delete(it) } }; lru.clear(); total = 0 } }

    private fun trim() {
        val it = lru.entries.iterator()
        while (total > limit && lru.size > 1 && it.hasNext()) {
            val (key, size) = it.next()
            runCatching { fs.delete(root / key) }
            total -= size; it.remove()
        }
    }

    /** Finds what earlier runs left behind. */
    private suspend fun scan() {
        if (scanned) return
        scanning.withLock {
            if (scanned) return
            val found = if (!fs.exists(root)) emptyList() else fs.listRecursively(root).mapNotNull { p -> fs.metadataOrNull(p)?.takeIf { it.isRegularFile }?.let { p to it } }.toList().sortedBy { it.second.lastModifiedAtMillis ?: 0 }
            lock.withLock {
                val recent = LinkedHashMap(lru); lru.clear()
                for ((p, m) in found) {
                    val key = p.relativeTo(root).segments.joinToString("/")
                    if (p.name.endsWith(".tmp")) { if (!p.name.endsWith(".$run.tmp")) runCatching { fs.delete(p, mustExist = false) } } else if (key !in recent) { lru[key] = m.size ?: 0; total += m.size ?: 0 }
                }
                lru.putAll(recent); scanned = true
            }
        }
    }
}
