package app.fukreader.engine.drive

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex

/** Lower ordinal goes first. */
enum class Priority { VISIBLE, NEXT, THUMBNAIL, COVER, BACKGROUND }

/**
 * At most [limit] requests at once, most urgent first. The last slot is kept for pages
 * on screen, and nothing else starts while one is loading: it gets the whole connection.
 */
class RequestGate(private val limit: Int = 4) {
    private class Waiter(val priority: Priority, val order: Long, val cont: CancellableContinuation<Unit>)

    private val lock = Mutex()
    private val waiting = ArrayList<Waiter>()
    private var running = 0
    private var visible = 0
    private var slow = 0 // covers and background work in flight
    private var order = 0L

    suspend fun <T> run(priority: Priority, block: suspend () -> T): T {
        acquire(priority)
        try { return block() } finally { release(priority) }
    }

    private fun admits(p: Priority) = when (p) {
        Priority.VISIBLE -> running < limit
        Priority.NEXT -> visible == 0 && running < limit - 1
        else -> visible == 0 && running < limit - 1 && slow < 2
    }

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
        running += by
        if (p == Priority.VISIBLE) visible += by
        if (p >= Priority.THUMBNAIL) slow += by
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
