package app.fukreader.engine.library

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.fukreader.db.ComicDb
import app.fukreader.engine.archive.NaturalOrder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock

/** Everything the app remembers. The UI observes [library]; writers go through the methods here. */
class LibraryStore(internal val db: ComicDb, private val io: CoroutineDispatcher, private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    internal val q get() = db.libraryQueries
    /** SQLite allows one writer at a time; taking turns here means it never has to refuse one. */
    private val writer = io.limitedParallelism(1)

    val library: Flow<Library> = combine(q.titles().asFlow().mapToList(io), q.issues().asFlow().mapToList(io)) { titles, rows ->
        val byTitle = rows.groupBy { it.title_id }
        Library(titles.mapNotNull { t ->
            val source = SourceKind.valueOf(t.source)
            val issues = byTitle[t.id].orEmpty().map { r ->
                Issue(
                    r.id, t.id, t.name, source, r.name, r.location, r.size, r.version, r.added, r.fresh == 1L, r.page_count?.toInt(),
                    r.updated?.let { Position(r.page!!.toInt(), r.count!!.toInt(), r.finished == 1L, it) },
                    r.download?.let(OfflineState::valueOf) ?: OfflineState.NONE,
                )
            }.sortedWith { a, b -> NaturalOrder.compare(a.fileName, b.fileName) }
            if (issues.isEmpty()) null else Title(t.id, t.name, t.path, source, issues)
        }, loaded = true)
    }.flowOn(io)

    fun setting(key: String): Flow<String?> = q.settings().asFlow().mapToList(io).map { l -> l.firstOrNull { it.key == key }?.value_ }
    val settings: Flow<Map<String, String>> = q.settings().asFlow().mapToList(io).map { l -> l.associate { it.key to it.value_ } }
    suspend fun get(key: String): String? = tx { q.settingGet(key).executeAsOneOrNull() }
    suspend fun put(key: String, value: String?) = tx { if (value == null) q.settingDelete(key) else q.settingPut(key, value) }

    suspend fun savePosition(issueId: String, page: Int, count: Int) = tx {
        val before = q.progressGet(issueId).executeAsOneOrNull()
        val finished = page >= count - 1
        if (before == null || before.page != page.toLong() || before.finished != finished.toLong())
            q.progressPut(issueId, page.toLong(), count.toLong(), finished.toLong(), now())
        q.issueSeen(issueId); q.issuePages(count.toLong(), issueId)
    }

    suspend fun markRead(issues: List<Issue>, read: Boolean) = tx {
        for (i in issues) {
            val n = (i.pageCount ?: i.position?.count ?: 1).toLong()
            q.progressPut(i.id, if (read) n - 1 else 0, n, read.toLong(), now()); q.issueSeen(i.id)
        }
    }

    suspend fun setPageCount(issueId: String, count: Int) = tx { q.issuePages(count.toLong(), issueId) }

    fun bookmarks(issueId: String): Flow<List<Int>> = q.bookmarksOf(issueId).asFlow().mapToList(io).map { l -> l.map { it.toInt() } }
    suspend fun setBookmark(issueId: String, page: Int, on: Boolean) = tx { q.bookmarkPut(issueId, page.toLong(), on.toLong(), now()) }

    /** Adds .cbz files from this device under one title per folder. */
    suspend fun addLocal(files: List<LocalFile>) = tx {
        for (f in files) {
            val titleId = "local:" + f.folder
            q.titlePut(titleId, SourceKind.LOCAL.name, f.folder, "On this device › ${f.folder}")
            val version = "l" + (f.location + f.size + f.modified).hash()
            // The id ignores the location, so a moved file keeps its reading position.
            val id = "local:" + (f.name + f.size).hash()
            val old = q.issueGet(id).executeAsOneOrNull()
            q.issuePut(id, titleId, null, f.name, f.location, f.size, version, old?.added ?: now(), 0, old?.page_count)
        }
        q.titleDeleteEmpty()
    }

    suspend fun removeLocal(issueIds: List<String>) = tx { issueIds.forEach { q.issueDelete(it) }; q.titleDeleteEmpty() }

    internal suspend fun <T> tx(block: () -> T): T = withContext(writer) { db.transactionWithResult { block() } }

    private fun Boolean.toLong() = if (this) 1L else 0L
}

data class LocalFile(val name: String, val location: String, val folder: String, val size: Long, val modified: Long)

internal fun String.hash() = encodeUtf8().md5().hex()
