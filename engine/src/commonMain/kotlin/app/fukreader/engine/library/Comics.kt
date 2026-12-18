package app.fukreader.engine.library

import app.fukreader.engine.archive.ByteSource
import app.fukreader.engine.archive.ComicArchive
import app.fukreader.engine.archive.FileByteSource
import app.fukreader.engine.archive.read
import app.fukreader.engine.archive.use
import app.fukreader.engine.cache.PageLoader
import app.fukreader.engine.cache.PageStore
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.Priority
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    private val fs: FileSystem, private val io: CoroutineDispatcher, private val quiet: CoroutineDispatcher = io,
    private val counted: (issueId: String, pages: Int) -> Unit = { _, _ -> },
) {
    private val locks = HashMap<String, Mutex>()
    private val locksGuard = Mutex()

    private suspend fun source(issue: Issue): ByteSource = withContext(io) {
        when {
            issue.source == SourceKind.LOCAL -> local.open(issue.location!!)
            else -> downloads.file(issue)?.let { FileByteSource(fs, it, io) } ?: drive.source(issue.id, issue.size)
        }
    }

    /** The page list, read from the file once and then kept on disk. */
    suspend fun archive(issue: Issue, priority: Priority): ComicArchive = archive(issue, priority, null)

    private suspend fun archive(issue: Issue, priority: Priority, open: ByteSource?): ComicArchive {
        val key = "index/${issue.cacheKey}"
        covers.read(key)?.let { b -> runCatching { return Json.decodeFromString(b.decodeToString()) } }
        val archive = if (open != null) ComicArchive.open(open, priority, issue.fileName) else source(issue).use { ComicArchive.open(it, priority, issue.fileName) }
        covers.write(key, Json.encodeToString(archive).encodeToByteArray())
        counted(issue.id, archive.pages.size)
        return archive
    }

    suspend fun open(issue: Issue, scope: CoroutineScope): PageLoader {
        val source = source(issue)
        // Held for as long as the issue is open.
        scope.coroutineContext[Job]?.invokeOnCompletion { source.close() }
        val archive = archive(issue, Priority.VISIBLE, source)
        if (archive.solid) unpackSolid(issue, archive, source)
        return PageLoader(scope, archive, source, pages, issue.cacheKey)
    }

    /** Reads the page list ahead of time, so the issue opens at once. A .cbr on Drive takes many small requests. */
    suspend fun prepare(issue: Issue) {
        if (issue.source == SourceKind.DRIVE) try { archive(issue, Priority.BACKGROUND) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
    }

    /** Solid archives have no separate pages to fetch, so all of them are unpacked up front. */
    private suspend fun unpackSolid(issue: Issue, archive: ComicArchive, source: ByteSource) {
        if (archive.pages.indices.all { pages.contains("${issue.cacheKey}/$it") }) return
        if (source.size > 400L * 1024 * 1024) throw app.fukreader.engine.archive.CorruptArchive("This .cbr is packed in a way that is too large to open here")
        val whole = source.read(0, source.size, Priority.VISIBLE); val at = archive.pages.withIndex().associate { it.value.name to it.index }
        val found = ArrayList<Pair<Int, ByteArray>>()
        app.fukreader.engine.archive.unrarAll(whole) { name, data -> at[name]?.let { found += it to data } }
        for ((i, data) in found) pages.write("${issue.cacheKey}/$i", data)
    }

    suspend fun hasCover(issue: Issue) = covers.contains("cover/${issue.cacheKey}")

    /** A small cover image. Made once per issue, then served from disk. Safe to call from the main thread. */
    suspend fun cover(issue: Issue, priority: Priority = Priority.COVER): ByteArray =
        covers.read("cover/${issue.cacheKey}") ?: withContext(quiet) { makeCover(issue, priority) } // unpacking and shrinking is heavy work

    private suspend fun makeCover(issue: Issue, priority: Priority): ByteArray {
        val key = "cover/${issue.cacheKey}"
        return lock(key).withLock {
            covers.read(key)?.let { return it }
            val pageKey = "${issue.cacheKey}/0"
            val bytes = pages.read(pageKey) ?: source(issue).use { source ->
                // A .cbr has no index at its end. For a cover from Drive, the first picture will do.
                val quick = if (source is FileByteSource || issue.source == SourceKind.LOCAL || covers.contains("index/${issue.cacheKey}")) null else ComicArchive.firstOf(source, priority, issue.fileName)
                val archive = quick ?: archive(issue, priority, source)
                if (archive.solid && quick == null) { unpackSolid(issue, archive, source); pages.read(pageKey)!! }
                else archive.pages.first().let { first -> archive.extract(first, source.read(first.offset, first.span, priority)) }.also { if (quick == null) pages.write(pageKey, it) }
            }
            thumbnailer.shrink(bytes, COVER_WIDTH).also { covers.write(key, it) }
        }
    }

    /** A thumbnail for the page strip, only from pages that are already on disk. */
    suspend fun pageThumb(issue: Issue, page: Int): ByteArray? = covers.read("thumb/${issue.cacheKey}/$page") ?: withContext(quiet) {
        val key = "thumb/${issue.cacheKey}/$page"
        val bytes = pages.read("${issue.cacheKey}/$page") ?: return@withContext null
        thumbnailer.shrink(bytes, THUMB_WIDTH).also { covers.write(key, it) }
    }

    private suspend fun lock(key: String) = locksGuard.withLock { locks.getOrPut(key) { Mutex() } }

    private companion object { const val COVER_WIDTH = 480; const val THUMB_WIDTH = 120 }
}
