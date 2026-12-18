package app.fukreader.ui.reader

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import app.fukreader.engine.cache.PageLoader
import app.fukreader.ui.design.Ink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Decoded pages near the reader, at exactly the size they are shown. Only touched from the main thread. */
class PageTextures(private val scope: CoroutineScope, private val loader: PageLoader) {
    private val decoding = Dispatchers.Default.limitedParallelism(2)
    private val jobs = HashMap<Int, Pair<IntSize, Job>>()
    private val sizes = HashMap<Int, IntSize>()

    val ready = mutableStateMapOf<Int, Texture>()
    /** Width / height, known once a page has been decoded. */
    val aspects = mutableStateMapOf<Int, Float>()
    /** Pages whose file is damaged or not an image. */
    val broken = mutableStateMapOf<Int, Throwable>()

    fun aspect(page: Int): Float = aspects[page] ?: typical
    private var typical = .65f

    /** Keeps exactly these pages decoded, most important first. The box limits each page's size. */
    fun keep(pages: List<Int>, box: (aspect: Float) -> Size) {
        val wanted = pages.filter { it in 0 until loader.count }
        (ready.keys - wanted.toSet()).forEach { ready.remove(it); sizes.remove(it) }
        (jobs.keys - wanted.toSet()).forEach { jobs.remove(it)?.second?.cancel() }
        for (p in wanted) {
            val known = aspects[p]
            val target = known?.let { fitted(it, box(it)) }
            if (target != null && sizes[p] == target) continue
            val running = jobs[p]
            if (running != null && running.second.isActive && (running.first == target || target == null)) continue
            running?.second?.cancel()
            jobs[p] = (target ?: IntSize.Zero) to scope.launch {
                try {
                    val bytes = loader.bytes(p)
                    var size = IntSize.Zero
                    val texture = withContext(decoding) {
                        val d = PageDecoder(bytes)
                        size = fitted(d.width.toFloat() / d.height, box(d.width.toFloat() / d.height))
                        d.decode(IntRect(0, 0, d.width, d.height), size.width, size.height) to d.width.toFloat() / d.height
                    }
                    aspects[p] = texture.second; if (texture.second < 1f) typical = texture.second
                    sizes[p] = size; ready[p] = texture.first; broken.remove(p)
                } catch (e: CancellationException) { throw e } catch (e: Throwable) { broken[p] = e }
            }
        }
    }

    fun retry(page: Int) { broken.remove(page); jobs.remove(page)?.second?.cancel(); loader.retry(page) }

    /** Part of a page in full detail, for zooming in. [region] is in 0..1 of the page. */
    suspend fun detail(page: Int, region: androidx.compose.ui.geometry.Rect, pixels: Size): Texture {
        val bytes = loader.bytes(page)
        return withContext(decoding) {
            val d = PageDecoder(bytes)
            val src = IntRect((region.left * d.width).toInt(), (region.top * d.height).toInt(), (region.right * d.width).roundToInt(), (region.bottom * d.height).roundToInt())
            val k = minOf(1f, pixels.width / src.width, MAX / src.width, MAX / src.height)
            d.decode(src, (src.width * k).roundToInt().coerceAtLeast(1), (src.height * k).roundToInt().coerceAtLeast(1))
        }
    }

    /** Pages for vertical scrolling, top to bottom in one or more pieces. */
    val strips = mutableStateMapOf<Int, List<Texture>>()
    private val cutting = HashMap<Int, Job>()
    private var stripWidth = 0

    /** Keeps exactly these pages ready at [width] px, most important first, so scrolling finds them already decoded. */
    fun keepStrips(pages: List<Int>, width: Int) {
        if (width != stripWidth) { stripWidth = width; cutting.values.forEach { it.cancel() }; cutting.clear(); strips.clear() }
        val wanted = pages.filter { it in 0 until loader.count }
        (strips.keys - wanted.toSet()).forEach { strips.remove(it) }
        (cutting.keys - wanted.toSet()).forEach { cutting.remove(it)?.cancel() }
        for (p in wanted) if (p !in strips && cutting[p]?.isActive != true) cutting[p] = scope.launch {
            try { strips[p] = slices(p, width); broken.remove(p) } catch (e: CancellationException) { throw e } catch (e: Throwable) { broken[p] = e }
        }
    }

    /** Horizontal slices at [width] px, so long strips stay sharp without one giant texture. Ordinary pages stay in one piece. */
    private suspend fun slices(page: Int, width: Int): List<Texture> {
        val bytes = loader.bytes(page); var aspect = 1f
        return withContext(decoding) {
            val d = PageDecoder(bytes); val k = width.toFloat() / d.width
            aspect = d.width.toFloat() / d.height
            val step = if (d.height * k <= MAX) d.height else (SLICE / k).toInt().coerceAtLeast(1)
            (0 until d.height step step).map { y ->
                val bottom = minOf(d.height, y + step)
                d.decode(IntRect(0, y, d.width, bottom), width, ((bottom - y) * k).roundToInt().coerceAtLeast(1))
            }
        }.also { aspects[page] = aspect }
    }

    private fun fitted(aspect: Float, box: Size): IntSize {
        val h = minOf(box.height, box.width / aspect, MAX, MAX / aspect)
        return IntSize((h * aspect).roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1))
    }

    companion object {
        private const val MAX = 4096f
        private const val SLICE = 1600f
        private val blanks = HashMap<Int, Texture>()

        /** The halftone tile shown in place of a page that is still on its way. */
        fun blank(page: Int): Texture = blanks.getOrPut(page % Ink.Pages.size) {
            val bitmap = ImageBitmap(480, 738); val c = Canvas(bitmap)
            c.drawRect(0f, 0f, 480f, 738f, Paint().apply { color = lerpToBlack(Ink.Pages[page % Ink.Pages.size]) })
            val dot = Paint().apply { color = Color.Black.copy(alpha = .28f) }
            var y = 7f; while (y < 738f) { var x = 7f; while (x < 480f) { c.drawCircle(Offset(x, y), 2.6f, dot); x += 14f }; y += 14f }
            bitmap.toTexture()
        }

        private fun lerpToBlack(c: Color) = androidx.compose.ui.graphics.lerp(c, Ink.Background, .12f)
    }
}
