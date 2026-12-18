package app.fukreader.ui.library

import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.Engine
import app.fukreader.engine.library.Issue
import app.fukreader.ui.design.Display
import app.fukreader.ui.design.Ink
import app.fukreader.ui.design.halftone
import app.fukreader.ui.motion.LeanElement
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.platform.decodeBitmap
import app.fukreader.ui.platform.isDesktop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Decoded covers for the screens in use, plus a colour taken from each title's art. Main thread only. */
class CoverImages(private val engine: Engine) {
    private class Shelf(val keep: Int) {
        private val recent = LinkedHashMap<String, ImageBitmap>()
        operator fun get(key: String) = recent.remove(key)?.also { recent[key] = it }
        operator fun set(key: String, image: ImageBitmap) { recent[key] = image; if (recent.size > keep) recent.remove(recent.keys.first()) }
    }
    /** Rows of a list need a fraction of the pixels that the shelf does. */
    private val small = Shelf(180); private val large = Shelf(48)
    private val decoding = Dispatchers.Default.limitedParallelism(2)
    private val tints = mutableStateMapOf<String, Color>()

    fun peek(issue: Issue, row: Boolean = false): ImageBitmap? = (if (row) small else large)[issue.cacheKey]
    /** Whatever is at hand, for a cover in flight. */
    fun any(issue: Issue) = peek(issue) ?: peek(issue, true)
    fun tint(issue: Issue): Color = tints[issue.titleId] ?: Ink.title(issue.titleId)
    fun hasTint(issue: Issue) = issue.titleId in tints

    suspend fun load(issue: Issue, tinted: Boolean, row: Boolean = false): ImageBitmap {
        val known = peek(issue, row); val colour = tinted && issue.titleId !in tints
        if (known != null && !colour) return known
        val bytes = engine.comics.cover(issue)
        val image = known ?: withContext(decoding) { decodeBitmap(bytes, if (row) ROW else 0) }.also { (if (row) small else large)[issue.cacheKey] = it }
        if (colour) withContext(decoding) { vivid(decodeBitmap(bytes, 60, pixels = true)) }?.let { tints[issue.titleId] = it }
        return image
    }

    private companion object { const val ROW = 180 }
}

/** The strongest colour in a cover, light enough to carry dark text. Null for black-and-white art. */
internal fun vivid(image: ImageBitmap): Color? {
    val map = image.toPixelMap(); val bins = Array(24) { FloatArray(4) }
    val sx = (image.width / 40).coerceAtLeast(1); val sy = (image.height / 60).coerceAtLeast(1)
    for (y in 0 until image.height step sy) for (x in 0 until image.width step sx) {
        val c = map[x, y]; val max = maxOf(c.red, c.green, c.blue); val min = minOf(c.red, c.green, c.blue); val d = max - min
        if (max < .25f || d < .12f) continue
        val h = when (max) { c.red -> ((c.green - c.blue) / d + 6) % 6; c.green -> (c.blue - c.red) / d + 2; else -> (c.red - c.green) / d + 4 }
        val b = bins[(h * 4).toInt().coerceIn(0, 23)]; val w = d * max
        b[0] += c.red * w; b[1] += c.green * w; b[2] += c.blue * w; b[3] += w
    }
    val best = bins.maxBy { it[3] }; if (best[3] < 12f) return null
    var out = Color(best[0] / best[3], best[1] / best[3], best[2] / best[3])
    while (out.luminance() < .26f) out = lerp(out, Color.White, .12f)
    return out
}

/** A cover. Until the art arrives it is the design's halftone block with the title on it. [row] marks the small ones in lists. */
@Composable
fun Cover(covers: CoverImages, issue: Issue, modifier: Modifier = Modifier, corner: Dp = 6.dp, text: String? = null, textSize: Int = 13, pad: Dp = 7.dp, dim: Float = 1f, tinted: Boolean = false, row: Boolean = false) {
    var image by remember(issue.cacheKey) { mutableStateOf(covers.peek(issue, row) ?: covers.peek(issue, !row)) }
    val shown = remember(issue.cacheKey) { if (image != null) null else Animatable(0f) } // already decoded: nothing to animate
    var blank by remember(issue.cacheKey) { mutableStateOf(shown != null) }
    if (blank || covers.peek(issue, row) == null || (tinted && !covers.hasTint(issue))) LaunchedEffect(issue.cacheKey) {
        if (image == null) delay(60) // rows that only fly past don't start a request
        image = try { covers.load(issue, tinted, row) } catch (e: CancellationException) { throw e } catch (_: Exception) { image }
        if (image != null) { shown?.animateTo(1f, Motion.fade(280)); blank = false }
    }
    // Drawn in one go: no layers or child nodes to pay for in a long list.
    Box(modifier.clip(remember(corner) { RoundedCornerShape(corner) }).drawBehind {
        val a = shown?.value ?: 1f; val art = image
        if (art == null || a < 1f) { drawRect(covers.tint(issue), alpha = dim); halftone(alpha = dim) }
        if (art != null) drawCropped(art, Rect(Offset.Zero, size), a * dim)
    }) {
        if (text != null && blank) Display(text, textSize, Ink.Background, Modifier.align(Alignment.BottomStart).padding(pad).graphicsLayer { alpha = 1f - (shown?.value ?: 1f) }, lineHeight = .95f)
    }
}

/** Fills [to] with the middle of [image]. */
fun DrawScope.drawCropped(image: ImageBitmap, to: Rect, alpha: Float = 1f) {
    if (to.width < 1f || to.height < 1f) return
    val k = maxOf(to.width / image.width, to.height / image.height)
    val w = (to.width / k).roundToInt().coerceIn(1, image.width); val h = (to.height / k).roundToInt().coerceIn(1, image.height)
    drawImage(image, IntOffset((image.width - w) / 2, (image.height - h) / 2), IntSize(w, h), IntOffset(to.left.roundToInt(), to.top.roundToInt()), IntSize(to.width.roundToInt(), to.height.roundToInt()), alpha.coerceIn(0f, 1f), filterQuality = FilterQuality.Low)
}

/** "Neon Saints" → "NEON\nSAINTS", as the covers on the canvas are set. */
fun coverText(name: String) = name.uppercase().split(' ').take(4).joinToString("\n")

/** On the Mac, covers lean towards the pointer. */
fun Modifier.leaning(corner: Dp): Modifier = if (isDesktop) then(LeanElement(corner)) else this
