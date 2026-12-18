package app.fukreader.ui.app

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.fukreader.engine.library.Issue
import app.fukreader.ui.library.CoverImages
import app.fukreader.ui.library.drawCropped
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import kotlin.time.TimeSource

/** The screen change a screen is part of, so it can wait for it to finish. */
val LocalArrival = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }
val LocalHeroes = staticCompositionLocalOf<Heroes?> { null }

/**
 * Covers that fly from one screen to the next. Compose has shared elements for this, but they measure every
 * row of every list twice, all the time. Here a cover only remembers where it is, and is asked once, when a screen changes.
 */
@Stable
class Heroes {
    internal class Flight(val from: Rect, val fromCorner: Dp, val soft: Boolean, val to: HeroNode) {
        val t = Animatable(0f)
        var last = from
        fun rect(): Rect { to.bounds()?.let { last = lerp(from, it, t.value) }; return last }
    }
    private class Departure(val rect: Rect, val node: HeroNode)

    internal val nodes = HashMap<String, ArrayList<HeroNode>>()
    internal val flights = mutableStateMapOf<String, Flight>()
    private val left = HashMap<String, Departure>(); private var since = TimeSource.Monotonic.markNow()

    fun flying(key: String) = key in flights

    /** Call right before the screen changes. */
    fun depart() {
        left.clear(); since = TimeSource.Monotonic.markNow()
        for ((key, all) in nodes) { val n = all.lastOrNull() ?: continue; (flights[key]?.rect() ?: n.bounds())?.let { left[key] = Departure(it, n) } }
        flights.clear()
    }

    internal fun placed(node: HeroNode) {
        val d = left[node.key] ?: return
        if (d.node === node) return
        left.remove(node.key)
        if (since.elapsedNow().inWholeMilliseconds < 600) flights[node.key] = Flight(d.rect, d.node.corner, d.node.soft, node)
    }
}

/** Marks a cover that flies to the same [key] on the next screen. [soft] fades it in, for covers that were not showing. */
fun Modifier.hero(key: String, corner: Dp, issue: Issue, soft: Boolean = false): Modifier = this then HeroElement(key, corner, issue, soft)

private data class HeroElement(val key: String, val corner: Dp, val issue: Issue, val soft: Boolean) : ModifierNodeElement<HeroNode>() {
    override fun create() = HeroNode(key, corner, issue, soft)
    override fun update(node: HeroNode) { if (node.key != key) { node.leave(); node.key = key; node.join() }; node.corner = corner; node.issue = issue; node.soft = soft }
    override fun InspectorInfo.inspectableProperties() { name = "hero" }
}

internal class HeroNode(var key: String, var corner: Dp, var issue: Issue, var soft: Boolean) : Modifier.Node(), DrawModifierNode, LayoutAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var heroes: Heroes? = null
    private var at: LayoutCoordinates? = null

    override fun onAttach() { heroes = if (currentValueOf(LocalReduceMotion)) null else currentValueOf(LocalHeroes); join() }
    override fun onDetach() { leave(); heroes = null; at = null }
    fun join() { heroes?.nodes?.getOrPut(key) { ArrayList(2) }?.add(this) }
    fun leave() { heroes?.nodes?.let { n -> n[key]?.let { it.remove(this); if (it.isEmpty()) n.remove(key) } } }

    override fun onPlaced(coordinates: LayoutCoordinates) { val first = at == null; at = coordinates; if (first) heroes?.placed(this) }
    fun bounds(): Rect? = at?.takeIf { it.isAttached }?.let { it.findRootCoordinates().localBoundingBoxOf(it, clipBounds = false) }

    override fun ContentDrawScope.draw() { if (heroes?.flying(key) != true) drawContent() }
}

/** Draws the covers in flight, over everything else. */
@Composable
fun HeroLayer(heroes: Heroes, covers: CoverImages) {
    for ((name, f) in heroes.flights) key(f) {
        LaunchedEffect(f) { f.t.animateTo(1f, Motion.hero); if (heroes.flights[name] === f) heroes.flights.remove(name) }
        Spacer(Modifier.fillMaxSize().drawBehind {
            val r = f.rect(); val c = lerp(f.fromCorner.toPx(), f.to.corner.toPx(), f.t.value).coerceAtLeast(0f); val a = if (f.soft) (f.t.value * 7).coerceIn(0f, 1f) else 1f
            clipPath(Path().apply { addRoundRect(RoundRect(r, CornerRadius(c))) }) { covers.any(f.to.issue)?.let { drawCropped(it, r, a) } ?: drawRect(covers.tint(f.to.issue), r.topLeft, r.size, a) }
        })
    }
}

/** Minutes ago, hours ago … in the design's short form. */
fun ago(then: Long, now: Long): String {
    val m = (now - then) / 60_000
    return when { m < 1 -> "just now"; m < 60 -> "${m}m ago"; m < 48 * 60 -> "${m / 60}h ago"; else -> "${m / 1440}d ago" }
}
