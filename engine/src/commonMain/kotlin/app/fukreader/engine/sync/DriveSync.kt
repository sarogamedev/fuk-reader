package app.fukreader.engine.sync

import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.DriveError
import app.fukreader.engine.drive.DriveFile
import app.fukreader.engine.library.LibraryStore
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SourceKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Instant

data class FolderStats(val comics: Int = 0, val bytes: Long = 0)
data class LibraryRoot(val id: String, val name: String, val path: String, val excluded: Set<String>)

/**
 * Keeps the library in step with one Drive folder. Each folder directly inside it is a title;
 * deeper folders belong to the title above them.
 */
class DriveSync(private val drive: DriveClient, private val store: LibraryStore) {
    private val lock = Mutex()
    private val q get() = store.q

    suspend fun root(): LibraryRoot? {
        return LibraryRoot(store.get(ROOT) ?: return null, store.get(ROOT_NAME).orEmpty(), store.get(ROOT_PATH).orEmpty(), excluded())
    }

    suspend fun choose(id: String, name: String, path: String, excluded: Set<String>) = lock.withLock {
        val same = store.get(ROOT) == id
        store.put(ROOT, id); store.put(ROOT_NAME, name); store.put(ROOT_PATH, path)
        store.put(EXCLUDED, Json.encodeToString(excluded)); store.put(TOKEN, null)
        if (!same) store.put(SCANNED, null)
    }

    suspend fun forget() = lock.withLock {
        listOf(ROOT, ROOT_NAME, ROOT_PATH, EXCLUDED, TOKEN, SCANNED, LAST).forEach { store.put(it, null) }
        store.tx { q.issuesOfSource(SourceKind.DRIVE.name).executeAsList().forEach { q.issueDelete(it.id) }; q.foldersClear(); q.titleDeleteEmpty() }
    }

    /** Brings the library up to date. Uses the change feed when it can. Returns the number of new issues. */
    suspend fun sync(): Int = lock.withLock {
        val root = root() ?: return 0
        val token = store.get(TOKEN)
        val added = if (token == null) scan(root) else try { follow(root, token) } catch (e: DriveError) {
            if (e.status in listOf(400, 404, 410)) scan(root) else throw e // the feed has expired
        }
        store.put(LAST, Clock.System.now().toEpochMilliseconds().toString())
        added
    }

    /** Comics inside each of [folders], at any depth. Reports as it goes deeper. */
    suspend fun stats(folders: List<String>, report: (Map<String, FolderStats>) -> Unit) {
        val top = folders.associateWith { it }.toMutableMap()
        val out = folders.associateWith { FolderStats() }.toMutableMap()
        var level = folders; var depth = 0
        while (level.isNotEmpty() && depth++ < 6) {
            val next = ArrayList<String>()
            for (f in drive.children(level)) {
                val owner = f.parents.firstNotNullOfOrNull { top[it] } ?: continue
                if (f.isFolder) { if (f.id !in top) { top[f.id] = owner; next += f.id } }
                else if (f.isComic) out[owner] = out.getValue(owner).let { FolderStats(it.comics + 1, it.bytes + f.size) }
            }
            report(out.toMap()); level = next
        }
    }

    // ---- full scan ----

    private class Found(val file: DriveFile, val titleId: String, val parent: String)

    private suspend fun scan(root: LibraryRoot): Int {
        // Taken first, so anything that changes during the scan shows up in the next sync.
        val token = drive.startToken()
        val folders = LinkedHashMap<String, Pair<String?, String>>() // id -> parent, title
        folders[root.id] = null to root.id
        val names = HashMap<String, String>(); names[root.id] = LOOSE
        val found = walk(root, listOf(root.id), folders, names)
        if (folders.size == 1) names[root.id] = root.name // a folder of plain files is itself the title
        val first = store.get(SCANNED) == null
        val added = store.tx {
            q.foldersClear(); folders.forEach { (id, v) -> q.folderPut(id, v.first, v.second) }
            names.forEach { (id, name) -> putTitle(root, id, name) }
            val seen = found.mapTo(HashSet()) { it.file.id }
            q.issuesOfSource(SourceKind.DRIVE.name).executeAsList().filter { it.id !in seen }.forEach { q.issueDelete(it.id) }
            val n = found.count { put(it.file, it.titleId, it.parent, fresh = !first) }
            q.titleDeleteEmpty(); n
        }
        store.put(TOKEN, token); store.put(SCANNED, "1")
        return if (first) 0 else added
    }

