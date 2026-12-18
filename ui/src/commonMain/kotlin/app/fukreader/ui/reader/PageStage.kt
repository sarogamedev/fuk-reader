package app.fukreader.ui.reader

import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import app.fukreader.engine.cache.PageState
import app.fukreader.ui.design.Ink
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

private class Detail(val page: Int, val region: Rect, val texture: Texture)

/** The pages themselves: draws the book and turns touches, clicks and trackpad swipes into page turns. */
@Composable
fun PageStage(state: ReaderState, settledMargin: StageMargin, onTapCentre: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val program = remember { if (curlSupported) CurlProgram() else null }
    val warmed = remember { HashSet<Texture>() }
    val arrivals = remember { mutableStateMapOf<Int, Animatable<Float, *>>() }
    var details by remember { mutableStateOf<List<Detail>>(emptyList()) }
    val tapCentre by rememberUpdatedState(onTapCentre)

    LaunchedEffect(state, settledMargin) {
        snapshotFlow { state.stage }.collectLatest {
            if (state.settled != Size.Zero) delay(160) // don't decode for every step of a window resize
            state.settled = Size(it.width - 2 * settledMargin.side, it.height - settledMargin.top - settledMargin.bottom)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { listOf(state.page, state.two, state.fit, state.settled, state.style, state.spreads, state.turns.toList()) }.collect { state.track() }
    }
    // A page that arrives while it is being looked at fades in over its halftone tile.
    LaunchedEffect(state) {
        snapshotFlow { state.spread.pages.associateWith { it in state.textures.ready } }.distinctUntilChanged().collect { now ->
            for ((p, there) in now) {
                if (!there) arrivals[p] = Animatable(0f)
                else arrivals[p]?.let { a -> if (a.value == 0f) scope.launch { (a as Animatable<Float, androidx.compose.animation.core.AnimationVector1D>).animateTo(1f, androidx.compose.animation.core.tween(260)); arrivals.remove(p) } }
            }
        }
    }
    // Zoomed in and holding still: fetch the visible part in full detail.
    LaunchedEffect(state) {
        snapshotFlow { Triple(state.zoom, state.pan, state.page) to (state.stage to state.turning) }.collectLatest { (view, rest) ->
            if (details.any { it.page !in state.spread.pages }) details = emptyList()
            if (view.first < 1.12f && state.fit != Fit.WIDTH) { details = emptyList(); return@collectLatest }
            delay(140)
            if (rest.second) return@collectLatest
            val screen = Rect(Offset.Zero, state.stage)
            details = state.placedRects().mapNotNull { (p, r) ->
                val t = state.textures.ready[p] ?: return@mapNotNull null
                if (r.width <= t.width * 1.12f) return@mapNotNull null
                val v = r.intersect(screen.inflate(60f)); if (v.width <= 0 || v.height <= 0) return@mapNotNull null
                val region = Rect((v.left - r.left) / r.width, (v.top - r.top) / r.height, (v.right - r.left) / r.width, (v.bottom - r.top) / r.height)
                runCatching { Detail(p, region, state.textures.detail(p, region, v.size)) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else null }
            }
        }
    }

    Box(
        modifier.fillMaxSize().onSizeChanged { state.stage = it.toSize() }
            .pointerInput(state) { gestures(state) { tapCentre() } }
            .pointerInput(state) { trackpad(state, scope) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (size.minDimension <= 0) return@Canvas
            warm(state, warmed, program)
            val still = !state.turning
            if (still) drawStill(state, program, details) else drawTurns(state, program)
            // Halftone tiles fading away as pages arrive.
            if (still) for ((p, r) in state.placedRects()) arrivals[p]?.let { if (p in state.textures.ready) drawTexture(PageTextures.blank(p), r, 1f - it.value as Float) }
        }
        val waiting by remember(state) { derivedStateOf { !state.turning && state.spread.pages.any { it !in state.textures.ready } } }
        if (waiting) LoadingDots(state)
    }
}

/** On-screen rectangles of the pages being read, at the current zoom. */
fun ReaderState.placedRects(): List<Pair<Int, Rect>> {
    if (stage.minDimension <= 0) return emptyList()
    val s = spread; val l = layout.lay(s, layout.shift(s, textures::aspect), textures::aspect)
    return place(s, l)
}

private fun ReaderState.place(s: Spread, l: Laid): List<Pair<Int, Rect>> {
    fun Rect.out() = (if (rtl) mirrored(stage.width) else this).zoomed(stage, zoom, pan)
    val first = l.a ?: l.b!!
    return listOfNotNull(s.first to first.out(), s.second?.let { it to l.b!!.out() })
}

private fun ReaderState.scene(s: Spread, l: Laid): Scene {
    val placed = place(s, l).map { (p, r) -> Placed(textures.ready[p] ?: PageTextures.blank(p), r) }
    return Scene(placed[0], placed.getOrNull(1))
}

private val EMPTY = Scene(null, null)

private fun DrawScope.drawStill(state: ReaderState, program: CurlProgram?, details: List<Detail>) {
    val s = state.spread; val l = state.layout.lay(s, state.layout.shift(s, state.textures::aspect), state.textures::aspect)
    val scene = state.scene(s, l)
    if (state.two && program != null && state.style == TurnStyle.CURL && s.seat != Seat.WIDE) {
        val sheet = state.layout.sheet(l, l).zoomed(state.stage, state.zoom, state.pan)
        val rest = CurlPose(Offset(sheet.right + sheet.width * 4, sheet.top), Offset(1f, 0f), 0f)
        program.draw(this, CurlFrame(scene, EMPTY, sheet, rest, twoSided = true, mirrored = state.rtl, spine = true))
    } else listOfNotNull(scene.a, scene.b).forEach { drawTexture(it.texture, it.rect) }
    if (details.isNotEmpty()) state.placedRects().forEach { (p, r) ->
        details.firstOrNull { it.page == p }?.let { d ->
            drawTexture(d.texture, Rect(r.left + d.region.left * r.width, r.top + d.region.top * r.height, r.left + d.region.right * r.width, r.top + d.region.bottom * r.height))
        }
    }
}

private fun DrawScope.drawTurns(state: ReaderState, program: CurlProgram?) {
    val s = state.spreads; val turns = state.turns
    if (turns.any { it.front !in s.indices || it.under !in s.indices }) return
    if (program == null || state.style != TurnStyle.CURL) return drawSlides(state)
    val lay = state.layout; val aspect = state.textures::aspect
    // The book slides over as its cover opens; every sheet in the air moves along.
    var shift = lay.shift(s[turns[0].front], aspect)
    for (t in turns) shift += (lay.shift(s[t.under], aspect) - lay.shift(s[t.front], aspect)) * t.progress
    var spine = 0f
    fun draw(i: Int) {
        val t = turns[i]; val a = lay.lay(s[t.front], shift, aspect); val b = lay.lay(s[t.under], shift, aspect)
        val sheet = lay.sheet(a, b); spine = sheet.left
        val grab = Offset(sheet.right, sheet.top + sheet.height * t.grabY)
        val held = Offset(sheet.left + sheet.width * t.held.x, sheet.top + sheet.height * t.held.y)
        program.draw(this, CurlFrame(state.scene(s[t.front], a), state.scene(s[t.under], b), sheet, curlPose(sheet, grab, held), state.two, state.rtl, state.two, left = i == 0, right = i == turns.lastIndex))
    }
    if (turns.size == 1) return draw(0)
    // On the right the first page lies on top; once turned, the last one does.
    if (!state.two) return turns.indices.reversed().forEach(::draw)
    val b = lay.lay(s[turns[0].front], shift, aspect); spine = b.spineX
    val x = if (state.rtl) size.width - spine else spine
    val (left, right) = (Rect(0f, 0f, x, size.height) to Rect(x, 0f, size.width, size.height)).let { if (state.rtl) it.second to it.first else it }
    clipRect(left.left, left.top, left.right, left.bottom) { turns.indices.forEach(::draw) }
    clipRect(right.left, right.top, right.right, right.bottom) { turns.indices.reversed().forEach(::draw) }
}

/** Depth slide: pages glide off in turn while the last one rises from the dark behind them. */
private fun DrawScope.drawSlides(state: ReaderState) {
    val s = state.spreads; val turns = state.turns
    for (i in turns.indices.reversed()) drawSlide(state, turns[i], s[turns[i].front], s[turns[i].under], i == turns.lastIndex)
}

private fun DrawScope.drawSlide(state: ReaderState, t: Turn, front: Spread, under: Spread, deepest: Boolean) {
    val lay = state.layout; val aspect = state.textures::aspect; val p = t.progress
    val a = state.scene(front, lay.lay(front, lay.shift(front, aspect), aspect)); val b = state.scene(under, lay.lay(under, lay.shift(under, aspect), aspect))
    val c = Offset(size.width / 2, size.height / 2)
    val k = lerp(.9f, 1f, p); val drift = (if (state.rtl) -1 else 1) * size.width * .12f * (1 - p)
    if (deepest) {
        for (q in listOfNotNull(b.a, b.b)) drawTexture(q.texture, Rect((q.rect.topLeft - c) * k + c + Offset(drift, 0f), q.rect.size * k))
        drawRect(Color.Black.copy(alpha = .62f * (1 - p)))
    }
    val dx = (if (state.rtl) 1 else -1) * p * size.width
    val pages = listOfNotNull(a.a, a.b)
    val edge = pages.maxOf { it.rect.right } + dx; val left = pages.minOf { it.rect.left } + dx
    val top = pages.minOf { it.rect.top }; val bottom = pages.maxOf { it.rect.bottom }
    for (i in 1..14) { // soft shadow cast back onto the next page
        val w = i * size.width * .006f
        if (state.rtl) clipRect(left - w, top, left, bottom) { drawRect(Color.Black.copy(alpha = .035f)) } else clipRect(edge, top, edge + w, bottom) { drawRect(Color.Black.copy(alpha = .035f)) }
    }
    for (q in pages) drawTexture(q.texture, q.rect.translate(dx, 0f))
}

/**
 * Draws a speck of each new texture, so it is already on the GPU when its page turns. One per frame, and hidden under the page.
 * The first one goes through the curl shader too: compiling that takes a moment, which the first turn should not have to wait for.
 */
private fun DrawScope.warm(state: ReaderState, warmed: HashSet<Texture>, program: CurlProgram?) {
    val all = state.textures.ready.values
    if (warmed.size > 24) warmed.retainAll(all.toSet())
    val t = all.firstOrNull { it !in warmed } ?: return
    val c = Offset(size.width / 2, size.height / 2); val first = warmed.isEmpty(); warmed += t
    drawTexture(t, Rect(c, Size(1f, 1f)), .01f)
    if (first && program != null) {
        val r = Rect(Offset.Zero, size); val scene = Scene(Placed(t, r), null)
        clipRect(c.x, c.y, c.x + 1, c.y + 1) { for (under in listOf(scene, EMPTY)) program.draw(this, CurlFrame(scene, under, r, curlPose(r, Offset(r.right, r.bottom * .8f), Offset(r.width * .2f, r.bottom * .6f)), state.two, false, state.two)) }
    }
}

/** A halftone meter over pages that are still loading: dots swell from the bottom as bytes arrive. */
@Composable
private fun LoadingDots(state: ReaderState) {
    for (p in state.spread.pages) {
        if (p in state.textures.ready) continue
        val load by remember(p) { state.loader.state(p) }.let { f -> androidx.compose.runtime.produceState<PageState>(f.value, f) { f.collect { value = it } } }
        val fraction = when (val l = load) { is PageState.Loading -> l.fraction; PageState.Ready -> 1f; else -> 0f }
        val shown by androidx.compose.animation.core.animateFloatAsState(fraction, androidx.compose.animation.core.spring(1f, 120f))
        Canvas(Modifier.fillMaxSize()) {
            val r = state.placedRects().firstOrNull { it.first == p }?.second ?: return@Canvas
            val cols = 16; val step = r.width / cols; val rows = (r.height / step).toInt()
            for (row in 0 until rows) {
                val level = 1f - (row + .5f) / rows
                val k = ((shown * 1.25f - level) / .25f).coerceIn(0f, 1f); if (k <= 0f) continue
                for (col in 0 until cols) drawCircle(Ink.Background, step * .46f * k, Offset(r.left + (col + .5f) * step, r.top + (row + .5f) * step))
            }
        }
    }
}

// ---- input ----

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.gestures(state: ReaderState, tapCentre: () -> Unit) {
    var lastTap = 0L; var lastAt = Offset.Zero; var pending: Job? = null
    kotlinx.coroutines.coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val sheet = state.placedRects().lastOrNull()?.second ?: return@awaitEachGesture
            val sign = if (state.rtl) -1f else 1f
            val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var mode = 0 // 0 undecided, 1 turning, 2 panning, 3 pinching
            var origin = down.position
            while (true) {
                val e = awaitPointerEvent()
                val pressed = e.changes.filter { it.pressed }
                if (pressed.size >= 2) {
                    if (mode == 1) state.release(0f)
                    mode = 3
                    state.zoomBy(e.calculateZoom(), e.calculateCentroid(useCurrent = false), e.calculatePan()); e.changes.forEach { it.consume() }
                    continue
                }
                val c = e.changes.firstOrNull { it.id == down.id } ?: e.changes.first()
                if (pressed.isEmpty()) {
                    val v = velocity.calculateVelocity()
                    when (mode) {
                        1 -> state.release(sign * v.x / sheet.width)
                        2 -> state.flingPan(Offset(if (state.zoom > 1.02f) v.x else 0f, v.y))
                        3 -> state.settleZoom()
                        0 -> {
                            val x = down.position.x / size.width; val now = c.uptimeMillis
                            val edge = state.zoom < 1.05f && (x < .2f || x > .8f)
                            if (now - lastTap < 280 && (down.position - lastAt).getDistance() < 40.dp.toPx() && !edge) {
                                pending?.cancel(); lastTap = 0; state.toggleZoom(down.position)
                            } else if (edge) { if ((x > .5f) != state.rtl) state.next() else state.previous() }
                            else { lastTap = now; lastAt = down.position; pending = launch { delay(280); tapCentre() } }
                        }
                    }
                    break
                }
                if (mode == 3) { // one finger left after a pinch: keep panning
                    if (c.positionChanged()) { state.panBy(c.position - c.previousPosition); c.consume() }
                    continue
                }
                velocity.addPosition(c.uptimeMillis, c.position)
                val d = c.position - origin
                if (mode == 0 && d.getDistance() > viewConfiguration.touchSlop) {
                    val sideways = abs(d.x) > abs(d.y) * .9f
                    mode = when {
                        state.zoom > 1.05f -> 2
                        sideways || state.turning -> if (state.grab(ahead = sign * d.x < 0, y = ((down.position.y - sheet.top) / sheet.height).coerceIn(.04f, .96f))) 1 else 4
                        state.overflows -> 2
                        else -> 4
                    }
                    origin = c.position
                }
                if (mode == 1) { val m = c.position - origin; state.hold(sign * m.x / sheet.width, m.y / sheet.height); c.consume() }
                if (mode == 2) { state.panBy(c.position - c.previousPosition); c.consume() }
            }
        }
    }
}

