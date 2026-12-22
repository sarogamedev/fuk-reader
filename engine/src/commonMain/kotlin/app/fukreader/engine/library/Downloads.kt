package app.fukreader.engine.library

import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.Offline
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.SignInRequired
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

/** Whole issues kept on the device. One at a time, in small pieces, so reading always comes first. */
class Downloads(
    private val store: LibraryStore, private val drive: DriveClient, private val fs: FileSystem, private val dir: Path,
    private val scope: CoroutineScope, private val io: CoroutineDispatcher,
) {
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Issue id -> fraction, for issues being downloaded now. */
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()
    private var worker: Job? = null
    private var current: Pair<String, Job>? = null
    private val _active = MutableStateFlow(false)
    /** True while there is work, so Android can keep the app running for it. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    suspend fun file(issue: Issue): Path? = withContext(io) {
        if (issue.offline == OfflineState.READY) path(issue.id, issue.version).takeIf(fs::exists) else null
    }

    suspend fun add(issues: List<Issue>) {
        val drive = issues.filter { it.source == SourceKind.DRIVE && it.offline != OfflineState.READY }
        store.tx { drive.forEachIndexed { i, it -> store.q.downloadPut(it.id, OfflineState.QUEUED.name, it.version, kotlin.time.Clock.System.now().toEpochMilliseconds() + i) } }
        resume()
    }

    suspend fun remove(issues: List<Issue>) {
        val ids = issues.map { it.id }.toSet()
        store.tx { ids.forEach { store.q.downloadDelete(it) } }
        current?.let { (id, job) -> if (id in ids) job.cancel() }
        withContext(io) { issues.forEach { delete(it.id) } }
    }

    suspend fun usedBytes(): Long = withContext(io) { if (fs.exists(dir)) fs.list(dir).sumOf { fs.metadata(it).size ?: 0 } else 0 }

    /** Picks the queue up again: after adding, at app start, and when the network is back. */
    fun resume() {
        if (worker?.isActive == true) return
        worker = scope.launch(io) {
            _active.value = true
            try { while (true) { if (!next()) break } } finally { _active.value = false }
        }
    }

    private suspend fun next(): Boolean {
        val row = store.tx {
            store.q.downloads().executeAsList().firstOrNull { it.state == OfflineState.QUEUED.name }?.let { d -> store.q.issueGet(d.issue_id).executeAsOneOrNull() ?: run { store.q.downloadDelete(d.issue_id); null } }
        } ?: return store.tx { store.q.downloads().executeAsList().any { it.state == OfflineState.QUEUED.name } }
        var offline = false
        val job = scope.launch(io) {
            val state = try { fetch(row.id, row.version, row.size); OfflineState.READY }
            catch (e: CancellationException) { throw e }
            catch (_: Offline) { offline = true; OfflineState.QUEUED } // keeps its place, and what it has so far
            catch (_: SignInRequired) { offline = true; OfflineState.QUEUED }
            catch (_: Exception) { OfflineState.FAILED }
            store.tx { if (store.q.downloadGet(row.id).executeAsOneOrNull() != null) store.q.downloadPut(row.id, state.name, row.version, 0) }
        }
        current = row.id to job; job.join(); current = null
        _progress.update { it - row.id }
        return !offline
    }

    private suspend fun fetch(id: String, version: String, size: Long) {
        fs.createDirectories(dir)
        val done = path(id, version); if (fs.exists(done)) return
        delete(id, keep = part(id, version).name)
        val part = part(id, version)
        var at = fs.metadataOrNull(part)?.size ?: 0
        fs.openReadWrite(part).use { file ->
            while (at < size) {
                drive.download(id, at, minOf(PIECE, size - at), Priority.BACKGROUND) { buf, n ->
                    file.write(at, buf, 0, n); at += n
                    _progress.update { it + (id to at.toFloat() / size) }
                }
            }
            file.flush()
        }
        fs.atomicMove(part, done)
    }

    private fun path(id: String, version: String) = dir / "${id.hash()}-$version.cbz"
    private fun part(id: String, version: String) = dir / "${id.hash()}-$version.part"
    /** Windows won't delete a file the reader still has open, so what is left is tried again a little later. */
    private suspend fun delete(id: String, keep: String? = null) {
        for (wait in listOf(0L, 500L, 2000L)) {
            delay(wait)
            val left = if (fs.exists(dir)) fs.list(dir).filter { it.name.startsWith(id.hash()) && it.name != keep } else emptyList()
            if (left.count { runCatching { fs.delete(it) }.isFailure } == 0) return
        }
    }

    private companion object { const val PIECE = 2L * 1024 * 1024 }
}