    private suspend fun walk(root: LibraryRoot, start: List<String>, folders: MutableMap<String, Pair<String?, String>>, names: MutableMap<String, String>): List<Found> {
        val found = ArrayList<Found>(); var level = start
        while (level.isNotEmpty()) {
            val next = ArrayList<String>()
            for (f in drive.children(level)) {
                val parent = f.parents.firstOrNull { it in folders } ?: continue
                if (f.isFolder) {
                    if (f.id in folders || f.id in root.excluded) continue
                    val title = if (parent == root.id) f.id.also { names[it] = f.name } else folders.getValue(parent).second
                    folders[f.id] = parent to title; next += f.id
                } else if (f.isComic) found += Found(f, folders.getValue(parent).second, parent)
            }
            level = next
        }
        return found
    }

    // ---- change feed ----

    private suspend fun follow(root: LibraryRoot, token: String): Int {
        val (changes, nextToken) = drive.changes(token)
        val folders = store.tx { q.folders().executeAsList() }.associateTo(LinkedHashMap()) { it.id to (it.parent to it.title_id) }
        val names = HashMap<String, String>(); val found = ArrayList<Found>(); val gone = ArrayList<String>(); val goneFolders = LinkedHashSet<String>()
        // Folders first: a new folder and its files usually arrive together.
        for (c in changes.sortedByDescending { it.file?.isFolder == true }) {
            val id = c.fileId ?: c.file?.id ?: continue
            val f = c.file?.takeIf { !c.removed && !it.trashed }
            val parent = f?.parents?.firstOrNull { it in folders && it !in goneFolders }
            when {
                id == root.id -> Unit
                f == null || parent == null -> if (id in folders) goneFolders += id else gone += id
                f.isFolder -> {
                    val title = if (parent == root.id) id else folders.getValue(parent).second
                    if (parent == root.id) names[id] = f.name
                    if (id in root.excluded) continue
                    if (folders[id]?.second != title) { folders[id] = parent to title; found += walk(root, listOf(id), folders, names) } else folders[id] = parent to title
                }
                f.isComic -> found += Found(f, folders.getValue(parent).second, parent)
                else -> gone += id // renamed to something that is no longer a comic
            }
        }
        do { val more = folders.filter { it.value.first in goneFolders && it.key !in goneFolders }.keys } while (goneFolders.addAll(more))
        val added = store.tx {
            goneFolders.forEach { q.folderDelete(it) }
            (folders - goneFolders).forEach { (id, v) -> q.folderPut(id, v.first, v.second) }
            names.filterKeys { it !in goneFolders }.forEach { (id, name) -> putTitle(root, id, name) }
            if (found.any { it.titleId == root.id } && q.titles().executeAsList().none { it.id == root.id }) putTitle(root, root.id, LOOSE)
            q.issuesOfSource(SourceKind.DRIVE.name).executeAsList().filter { it.parent in goneFolders }.forEach { q.issueDelete(it.id) }
            gone.forEach { q.issueDelete(it) }
            val n = found.distinctBy { it.file.id }.count { put(it.file, it.titleId, it.parent, fresh = true) }
            q.titleDeleteEmpty(); n
        }
        store.put(TOKEN, nextToken)
        return added
    }

    // ---- rows ----

    private fun putTitle(root: LibraryRoot, id: String, name: String) =
        q.titlePut(id, SourceKind.DRIVE.name, name, if (id == root.id) root.path else "${root.path} › $name")

    /** Returns true if the issue is new to the library. */
    private fun put(f: DriveFile, titleId: String, parent: String, fresh: Boolean): Boolean {
        val old = q.issueGet(f.id).executeAsOneOrNull()
        val version = (f.md5Checksum ?: (f.id + f.modifiedTime)).filter { it.isLetterOrDigit() }
        val changed = old != null && old.version != version
        val added = old?.added ?: f.createdTime?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() } ?: Clock.System.now().toEpochMilliseconds()
        q.issuePut(f.id, titleId, parent, f.name, null, f.size, version, added, old?.fresh ?: if (fresh) 1 else 0, old?.page_count?.takeIf { !changed })
        // An offline copy of the old file is no use: fetch the new one.
        if (changed && q.downloadGet(f.id).executeAsOneOrNull() != null) q.downloadPut(f.id, OfflineState.QUEUED.name, version, 0)
        return old == null
    }

    private suspend fun excluded(): Set<String> = store.get(EXCLUDED)?.let { Json.decodeFromString<Set<String>>(it) }.orEmpty()

    companion object {
        const val ROOT = "drive.root"; const val ROOT_NAME = "drive.rootName"; const val ROOT_PATH = "drive.rootPath"
        const val EXCLUDED = "drive.excluded"; const val TOKEN = "drive.changes"; const val SCANNED = "drive.scanned"; const val LAST = "drive.lastSync"
        const val LOOSE = "Loose issues"
    }
}
