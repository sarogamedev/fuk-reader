package app.fukreader.ui.library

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
class CoverImages(private val engine: Engine, @Suppress("unused") private val scope: CoroutineScope) {
    private val recent = LinkedHashMap<String, ImageBitmap>()
    private val decoding = Dispatchers.Default.limitedParallelism(2)
    private val tints = mutableStateMapOf<String, Color>()

    fun peek(issue: Issue): ImageBitmap? = recent.remove(issue.cacheKey)?.also { recent[issue.cacheKey] = it }
    fun tint(issue: Issue): Color = tints[issue.titleId] ?: Ink.title(issue.titleId)

    fun hasTint(issue: Issue) = issue.titleId in tints

    suspend fun load(issue: Issue, tinted: Boolean): ImageBitmap {
        val image = peek(issue) ?: run {
            val bytes = engine.comics.cover(issue)
            withContext(decoding) { decodeBitmap(bytes) }.also { recent[issue.cacheKey] = it; if (recent.size > KEEP) recent.remove(recent.keys.first()) }
        }
        if (tinted && issue.titleId !in tints) withContext(decoding) { vivid(image) }?.let { tints[issue.titleId] = it }
        return image
    }

    private companion object { const val KEEP = 72 }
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

/** A cover. Until the art arrives it is the design's halftone block with the title on it. */
@Composable
fun Cover(covers: CoverImages, issue: Issue, modifier: Modifier = Modifier, corner: Dp = 6.dp, text: String? = null, textSize: Int = 13, pad: Dp = 7.dp, dim: Float = 1f, tinted: Boolean = false) {
    var image by remember(issue.cacheKey) { mutableStateOf(covers.peek(issue)) }
    val shown = remember(issue.cacheKey) { if (image != null) null else Animatable(0f) } // already decoded: nothing to animate
    if (shown != null || (tinted && !covers.hasTint(issue))) LaunchedEffect(issue.cacheKey) {
        if (image == null) delay(60) // rows that only fly past don't start a request
        image = try { covers.load(issue, tinted) } catch (e: CancellationException) { throw e } catch (_: Exception) { image }
        shown?.animateTo(1f, Motion.fade(280))
    }
    Box((if (dim < 1f) modifier.graphicsLayer { alpha = dim } else modifier).clip(RoundedCornerShape(corner)).background(covers.tint(issue)).halftone()) {
        if (text != null && shown != null && shown.value < 1f) Display(text, textSize, Ink.Background, Modifier.align(Alignment.BottomStart).padding(pad), lineHeight = .95f)
        image?.let { Image(it, null, if (shown == null) Modifier.fillMaxSize() else Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop) }
    }
}

/** "Neon Saints" → "NEON\nSAINTS", as the covers on the canvas are set. */
fun coverText(name: String) = name.uppercase().split(' ').take(4).joinToString("\n")

/** On the Mac, covers lean towards the pointer. */
fun Modifier.leaning(corner: Dp): Modifier = if (isDesktop) then(LeanElement(corner)) else this