/** Two-finger swipes hold the page like a finger would; ⌘ or ctrl with scroll zooms. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.trackpad(state: ReaderState, scope: kotlinx.coroutines.CoroutineScope) {
    var travel = 0f; var speed = 0f; var holding = false; var locked = false; var idle: Job? = null; var last = 0L
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Main)
            if (e.type != PointerEventType.Scroll) continue
            val c = e.changes.first(); val d = c.scrollDelta
            c.consume()
            if (e.keyboardModifiers.isMetaPressed || e.keyboardModifiers.isCtrlPressed) { state.zoomBy(1f - d.y * .04f, c.position); state.settleZoomSoon(scope); continue }
            if (state.zoom > 1.05f || (abs(d.y) > abs(d.x) && state.overflows)) { state.panBy(Offset(-d.x * 14f, -d.y * 14f)); continue }
            if (abs(d.y) > abs(d.x) && !holding) continue
            val gap = c.uptimeMillis - last; last = c.uptimeMillis
            if (gap > 130) locked = false
            if (locked) continue // the tail of a swipe that has already turned its page
            val dx = -d.x * .055f * if (state.rtl) -1 else 1
            if (!holding) { if (abs(dx) < .004f) continue; if (!state.grab(dx < 0, .8f)) { locked = true; continue }; holding = true; travel = 0f }
            travel += dx; speed = speed * .6f + dx * .4f * (1000f / gap.coerceIn(6, 40))
            state.hold(travel, -.18f * minOf(1f, abs(travel) * 1.5f))
            idle?.cancel()
            if (abs(travel) > .62f) { holding = false; locked = true; state.release(if (travel < 0) -2f else 2f); speed = 0f }
            else idle = scope.launch { delay(90); if (holding) { holding = false; state.release(speed * .5f); speed = 0f } }
        }
    }
}

private var settling: Job? = null
private fun ReaderState.settleZoomSoon(scope: kotlinx.coroutines.CoroutineScope) { settling?.cancel(); settling = scope.launch { delay(160); settleZoom() } }
