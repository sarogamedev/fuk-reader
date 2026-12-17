package app.fukreader.engine.library

import app.fukreader.engine.archive.ByteSource
import app.fukreader.engine.archive.ComicArchive
import app.fukreader.engine.archive.FileByteSource
import app.fukreader.engine.archive.read
import app.fukreader.engine.cache.PageLoader
import app.fukreader.engine.cache.PageStore
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.Priority
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okio.FileSystem

/** Shrinks an encoded image to at most [width] px wide, re-encoded. */
fun interface Thumbnailer { suspend fun shrink(image: ByteArray, width: Int): ByteArray }

/** Opens a file the user picked on this device. */
fun interface LocalOpener { suspend fun open(location: String): ByteSource }

/** Opens issues from wherever they are: offline copy, this device, or Drive. */
class Comics(
    private val store: LibraryStore, private val drive: DriveClient, private val downloads: Downloads, private val local: LocalOpener,
    private val pages: PageStore, private val covers: PageStore, private val thumbnailer: Thumbnailer,
    private val fs: FileSystem, private val io: CoroutineDispatcher,
) {
    private val locks = HashMap<String, Mutex>()
    private val locksGuard = Mutex()

    private suspend fun source(issue: Issue): ByteSource = when {
        issue.source == SourceKind.LOCAL -> local.open(issue.location!!)
        else -> downloads.file(issue)?.let { FileByteSource(fs, it, io) } ?: drive.source(issue.id, issue.size)
    }

    /** The page list, read from the file once and then kept on disk. */
    suspend fun archive(issue: Issue, priority: Priority): ComicArchive {
        val key = "index/${issue.cacheKey}"
        covers.read(key)?.let { b -> runCatching { return Json.decodeFromString(b.decodeToString()) } }
        val archive = ComicArchive.open(source(issue), priority)
        covers.write(key, Json.encodeToString(archive).encodeToByteArray())
        store.setPageCount(issue.id, archive.pages.size)
        return archive
    }

    suspend fun open(issue: Issue, scope: CoroutineScope): PageLoader =
        PageLoader(scope, archive(issue, Priority.VISIBLE), source(issue), pages, issue.cacheKey)

    /** A small cover image. Made once per issue, then served from disk. */
    suspend fun cover(issue: Issue, priority: Priority = Priority.COVER): ByteArray {
        val key = "cover/${issue.cacheKey}"
        covers.read(key)?.let { return it }
        return lock(key).withLock {
            covers.read(key)?.let { return it }
            val first = archive(issue, priority).pages.first()
            val pageKey = "${issue.cacheKey}/0"
            val bytes = pages.read(pageKey) ?: ComicArchive.extract(first, source(issue).read(first.offset, first.span, priority)).also { pages.write(pageKey, it) }
            thumbnailer.shrink(bytes, COVER_WIDTH).also { covers.write(key, it) }
        }
    }

    /** A thumbnail for the page strip, only from pages that are already on disk. */
    suspend fun pageThumb(issue: Issue, page: Int): ByteArray? {
        val key = "thumb/${issue.cacheKey}/$page"
        covers.read(key)?.let { return it }
        val bytes = pages.read("${issue.cacheKey}/$page") ?: return null
        return thumbnailer.shrink(bytes, THUMB_WIDTH).also { covers.write(key, it) }
    }

    private suspend fun lock(key: String) = locksGuard.withLock { locks.getOrPut(key) { Mutex() } }

    private companion object { const val COVER_WIDTH = 480; const val THUMB_WIDTH = 120 }
}
