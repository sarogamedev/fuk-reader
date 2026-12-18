package app.fukreader.ui.reader

import kotlin.math.exp
import androidx.compose.runtime.mutableStateListOf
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
    internal var flight: Job? = null
    internal var landed = false
}

/**
 * Calls [step] every frame with the seconds since the last one, until it returns false. A late frame counts as a short one:
 * when the phone is busy a page slows down for a moment instead of jumping ahead.
 */
private suspend fun frames(step: (Float) -> Boolean) {
    var last = -1L; var on = true
    while (on) androidx.compose.runtime.withFrameNanos { now -> on = step(if (last < 0) 0f else ((now - last) / 1e9f).coerceIn(0f, LONGEST_STEP)); last = now }
}
private const val LONGEST_STEP = .026f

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

    /** Pages in the air, in book order. Quick readers have several up at once, so a new turn never has to cut the last one short. */
    val turns = mutableStateListOf<Turn>()
    val turning get() = turns.isNotEmpty()

    var zoom by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set
    private var zooming: Job? = null

    // ---- moving ----

    fun next() = step(1)
    fun previous() = step(-1)

    private fun step(by: Int) {
        val to = index + by
        if (to >= spreads.size) return onEnd()
        if (to < 0) return nudge()
        go(spreads[to].first)
    }

    /** Turns to any page. Far jumps still turn a single sheet. */
    fun go(target: Int, quick: Boolean = false) {
        val from = index; val to = indexOf(target.coerceIn(0, count - 1))
        if (from == to) return
        resetZoom(animate = false)
        val ahead = to > from; val page = spreads[to].first
        if (style == TurnStyle.VERTICAL) { settle(); return arrive(page, ahead) }
        val hurried = turning
        val t = sheet(minOf(from, to), maxOf(from, to), Offset(if (ahead) 1f else -1f, REST_Y))
        arrive(page, ahead)
        if (abs(t.held.x) < 1f) glide(t, ahead) else flip(t, ahead, if (reduceMotion) 160 else if (quick) 380 else if (hurried) 480 else 620)
    }

    private fun arrive(p: Int, ahead: Boolean) { forward = ahead; if (page != p) { page = p; onPage(spreads[indexOf(p)].last) } }

    /** The sheet between two spreads: the one already in the air, or a new one. */
    private fun sheet(front: Int, under: Int, start: Offset): Turn {
        turns.firstOrNull { it.front == front && it.under == under }?.let { it.flight?.cancel(); it.landed = false; return it }
        val follows = turning && turns.last().under == front; val precedes = turning && turns.first().front == under
        if (!follows && !precedes) settle()
        while (turns.size >= MOST_IN_AIR) (if (follows) turns.first() else turns.last()).let { it.flight?.cancel(); turns -= it }
        return Turn(front, under, start, start.y).also { if (precedes) turns.add(0, it) else turns += it }
    }

    /** Ends every turn at once. Only for jumps to somewhere unrelated. */
    private fun settle() { turns.forEach { it.flight?.cancel() }; turns.clear(); holding = null }

    /** Takes pages that lie flat out of the air, outermost first, so none disappears from under another. */
    private fun land(t: Turn) {
        t.landed = true
        while (turning && turns.first().let { it.landed && it.held.x < 0 }) turns.removeAt(0)
        while (turning && turns.last().let { it.landed && it.held.x >= 0 }) turns.removeAt(turns.lastIndex)
    }

    /** A page turned by itself. The corner rises as it travels, so the paper folds on a diagonal and straightens as it lands. */
    private fun flip(t: Turn, ahead: Boolean, ms: Int) {
        t.flight = scope.launch {
            var at = 0f
            frames { dt ->
                at = (at + dt * 1000 / ms).coerceAtMost(1f); val v = Motion.page.transform(at)
                t.held = Offset(if (ahead) lerp(1f, -1f, v) else lerp(-1f, 1f, v), REST_Y - .24f * sin(v * PI.toFloat()))
                at < 1f
            }
            land(t)
        }
    }

    /** Lets a page fall from where it is. Speed carries over, within what paper could do, so even a hard flick can be seen. */
    private fun glide(t: Turn, ahead: Boolean, speed: Float = 0f) {
        val to = Offset(if (ahead) -1f else 1f, t.grabY)
        t.flight = scope.launch { fall(t, to, speed); land(t) }
    }

    private suspend fun fall(t: Turn, to: Offset, speed: Float = 0f) {
        val w = if (reduceMotion) 30f else 11.4f
        var d = t.held - to
        // Never fast enough to overshoot: the page arrives flat.
        val most = minOf(6f, w * abs(d.x) * .9f); var v = Offset(speed.coerceIn(-most, most), 0f)
        frames { dt ->
            val c = v + d * w; val e = exp(-w * dt)
            d = (d + c * dt) * e; v = (v - c * (w * dt)) * e
            val on = abs(d.x) > .003f || abs(d.y) > .01f
            t.held = if (on) to + d else to
            on
        }
    }

    /** The first page lifts a little and falls back: there is nothing before it. */
    private fun nudge() {
        if (style == TurnStyle.VERTICAL || spreads.size < 2 || reduceMotion || turning) return
        val t = sheet(0, 1, Offset(1f, REST_Y))
        t.flight = scope.launch {
            var at = 0f
            frames { dt -> at = (at + dt / .13f).coerceAtMost(1f); val k = sin(at * PI.toFloat() / 2); t.held = Offset(1f - .18f * k, REST_Y - .06f * k); at < 1f }
            fall(t, Offset(1f, REST_Y)); land(t)
        }
    }

    // ---- holding a page ----

    private var holding: Turn? = null
    private var base = Offset.Zero
    private var gain = 1f
    /** Let go left of this and the page goes over. */
    private var tipping = 0f

    /** Takes hold of a page. Returns false when there is nothing to turn that way. */
    fun grab(ahead: Boolean, y: Float): Boolean {
        val front = if (ahead) index else index - 1
        if (front < 0 || front + 1 > spreads.lastIndex) { if (ahead) onEnd(); return false }
        val caught = turns.any { it.front == front && it.under == front + 1 } // in mid-air
        val t = sheet(front, front + 1, Offset(if (ahead) 1f else -1f, y))
        holding = t; base = t.held
        gain = if (caught) 1.4f else if (style == TurnStyle.SLIDE || !ahead) 2f else 1.3f
        tipping = if (caught) 0f else if (ahead) .3f else -.45f
        return true
    }

    /** [dx], [dy]: how far the finger has moved, in page widths and heights, in reading direction. */
    fun hold(dx: Float, dy: Float) {
        val t = holding ?: return
        t.held = Offset((base.x + dx * gain).coerceIn(-1f, 1f), base.y + dy)
    }

    /** Lets go at [velocity] page widths per second. A flick decides; otherwise the nearer side wins. */
    fun release(velocity: Float) {
        val t = holding ?: return
        holding = null
        val lands = when { velocity < -.7f -> true; velocity > .7f -> false; else -> t.held.x < tipping }
        val to = if (lands) t.under else t.front; val was = index
        if (to != was) arrive(spreads[to].first, to > was)
        glide(t, lands, velocity * gain)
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

    /** Space kept free around the pages: left and right, top, bottom. Asked for while drawing, so bars can slide without a new layout. */
    var marginNow by mutableStateOf({ StageMargin() })
    val margin get() = marginNow()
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
        val order = if (forward) listOf(0, 1, 2, 3, -1) else listOf(0, -1, -2, -3, 1)
        val near = order.mapNotNull { s.getOrNull(i + it) } + turns.flatMap { listOf(it.front, it.under) }.mapNotNull { s.getOrNull(it) }
        val w = settled.width; val h = settled.height
        textures.keep(near.flatMap { it.pages }.distinct()) { a ->
            val width = if (two && a <= 1.15f) w / 2 else w
            Size(width, if (fit == Fit.WIDTH) Float.MAX_VALUE else h)
        }
    }

    /** Used by the vertical strip, where scrolling moves the page. */
    fun scrolledTo(p: Int) { if (p != page) arrive(p, p > page) }

    fun showPage(p: Int) { if (p != page) { settle(); arrive(spreads[indexOf(p)].first, p > page) } }

    private companion object { const val MAX_ZOOM = 6f; const val MOST_IN_AIR = 4; const val REST_Y = .86f }
}

