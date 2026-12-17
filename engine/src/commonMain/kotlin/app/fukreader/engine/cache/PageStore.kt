package app.fukreader.engine.cache

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/** Disk cache with a size limit. Least recently used files go first. Safe to delete at any time. */
class PageStore(private val fs: FileSystem, private val root: Path, private val io: CoroutineDispatcher, limit: Long) {
    private val lock = Mutex()
    private val lru = LinkedHashMap<String, Long>() // relative path -> size, oldest first
    private var loaded = false
    private var total = 0L
    var limit: Long = limit
        private set

    suspend fun size(): Long = locked { total }

    suspend fun setLimit(bytes: Long) = locked { limit = bytes; trim() }

    suspend fun contains(key: String): Boolean = locked { key in lru }

    suspend fun read(key: String): ByteArray? = locked {
        val size = lru.remove(key) ?: return@locked null
        val data = runCatching { fs.read(root / key) { readByteArray() } }.getOrNull()
        if (data == null) { total -= size; null } else { lru[key] = size; data }
    }

    suspend fun write(key: String, data: ByteArray) = locked {
        val path = root / key
        fs.createDirectories(path.parent!!)
        val tmp = path.parent!! / "${path.name}.tmp"
        fs.write(tmp) { write(data) }
        fs.atomicMove(tmp, path)
        total += data.size - (lru.remove(key) ?: 0)
        lru[key] = data.size.toLong()
        trim()
    }

    suspend fun clear() = locked { fs.deleteRecursively(root, mustExist = false); lru.clear(); total = 0 }

    private fun trim() {
        val it = lru.entries.iterator()
        while (total > limit && lru.size > 1 && it.hasNext()) {
            val (key, size) = it.next()
            runCatching { fs.delete(root / key) }
            total -= size; it.remove()
        }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(io) {
        lock.withLock {
            if (!loaded) {
                loaded = true
                if (fs.exists(root)) fs.listRecursively(root).mapNotNull { p -> fs.metadataOrNull(p)?.takeIf { it.isRegularFile }?.let { p to it } }
                    .toList().sortedBy { it.second.lastModifiedAtMillis ?: 0 }
                    .forEach { (p, m) ->
                        if (p.name.endsWith(".tmp")) fs.delete(p)
                        else { lru[p.relativeTo(root).toString()] = m.size ?: 0; total += m.size ?: 0 }
                    }
            }
            block()
        }
    }
}
