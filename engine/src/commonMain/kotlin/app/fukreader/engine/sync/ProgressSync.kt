package app.fukreader.engine.sync

import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.library.LibraryStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Shares reading positions between devices through the app's private Drive folder.
 * Each device only ever writes its own file, so two devices can never overwrite each other;
 * the newest entry for an issue wins.
 */
class ProgressSync(private val drive: DriveClient, private val store: LibraryStore, private val deviceId: suspend () -> String) {
    @Serializable private data class Pos(val p: Int, val n: Int, val f: Boolean = false, val t: Long)
    @Serializable private data class Mark(val i: String, val p: Int, val on: Boolean, val t: Long)
    @Serializable private data class Payload(val v: Int = 1, val positions: Map<String, Pos> = emptyMap(), val marks: List<Mark> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val q get() = store.q

    suspend fun sync() = lock.withLock {
        val mine = "progress-${deviceId()}.json"
        val files = drive.appFiles()
        for (f in files.filter { it.name.startsWith("progress-") && it.name != mine }) {
            val stamp = f.md5Checksum ?: f.modifiedTime
            if (store.get("seen.${f.id}") == stamp) continue
            // A file this version can't read must not stop the others.
            runCatching { json.decodeFromString<Payload>(drive.appFileText(f.id)) }.getOrNull()?.let { merge(it); store.put("seen.${f.id}", stamp) }
        }
        val payload = snapshot()
        val text = json.encodeToString(payload)
        if (text != store.get(PUSHED) && (payload.positions.isNotEmpty() || payload.marks.isNotEmpty())) {
            val old = files.firstOrNull { it.name == mine }
            if (old == null) drive.createAppFile(mine, text) else drive.updateAppFile(old.id, text)
            store.put(PUSHED, text)
        }
    }

    private suspend fun snapshot() = store.tx {
        Payload(
            positions = q.progressAll().executeAsList().sortedBy { it.issue_id }.associate { it.issue_id to Pos(it.page.toInt(), it.count.toInt(), it.finished == 1L, it.updated) },
            marks = q.bookmarkAll().executeAsList().sortedWith(compareBy({ it.issue_id }, { it.page })).map { Mark(it.issue_id, it.page.toInt(), it.active == 1L, it.updated) },
        )
    }

    private suspend fun merge(p: Payload) = store.tx {
        for ((id, r) in p.positions) {
            val here = q.progressGet(id).executeAsOneOrNull()
            if (here == null || here.updated < r.t) { q.progressPut(id, r.p.toLong(), r.n.toLong(), if (r.f) 1 else 0, r.t); q.issueSeen(id) }
        }
        for (m in p.marks) {
            val here = q.bookmarkGet(m.i, m.p.toLong()).executeAsOneOrNull()
            if (here == null || here.updated < m.t) q.bookmarkPut(m.i, m.p.toLong(), if (m.on) 1 else 0, m.t)
        }
    }

    private companion object { const val PUSHED = "progress.pushed" }
}
