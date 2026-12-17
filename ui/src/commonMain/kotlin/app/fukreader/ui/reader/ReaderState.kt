package app.fukreader.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import app.fukreader.engine.cache.PageLoader
import app.fukreader.ui.motion.Motion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * A page in the air. [front] is the spread whose sheet moves, [under] the one it uncovers.
 * [held] is where the paper is held: x from 1 (lying on the right) to -1 (lying on the left), y 0..1.
 */
class Turn(val front: Int, val under: Int, start: Offset, val grabY: Float) {
    var held by mutableStateOf(start)
    val progress get() = ((1f - held.x) / 2f).coerceIn(0f, 1f)
}

/** Position, page turns and zoom of an open issue. Main thread only. */
class ReaderState(
    private val scope: CoroutineScope, val loader: PageLoader, startPage: Int, private val reduceMotion: Boolean,
    private val onPage: (Int) -> Unit, private val onEnd: () -> Unit,
) {
    val count = loader.count
    val textures = PageTextures(scope, loader)

    var style by mutableStateOf(TurnStyle.CURL)
    var two by mutableStateOf(false)
    var fit by mutableStateOf(Fit.HEIGHT)
    var rtl by mutableStateOf(false)
    var stage by mutableStateOf(Size.Zero)

    /** First page of the spread being read. Changes the moment a turn is decided. */
    var page by mutableIntStateOf(startPage.coerceIn(0, count - 1))
        private set
    private var forward = true

    private val wide by derivedStateOf { textures.aspects.filterValues { it > 1.15f }.keys.toSet() }
    val spreads by derivedStateOf { pairPages(count, two, wide) }
    val index get() = indexOf(page)
    val spread get() = spreads[index]
    fun indexOf(page: Int) = spreads.indexOfFirst { page in it.first..it.last }.coerceAtLeast(0)

    var turn by mutableStateOf<Turn?>(null)
        private set
    private var flight: Job? = null

    var zoom by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set
    private var zooming: Job? = null

    // ---- moving ----

    fun next() = step(1)
    fun previous() = step(-1)

    private fun step(by: Int) {
        val from = index; val to = from + by
        if (to >= spreads.size) return onEnd()
        if (to < 0) return nudge()
        go(spreads[to].first, quick = flight?.isActive == true)
    }

    /** Turns to any page. Far jumps still turn a single sheet. */
    fun go(target: Int, quick: Boolean = false) {
        val from = index; val to = indexOf(target.coerceIn(0, count - 1))
        if (from == to) return
        settle(); resetZoom(animate = false)
        arrive(spreads[to].first, to > from)
        if (style == TurnStyle.VERTICAL) return
        val ahead = to > from
        val t = Turn(minOf(from, to), maxOf(from, to), Offset(if (ahead) 1f else -1f, .86f), .86f)
        turn = t
        flight = scope.launch {
            val clock = Animatable(0f)
            clock.animateTo(1f, tween(if (reduceMotion) 160 else if (quick) 260 else 620, easing = Motion.page)) {
                val x = if (ahead) lerp(1f, -1f, value) else lerp(-1f, 1f, value)
                // The corner rises as it travels, so the paper folds on a diagonal and straightens as it lands.
                val lift = .24f * sin(value * PI.toFloat())
                t.held = Offset(x, .86f - lift)
            }
            land(t)
        }
    }

    private fun arrive(p: Int, ahead: Boolean) { forward = ahead; if (page != p) { page = p; onPage(spreads[indexOf(p)].last) } }

    /** Ends the current turn at once, in whichever direction was already decided. */
    private fun settle() { flight?.cancel(); flight = null; turn = null }

    private fun land(t: Turn) { if (turn === t) turn = null }

    private suspend fun fly(t: Turn, to: Offset, spec: androidx.compose.animation.core.AnimationSpec<Offset>, velocity: Offset = Offset.Zero) {
        Animatable(t.held, Offset.VectorConverter).animateTo(to, spec, velocity) { t.held = value }
    }

    private fun nudge() {
        if (style == TurnStyle.VERTICAL || spreads.size < 2 || reduceMotion) return
        settle()
        val t = Turn(0, 1, Offset(1f, .86f), .86f); turn = t
        flight = scope.launch { fly(t, Offset(.82f, .8f), tween(110)); fly(t, Offset(1f, .86f), spring(.7f, 500f)); land(t) }
    }

    // ---- holding a page ----

    private var base = Offset.Zero
    private var gain = 1f

    /** Takes hold of a page. Returns false when there is nothing to turn that way. */
    fun grab(ahead: Boolean, y: Float): Boolean {
        val flying = turn
        if (flying != null && flight?.isActive == true) { // caught in mid-air
            flight?.cancel(); base = flying.held; gain = 1.4f
            return true
        }
        val from = index; val to = from + if (ahead) 1 else -1
        if (to !in spreads.indices) { if (ahead) onEnd(); return false }
        turn = Turn(minOf(from, to), maxOf(from, to), Offset(if (ahead) 1f else -1f, y), y)
        base = turn!!.held
        gain = if (style == TurnStyle.SLIDE) 2f else if (ahead) 1.3f else 2f
        return true
    }

    /** [dx], [dy]: how far the finger has moved, in page widths and heights, in reading direction. */
    fun hold(dx: Float, dy: Float) {
        val t = turn ?: return
        t.held = Offset((base.x + dx * gain).coerceIn(-1f, 1f), base.y + dy)
    }

    /** Lets go at [velocity] page widths per second. A flick decides; otherwise the nearer side wins. */
    fun release(velocity: Float) {
        val t = turn ?: return
        val x = t.held.x
        val ahead = index == t.front
        val lands = when { velocity < -.7f -> true; velocity > .7f -> false; else -> x < if (ahead) .3f else -.45f }
        val to = if (lands) t.under else t.front
        val was = index
        if (to != was) arrive(spreads[to].first, to > was)
        flight = scope.launch {
            fly(t, Offset(if (lands) -1f else 1f, t.grabY), spring(1f, if (reduceMotion) 900f else 130f, Offset(.004f, .01f)), Offset(velocity.coerceIn(-9f, 9f) * gain, 0f))
            land(t)
        }
    }

    // ---- zoom ----

    fun zoomBy(factor: Float, focus: Offset, move: Offset = Offset.Zero) {
        zooming?.cancel()
        val z = (zoom * factor).coerceIn(.8f, MAX_ZOOM); val c = Offset(stage.width / 2, stage.height / 2); val f = focus - c
        pan = f - (f - pan) * (z / zoom) + move; zoom = z
    }

    fun panBy(delta: Offset) { zooming?.cancel(); pan = limit(pan + delta, zoom) }

    /** Springs back inside the edges after a pinch. */
    fun settleZoom() { if (zoom < 1.02f) resetZoom() else animateView(zoom, limit(pan, zoom)) }

    fun toggleZoom(at: Offset) {
        if (zoom > 1.05f) return resetZoom()
        val z = 2.4f; val c = Offset(stage.width / 2, stage.height / 2)
        animateView(z, limit((at - c) * (1 - z), z))
    }

    fun resetZoom(animate: Boolean = true) {
        if (zoom == 1f && pan == Offset.Zero) return
        if (animate) animateView(1f, Offset.Zero) else { zooming?.cancel(); zoom = 1f; pan = Offset.Zero }
    }

    /** Carries on moving after a fast pan. */
    fun flingPan(velocity: Offset) {
        zooming?.cancel()
        zooming = scope.launch {
            val decay = androidx.compose.animation.core.exponentialDecay<Offset>(frictionMultiplier = 1.6f)
            Animatable(pan, Offset.VectorConverter).animateDecay(velocity, decay) { pan = limit(value, zoom) }
        }
    }

    private fun animateView(z: Float, p: Offset) {
        zooming?.cancel()
        val z0 = zoom; val p0 = pan
        zooming = scope.launch { Animatable(0f).animateTo(1f, spring(.9f, 380f)) { zoom = lerp(z0, z, value); pan = p0 + (p - p0) * value } }
    }

    /** Space kept free around the pages: left and right, top, bottom. */
    var margin by mutableStateOf(StageMargin())
    /** The space pages are decoded for. Follows [stage] and [margin] once they stop changing. */
    var settled by mutableStateOf(Size.Zero)
    val layout get() = StageLayout(stage, margin, two, fit)

    fun limit(p: Offset, z: Float): Offset {
        val b = layout.lay(spread, layout.shift(spread, textures::aspect), textures::aspect).bounds
        val x = ((b.width * z - stage.width) / 2).coerceAtLeast(0f)
        val c = stage.height / 2
        val top = (b.top - c) * z + c; val bottom = (b.bottom - c) * z + c
        // Pages that fit stay put. Taller ones move until their top or bottom edge shows.
        val room = if (z > 1.02f) 0f to stage.height else margin.top to stage.height - margin.bottom
        val y = if (bottom - top <= room.second - room.first + 1) 0f else p.y.coerceIn(room.second - bottom, maxOf(room.first - top, room.second - bottom))
        return Offset(p.x.coerceIn(-x, x), y)
    }

    val overflows: Boolean get() = layout.lay(spread, 0f, textures::aspect).bounds.height * zoom > stage.height - margin.top - margin.bottom + 1

    // ---- what to load and decode ----

    /** Tells the loader and decoder what is needed now. */
    fun track() {
        val s = spreads; val i = index
        loader.focus(spread.first, spread.pages.size, forward)
        if (settled.width <= 0 || style == TurnStyle.VERTICAL) return
        val order = if (forward) listOf(0, 1, 2, -1) else listOf(0, -1, -2, 1)
        val near = order.mapNotNull { s.getOrNull(i + it) } + listOfNotNull(turn?.front, turn?.under).map { s[it] }
        val w = settled.width; val h = settled.height
        textures.keep(near.flatMap { it.pages }.distinct()) { a ->
            val width = if (two && a <= 1.15f) w / 2 else w
            Size(width, if (fit == Fit.WIDTH) Float.MAX_VALUE else h)
        }
    }

    /** Used by the vertical strip, where scrolling moves the page. */
    fun scrolledTo(p: Int) { if (p != page) arrive(p, p > page) }

    fun showPage(p: Int) { if (p != page) { settle(); arrive(spreads[indexOf(p)].first, p > page) } }

    private companion object { const val MAX_ZOOM = 6f }
}

