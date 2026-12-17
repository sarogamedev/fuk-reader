package app.fukreader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp

enum class TurnStyle(val label: String) { CURL("Paper curl"), SLIDE("Depth slide"), VERTICAL("Vertical scroll") }
enum class Fit(val label: String) { HEIGHT("Fit height"), WIDTH("Fit width") }

enum class Seat { BOTH, START, END, WIDE }

/** What is on the stage at once, in reading order. */
data class Spread(val first: Int, val second: Int?, val seat: Seat) {
    val pages get() = if (second == null) listOf(first) else listOf(first, second)
    val last get() = second ?: first
}

/** Pairs pages like a printed book: the cover alone on the right, double-page art across both sides. */
fun pairPages(count: Int, two: Boolean, wide: Set<Int>): List<Spread> {
    if (!two) return List(count) { Spread(it, null, Seat.WIDE) }
    val out = ArrayList<Spread>()
    var i = 0
    while (i < count) {
        when {
            i in wide -> out += Spread(i, null, Seat.WIDE)
            i == 0 -> out += Spread(0, null, Seat.END)
            i + 1 < count && i + 1 !in wide -> { out += Spread(i, i + 1, Seat.BOTH); i++ }
            else -> out += Spread(i, null, Seat.START)
        }
        i++
    }
    return out
}

/** Where a spread's pages lie, before zooming, in left-to-right coordinates. */
class Laid(val a: Rect?, val b: Rect?, val spineX: Float) {
    val bounds: Rect get() = when { a == null -> b!!; b == null -> a; else -> Rect(a.left, minOf(a.top, b.top), b.right, maxOf(a.bottom, b.bottom)) }
}

data class StageMargin(val side: Float = 0f, val top: Float = 0f, val bottom: Float = 0f)

class StageLayout(val stage: Size, val margin: StageMargin, val two: Boolean, val fit: Fit) {
    private val w = (stage.width - 2 * margin.side).coerceAtLeast(1f)
    private val h = (stage.height - margin.top - margin.bottom).coerceAtLeast(1f)

    /** A lone cover sits in the middle, not on the right half; this is how far the book slides over to allow it. */
    fun shift(s: Spread, aspect: (Int) -> Float): Float {
        if (!two) return 0f
        val half = height(aspect(s.first) * 2) * aspect(s.first) / 2
        return when (s.seat) { Seat.END -> -half; Seat.START -> half; else -> 0f }
    }

    private fun height(totalAspect: Float) = if (fit == Fit.WIDTH) w / totalAspect else minOf(h, w / totalAspect)

    fun lay(s: Spread, shift: Float, aspect: (Int) -> Float): Laid {
        val cx = stage.width / 2 + shift
        val r = aspect(s.first)
        fun rect(left: Float, width: Float, height: Float): Rect {
            val top = if (height <= h + 1) margin.top + (h - height) / 2 else margin.top
            return Rect(kotlin.math.round(left), kotlin.math.round(top), kotlin.math.round(left + width), kotlin.math.round(top + height))
        }
        return when (s.seat) {
            Seat.BOTH -> { val r2 = aspect(s.second!!); val ph = height(r + r2); Laid(rect(cx - r * ph, r * ph, ph), rect(cx, r2 * ph, ph), cx) }
            Seat.WIDE -> { val ph = height(r); Laid(rect(cx - r * ph / 2, r * ph, ph), null, if (two) cx else kotlin.math.round(cx - r * ph / 2)) }
            Seat.START -> { val ph = height(r * 2); Laid(rect(cx - r * ph, r * ph, ph), null, cx) }
            Seat.END -> { val ph = height(r * 2); Laid(null, rect(cx, r * ph, ph), cx) }
        }
    }

    /** The paper that moves between two spreads, and the shared book position at [progress] 0..1. */
    fun sheet(front: Laid, under: Laid): Rect {
        if (!two) return front.a!!
        val x = front.spineX
        fun right(l: Laid) = listOfNotNull(l.a, l.b).filter { it.right > x + 1 }.maxByOrNull { it.right }?.let { Rect(x, it.top, it.right, it.bottom) }
        fun left(l: Laid) = listOfNotNull(l.a, l.b).filter { it.left < x - 1 }.minByOrNull { it.left }?.let { Rect(x, it.top, 2 * x - it.left, it.bottom) }
        return right(front) ?: left(under) ?: front.bounds
    }

    fun shiftAt(front: Spread, under: Spread, progress: Float, aspect: (Int) -> Float) =
        lerp(shift(front, aspect), shift(under, aspect), progress.coerceIn(0f, 1f))
}

/** Zoom around the middle of the stage, then move by [pan]. */
fun Rect.zoomed(stage: Size, zoom: Float, pan: Offset): Rect {
    if (zoom == 1f && pan == Offset.Zero) return this
    val c = Offset(stage.width / 2, stage.height / 2)
    return Rect((topLeft - c) * zoom + c + pan, size * zoom)
}

fun Rect.mirrored(width: Float) = Rect(width - right, top, width - left, bottom)
