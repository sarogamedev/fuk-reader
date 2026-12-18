package app.fukreader.engine.library

import app.fukreader.engine.archive.pageNumber
import kotlinx.coroutines.CompletableDeferred
import app.fukreader.engine.archive.firstPicture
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
    /** Runs something in the background, whenever there is time. */
    private val later: (suspend () -> Unit) -> Unit = { },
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

    private suspend fun archive(issue: Issue, priority: Priority, open: ByteSource?, found: (ComicArchive) -> Boolean = { true }): ComicArchive {
        val key = "index/${issue.cacheKey}"
        covers.read(key)?.let { b -> runCatching { return Json.decodeFromString(b.decodeToString()) } }
        val archive = if (open != null) ComicArchive.open(open, priority, issue.fileName, found) else source(issue).use { ComicArchive.open(it, priority, issue.fileName, found) }
        covers.write(key, Json.encodeToString(archive).encodeToByteArray())
        counted(issue.id, archive.pages.size)
        return archive
    }

    /** Finds the pages of an issue before anyone opens it: a few kilobytes, but for a .cbr dozens of round trips. Once at a time per issue. */
    suspend fun index(issue: Issue): ComicArchive = lock("index/${issue.cacheKey}").withLock { archive(issue, Priority.INDEX, null) }
    suspend fun hasIndex(issue: Issue) = covers.contains("index/${issue.cacheKey}")

    suspend fun open(issue: Issue, scope: CoroutineScope): PageLoader {
        val source = source(issue)
        // Held for as long as the issue is open.
        scope.coroutineContext[Job]?.invokeOnCompletion { source.close() }
        val archive = if (issue.source == SourceKind.DRIVE) drive.urgently { archive(issue, Priority.OPEN, source) } else archive(issue, Priority.VISIBLE, source)
        if (archive.solid) unpackSolid(issue, archive, source)
        return PageLoader(scope, archive, source, pages, issue.cacheKey)
    }

    /** Reads the page list ahead of time, so the issue opens at once. A .cbr on Drive takes many small requests. */
    suspend fun prepare(issue: Issue) {
        if (issue.source == SourceKind.DRIVE) try { index(issue) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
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

    suspend fun hasCover(issue: Issue) = covers.contains(front(issue))
    /** Covers made before 1.4.2 are under "cover/": some of them show whichever page was stored first. */
    private fun front(issue: Issue) = "front/${issue.cacheKey}"

    /** A small image of the first page. Made once per issue, then served from disk. Safe to call from the main thread. */
    suspend fun cover(issue: Issue, priority: Priority = Priority.COVER): ByteArray =
        covers.read(front(issue)) ?: withContext(quiet) { makeCover(issue, priority) } // unpacking and shrinking is heavy work

    private suspend fun makeCover(issue: Issue, priority: Priority): ByteArray = lock(front(issue)).withLock {
        covers.read(front(issue))?.let { return it }
        val old = covers.read("cover/${issue.cacheKey}")
        if (old != null && issue.source == SourceKind.LOCAL) return old.also { covers.write(front(issue), it) }
        val page = try { firstPage(issue, priority) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return old ?: throw e } // no connection: better than nothing
        thumbnailer.shrink(page, COVER_WIDTH).also { covers.write(front(issue), it) }
    }

    /** Page one, as it is in the file. It is kept, so opening the issue shows it at once. */
    private suspend fun firstPage(issue: Issue, priority: Priority): ByteArray {
        val key = "${issue.cacheKey}/0"
        pages.read(key)?.let { return it }
        return source(issue).use { source ->
            val far = source !is FileByteSource && issue.source == SourceKind.DRIVE
            // On Drive every request costs a round trip, so the cover comes in one if the file allows it.
            val quick = if (!far || covers.contains("index/${issue.cacheKey}")) null else firstPicture(source, priority)
            if (far) { if (quick != null) later { index(issue) } else return@use shuffled(issue, source, priority) }
            quick ?: archive(issue, priority, source).let { a -> if (a.solid) { unpackSolid(issue, a, source); pages.read(key)!! } else a.pages.first().let { a.extract(it, source.read(it.offset, it.span, priority)) } }
        }.also { pages.write(key, it) }
    }

    /** The pages are in no particular order: looks for page 0 from several points at once. The rest of the list is finished afterwards. */
    private suspend fun shuffled(issue: Issue, source: ByteSource, priority: Priority): ByteArray {
        val cover = CompletableDeferred<ComicArchive>()
        later {
            try { cover.complete(archive(issue, Priority.COVER, null) { a -> if (pageNumber(a.pages.last().name) == 0) cover.complete(a.copy(pages = listOf(a.pages.last()))); true }) } catch (e: Throwable) { cover.completeExceptionally(e); throw e }
        }
        val a = cover.await()
        return if (a.solid) { unpackSolid(issue, a, source); pages.read("${issue.cacheKey}/0")!! } else a.pages.first().let { a.extract(it, source.read(it.offset, it.span, priority)) }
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
