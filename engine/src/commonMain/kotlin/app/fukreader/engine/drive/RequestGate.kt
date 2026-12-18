package app.fukreader.engine.drive

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex

/**
 * Lower ordinal goes first. OPEN is for finding the pages of an issue somebody just tapped; PEEK for the same a little at a
 * time, for a cover somebody is looking at, and INDEX for the rest of the library. Those are a kilobyte each and spend their
 * time waiting: Google takes one to two seconds to answer any request, and no longer for twenty at once. So they run side by
 * side in numbers and don't count as traffic.
 */
enum class Priority { OPEN, VISIBLE, NEXT, THUMBNAIL, COVER, PEEK, INDEX, BACKGROUND }

/**
 * At most [limit] requests at once, most urgent first. The last slot is kept for pages
 * on screen, and nothing else starts while one is loading: it gets the whole connection.
 * Covers spend most of their time waiting for Google to answer, so several wait side by side;
 * [pressed] tells those already under way to stop and continue later.
 */
class RequestGate(private val limit: Int = 11) {
    private class Waiter(val priority: Priority, val order: Long, val cont: CancellableContinuation<Unit>)

    private val lock = Mutex()
    private val waiting = ArrayList<Waiter>()
    private var running = 0
    @Volatile private var visible = 0
    /** A page on screen is loading, so everything that can wait should. */
    val pressed get() = visible > 0
    private var pages = 0 // on screen or next
    private var peeks = 0
    private var slow = 0 // covers and background work in flight
    private var order = 0L

    suspend fun <T> run(priority: Priority, block: suspend () -> T): T {
        acquire(priority)
        try { return block() } finally { release(priority) }
    }

    /** Everything that can wait does, for as long as [block] runs. */
    suspend fun <T> urgently(block: suspend () -> T): T { spin { visible++ }; try { return block() } finally { spin { visible-- }; dispatch() } }

    private fun admits(p: Priority) = when (p) {
        Priority.OPEN -> true
        Priority.PEEK -> peeks < 2 * PEEKS
        Priority.INDEX -> peeks < PEEKS
        // Pages are large: more than a few at once only slow each other down.
        Priority.VISIBLE -> running < limit && pages < PAGES
        Priority.NEXT -> visible == 0 && running < limit - 1 && pages < PAGES - 1
        Priority.BACKGROUND -> visible == 0 && running < limit - 1 && slow < 2
        else -> visible == 0 && running < limit - 1 && slow < COVERS
    }

    private companion object { const val COVERS = 8; const val PAGES = 4; const val PEEKS = 24 }

    private suspend fun acquire(p: Priority) {
        if (spin { (waiting.none { it.priority <= p } && admits(p)).also { if (it) take(p) } }) return
        suspendCancellableCoroutine { cont ->
            val waiter = spin { Waiter(p, order++, cont).also { waiting += it } }
            cont.invokeOnCancellation { spin { waiting -= waiter } }
            dispatch()
        }
    }

    private fun release(p: Priority) { spin { count(p, -1) }; dispatch() }

    private fun take(p: Priority) = count(p, 1)

    private fun count(p: Priority, by: Int) {
        if (p == Priority.OPEN) return
        if (p == Priority.PEEK || p == Priority.INDEX) { peeks += by; return }
        running += by
        if (p == Priority.VISIBLE) visible += by
        if (p >= Priority.THUMBNAIL) slow += by else pages += by
    }

    private fun dispatch() {
        while (true) {
            val next = spin {
                waiting.sortedWith(compareBy({ it.priority }, { it.order })).firstOrNull { admits(it.priority) }
                    ?.also { waiting -= it; take(it.priority) }
            } ?: return
            // Cancelled between being picked and resumed: hand the slot back.
            next.cont.resume(Unit) { _, _, _ -> release(next.priority) }
        }
    }

    private inline fun <T> spin(block: () -> T): T {
        while (!lock.tryLock()) { /* critical sections are a few list operations */ }
        try { return block() } finally { lock.unlock() }
    }
}
