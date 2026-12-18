package app.fukreader.engine.library

import kotlin.concurrent.Volatile
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.fukreader.db.ComicDb
import app.fukreader.engine.archive.NaturalOrder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock

/** Everything the app remembers. The UI observes [library]; writers go through the methods here. */
class LibraryStore(internal val db: ComicDb, private val io: CoroutineDispatcher, private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    internal val q get() = db.libraryQueries
    /** SQLite allows one writer at a time; taking turns here means it never has to refuse one. */
    private val writer = io.limitedParallelism(1)

    /** Titles and issues taken off the shelf. Their files are never touched. */
    private val hiddenFlow = q.settings().asFlow().mapToList(io).map { l -> l.firstOrNull { it.key == HIDDEN }?.value_ }.distinctUntilChanged().map(::ids)

    @Volatile private var named: Map<String, Triple<List<String>, String, List<IssueName>>> = emptyMap()

    val library: Flow<Library> = combine(q.titles().asFlow().mapToList(io), q.issues().asFlow().mapToList(io), hiddenFlow) { titles, all, hidden ->
        val before = named; val now = HashMap<String, Triple<List<String>, String, List<IssueName>>>()
        val byTitle = all.filter { it.id !in hidden && it.title_id !in hidden }.groupBy { it.title_id }
        Library(titles.mapNotNull { t ->
            val source = SourceKind.valueOf(t.source)
            val rows = byTitle[t.id].orEmpty(); val files = rows.map { it.name }
            // Working out names is the slow part, and they only change when the files do.
            val names = (before[t.id]?.takeIf { it.first == files && it.second == t.name } ?: Triple(files, t.name, IssueName.all(files, t.name))).also { now[t.id] = it }.third
            val issues = rows.mapIndexed { i, r ->
                Issue(
                    r.id, t.id, t.name, source, r.name, r.location, r.size, r.version, r.added, r.fresh == 1L, r.page_count?.toInt(),
                    r.updated?.let { Position(r.page!!.toInt(), r.count!!.toInt(), r.finished == 1L, it) },
                    r.download?.let(OfflineState::valueOf) ?: OfflineState.NONE, r.parent, names[i],
                )
            }.sortedWith { a, b -> NaturalOrder.compare(a.fileName, b.fileName) }
            if (issues.isEmpty()) null else Title(t.id, t.name, t.path, source, issues)
        }, loaded = true).also { named = now; it.series }
    }.distinctUntilChanged().flowOn(io)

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

    suspend fun setPageCounts(counts: Map<String, Int>) = tx { for ((id, n) in counts) q.issuePages(n.toLong(), id) }

    fun bookmarks(issueId: String): Flow<List<Int>> = q.bookmarksOf(issueId).asFlow().mapToList(io).map { l -> l.map { it.toInt() } }
    suspend fun setBookmark(issueId: String, page: Int, on: Boolean) = tx { q.bookmarkPut(issueId, page.toLong(), on.toLong(), now()) }

    // ---- comics on this device ----

    /** Adds single files. Files numbered as one reading list stay together; others go to their series. */
    suspend fun addFiles(files: List<LocalFile>) = tx {
        val together = files.size > 1 && IssueName.isReadingList(files.map { it.name })
        val shared = files.mapNotNull { it.folder }.distinct().singleOrNull()
        val common by lazy { files.groupingBy { IssueName.series(it.name.replace(Regex("^\\d+\\s+"), "")) }.eachCount().maxBy { it.value }.key }
        for (f in files) {
            val title = if (together) shared ?: common else IssueName.series(f.name); val titleId = "local:$title"
            q.titlePut(titleId, SourceKind.LOCAL.name, title, "On this device › $title")
            putLocal("local:" + (f.name + f.size).hash(), titleId, null, f, fresh = false)
        }
        unhide(files.map { "local:" + (it.name + it.size).hash() })
        q.titleDeleteEmpty()
    }

    val folders: Flow<List<LocalRoot>> = setting(ROOTS).map(::roots)

    /** Adds a folder, or looks through one again. Returns how many issues are new. */
    suspend fun putFolder(root: LocalRoot, entries: List<LocalEntry>, chosen: Boolean): Int = tx {
        if (chosen) saveRoots(readRoots().filter { it.location != root.location } + root)
        // "Secret Wars/Secret Wars/…": step over folders that only wrap another one.
        var skip = 0; var name = root.name
        while (entries.isNotEmpty() && entries.none { it.path.size == skip } && entries.mapTo(HashSet()) { it.path[skip] }.size == 1) { name = entries[0].path[skip]; skip++ }
        if (!chosen && unchanged(root, entries, skip)) return@tx 0 // the usual case when the app opens
        var added = 0; val seen = HashSet<String>(); val titleIds = HashSet<String>()
        for ((folder, files) in entries.groupBy { it.path.getOrNull(skip) }) {
            val title = folder ?: name; val titleId = titleId(root, folder); titleIds += titleId
            q.titlePut(titleId, SourceKind.LOCAL.name, title, "On this device › " + if (folder == null) name else "$name › $folder")
            for (f in files) {
                val id = localId(titleId, f.file); seen += id
                val loose = "local:" + (f.file.name + f.file.size).hash()
                val isNew = q.issueGet(id).executeAsOneOrNull() == null
                if (isNew) {
                    // Picked one by one earlier? Move it here, with the reading position.
                    q.issueGet(loose).executeAsOneOrNull()?.let { q.progressGet(loose).executeAsOneOrNull()?.let { p -> q.progressPut(id, p.page, p.count, p.finished, p.updated) }; q.issueDelete(loose) }
                    added++
                }
                putLocal(id, titleId, root.location, f.file, fresh = isNew && !chosen)
            }
        }
        q.issuesOfSource(SourceKind.LOCAL.name).executeAsList().filter { it.parent == root.location && it.id !in seen }.forEach { q.issueDelete(it.id) }
        if (chosen) unhide(seen + titleIds)
        q.titleDeleteEmpty(); added
    }

    private fun unchanged(root: LocalRoot, entries: List<LocalEntry>, skip: Int): Boolean {
        val here = entries.mapTo(HashSet()) { e -> val t = titleId(root, e.path.getOrNull(skip)); listOf(localId(t, e.file), t, e.file.location, version(e.file)) }
        return here == q.issuesOfSource(SourceKind.LOCAL.name).executeAsList().filter { it.parent == root.location }.mapTo(HashSet()) { listOf(it.id, it.title_id, it.location.orEmpty(), it.version) }
    }
    private fun titleId(root: LocalRoot, folder: String?) = "local:" + (root.location + "/" + folder.orEmpty()).hash()
    private fun localId(titleId: String, f: LocalFile) = "local:" + (titleId + f.name + f.size).hash()
    private fun version(f: LocalFile) = "l" + (f.name + f.size + f.modified).hash()

    private fun putLocal(id: String, titleId: String, root: String?, f: LocalFile, fresh: Boolean) {
        val old = q.issueGet(id).executeAsOneOrNull()
        q.issuePut(id, titleId, root, f.name, f.location, f.size, version(f), old?.added ?: now(), old?.fresh ?: if (fresh) 1 else 0, old?.page_count)
    }

    /** Takes issues off the shelf. The files stay where they are. */
    suspend fun remove(issues: List<Issue>, titles: List<Title>) = tx {
        val all = issues + titles.flatMap { it.issues }
        val roots = readRoots(); val ids = HashSet(readHidden())
        for (i in all) if (i.source == SourceKind.LOCAL && q.issueGet(i.id).executeAsOneOrNull()?.parent == null) q.issueDelete(i.id) else if (titles.none { it.id == i.titleId }) ids += i.id
        ids += titles.filter { t -> q.titles().executeAsList().any { it.id == t.id } }.map { it.id }
        // A folder with nothing left on the shelf is forgotten, so adding it again starts afresh.
        val left = q.issuesOfSource(SourceKind.LOCAL.name).executeAsList()
        for (r in roots) { val mine = left.filter { it.parent == r.location }; if (mine.all { it.id in ids || it.title_id in ids }) { mine.forEach { q.issueDelete(it.id); ids -= it.id; ids -= it.title_id }; saveRoots(readRoots() - r) } }
        saveHidden(ids); q.titleDeleteEmpty()
    }

    val hiddenCount: Flow<Int> = hiddenFlow.map { it.size }
    suspend fun restoreHidden() = tx { saveHidden(emptySet()) }

    internal suspend fun rootsNow() = tx { readRoots() }
    private fun readRoots() = roots(q.settingGet(ROOTS).executeAsOneOrNull())
    private fun saveRoots(r: List<LocalRoot>) = q.settingPut(ROOTS, Json.encodeToString(r))
    private fun roots(v: String?) = v?.let { Json.decodeFromString<List<LocalRoot>>(it) }.orEmpty()
    private fun ids(v: String?) = v?.let { Json.decodeFromString<Set<String>>(it) }.orEmpty()
    private fun readHidden() = ids(q.settingGet(HIDDEN).executeAsOneOrNull())
    private fun saveHidden(v: Set<String>) = q.settingPut(HIDDEN, Json.encodeToString(v))
    private fun unhide(v: Collection<String>) { val h = readHidden(); if (h.any { it in v }) saveHidden(h - v.toSet()) }

    internal suspend fun <T> tx(block: () -> T): T = withContext(writer) { db.transactionWithResult { block() } }

    private fun Boolean.toLong() = if (this) 1L else 0L

    private companion object { const val HIDDEN = "hidden"; const val ROOTS = "local.roots" }
}

/** One file on this device. [folder] is the name of the folder it was picked from, if that is known. */
data class LocalFile(val name: String, val location: String, val folder: String?, val size: Long, val modified: Long)
/** A file inside a chosen folder; [path] names the folders in between. */
data class LocalEntry(val path: List<String>, val file: LocalFile)
/** A folder the person added. */
@Serializable data class LocalRoot(val location: String, val name: String)
/** Lists the comics in a folder, at any depth. Null when the folder can't be reached. */
fun interface FolderLister { suspend fun list(location: String): List<LocalEntry>? }

internal fun String.hash() = encodeUtf8().md5().hex()
