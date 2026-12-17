package app.fukreader.engine.cache

import app.fukreader.engine.archive.ByteSource
import app.fukreader.engine.archive.ComicArchive
import app.fukreader.engine.archive.PageEntry
import app.fukreader.engine.drive.Offline
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.SinkFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface PageState {
    data object Waiting : PageState
    data class Loading(val fraction: Float) : PageState
    /** The bytes are in the [PageStore]. */
    data object Ready : PageState
    data class Failed(val error: Throwable) : PageState
}

/**
 * Keeps the pages around the reader's position on disk before they are needed.
 * Neighbouring pages share one request; pages the reader has left behind are cancelled.
 */
class PageLoader(
    private val scope: CoroutineScope,
    val archive: ComicArchive,
    private val source: ByteSource,
    private val store: PageStore,
    private val key: String,
    private val ahead: Int = 4,
    private val behind: Int = 1,
    private val idleAhead: Int = 12,
) {
    private class Run(val pages: List<Int>, val priority: Priority) { var head = pages.first(); lateinit var job: Job }

    private val states = List(archive.pages.size) { MutableStateFlow<PageState>(PageState.Waiting) }
    private val lock = Mutex()
    private val runs = ArrayList<Run>()
    private var window = Window(0, 1, true)

    private data class Window(val page: Int, val visible: Int, val forward: Boolean)

    val count get() = archive.pages.size
    fun state(page: Int): StateFlow<PageState> = states[page].asStateFlow()
    fun storeKey(page: Int) = "$key/$page"

    /** Tells the loader where the reader is. Cheap; call it on every page change. */
    fun focus(page: Int, visible: Int = 1, forward: Boolean = true) {
        scope.launch {
            lock.withLock {
                window = Window(page, visible, forward)
                // Coming back to a page that failed for lack of a connection is reason enough to try again.
                for (p in page until page + visible) states.getOrNull(p)?.let { if ((it.value as? PageState.Failed)?.error is Offline) it.value = PageState.Waiting }
                plan()
            }
        }
    }

    fun retry(page: Int) {
        scope.launch { lock.withLock { if (states[page].value is PageState.Failed) states[page].value = PageState.Waiting; plan() } }
    }

    /** The image bytes of a page, waiting for it to arrive if needed. */
    suspend fun bytes(page: Int): ByteArray {
        while (true) {
            when (val s = states[page].first { it is PageState.Ready || it is PageState.Failed }) {
                is PageState.Failed -> throw s.error
                else -> store.read(storeKey(page))?.let { return it }
            }
            // Evicted since it was loaded: fetch it again.
            lock.withLock { if (states[page].value == PageState.Ready) states[page].value = PageState.Waiting; start(listOf(page), Priority.VISIBLE) }
        }
    }

    private suspend fun plan() {
        val (page, visible, forward) = window
        val step = if (forward) 1 else -1
        val onScreen = (page until page + visible).filter { it in states.indices }
        val edge = if (forward) page + visible - 1 else page
        val near = (1..ahead).map { edge + it * step } + (1..behind).map { (if (forward) page else page + visible - 1) - it * step }
        val far = (ahead + 1..idleAhead).map { edge + it * step }
        val wanted = (onScreen + near + far).toSet()

        runs.filter { run -> run.pages.none { it in wanted && states[it].value != PageState.Ready } }.forEach { stop(it) }
        for (p in onScreen) {
            // Deep inside someone else's queue: take it out and fetch it now.
            runs.firstOrNull { p in it.pages && it.head != p && it.priority != Priority.VISIBLE }?.let { stop(it) }
            if (needed(p)) start(listOf(p), Priority.VISIBLE)
        }
        startMerged(near, Priority.NEXT)
        if (near.none { it in states.indices && busy(it) } && onScreen.none(::busy)) startMerged(far, Priority.BACKGROUND)
    }

    private fun busy(p: Int) = runs.any { p in it.pages } && states[p].value != PageState.Ready
    private suspend fun needed(p: Int): Boolean {
        if (p !in states.indices || busy(p) || states[p].value is PageState.Failed) return false
        if (store.contains(storeKey(p))) { states[p].value = PageState.Ready; return false }
        return true
    }

    private suspend fun startMerged(pages: List<Int>, priority: Priority) {
        val need = pages.filter { needed(it) }
        val done = HashSet<Int>()
        for (p in need) {
            if (p in done) continue
            val group = arrayListOf(p); var bytes = archive.pages[p].span
            while (true) { // grow while the next page follows directly in the file
                val next = need.firstOrNull { it !in done && it !in group && archive.pages[it].offset == archive.pages[group.last()].end } ?: break
                if (bytes + archive.pages[next].span > MAX_MERGE) break
                group += next; bytes += archive.pages[next].span
            }
            done += group; start(group, priority)
        }
    }

    private fun stop(run: Run) {
        run.job.cancel(); runs -= run
        run.pages.forEach { if (states[it].value is PageState.Loading) states[it].value = PageState.Waiting }
    }

    private fun start(pages: List<Int>, priority: Priority) {
        val run = Run(pages, priority)
        runs += run
        run.job = scope.launch {
            try { fetch(run) } catch (e: CancellationException) { throw e } catch (t: Throwable) {
                val e = if (t is SinkFailure) t.cause!! else t
                lock.withLock { if (run in runs) pages.filter { states[it].value != PageState.Ready }.take(1).forEach { states[it].value = PageState.Failed(e) } }
            }
            lock.withLock { if (runs.remove(run)) plan() }
        }
    }

    private suspend fun fetch(run: Run) {
        val entries = run.pages.map { archive.pages[it] }
        val start = entries.first().offset
        var i = 0; var at = start; var buf = ByteArray(entries[0].span.toInt()); var fill = 0; var shown = 0f
        source.stream(start, entries.last().end - start, run.priority) { chunk, n ->
            var used = 0
            while (used < n) {
                val e: PageEntry = entries[i]
                val take = minOf(n - used, buf.size - fill)
                chunk.copyInto(buf, fill, used, used + take); fill += take; used += take; at += take
                if (fill == buf.size) {
                    val page = run.pages[i]
                    try { store.write(storeKey(page), ComicArchive.extract(e, buf)) }
                    catch (c: CancellationException) { throw c } catch (t: Throwable) { throw SinkFailure(t) }
                    currentCoroutineContext().ensureActive()
                    states[page].value = PageState.Ready
                    i++; fill = 0; shown = 0f
                    if (i < entries.size) { buf = ByteArray(entries[i].span.toInt()); run.head = run.pages[i] }
                } else {
                    val f = fill.toFloat() / buf.size
                    if (f - shown > .02f) { shown = f; states[run.pages[i]].value = PageState.Loading(f) }
                }
            }
        }
    }

    private companion object { const val MAX_MERGE = 12L * 1024 * 1024 }
}
