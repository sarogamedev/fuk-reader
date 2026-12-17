package app.fukreader.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The canvas's inline SVG icons, as path data on a 24 × 24 grid. */
class Glyph(private val data: String, val filled: Boolean = false) {
    val path: Path by lazy { PathParser().parsePathString(data).toPath() }
}

object Glyphs {
    private fun circle(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"
    private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
        "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${-(w - 2 * r)}a$r $r 0 0 1 ${-r} ${-r}v${-(h - 2 * r)}a$r $r 0 0 1 $r ${-r}z"

    val Back = Glyph("M15 5l-7 7 7 7")
    val Forward = Glyph("M9 5l7 7-7 7")
    val Chevron = Glyph("M9 6l6 6-6 6")
    val Check = Glyph("M5 12l5 5 9-10")
    val Folder = Glyph("M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z")
    val Search = Glyph(circle(11f, 11f, 7f) + "M20 20l-3.5-3.5")
    val Filter = Glyph("M4 6h16M7 12h10M10 18h4")
    val Play = Glyph("M8 5v14l11-7z", filled = true)
    val Download = Glyph("M12 4v11M7 10l5 5 5-5M5 20h14")
    val Sort = Glyph("M8 4v16M4 16l4 4 4-4M16 20V4M12 8l4-4 4 4")
    val Bookmark = Glyph("M6 3h12v18l-6-4-6 4z")
    val BookmarkFilled = Glyph("M6 3h12v18l-6-4-6 4z", filled = true)
    val Books = Glyph(rect(3f, 4f, 5f, 16f, 1f) + rect(10f, 4f, 5f, 16f, 1f) + "M17 5l3.5 14")
    val Settings = Glyph(circle(12f, 12f, 3f) + "M12 2v3M12 19v3M4.2 4.2l2.1 2.1M17.7 17.7l2.1 2.1M2 12h3M19 12h3M4.2 19.8l2.1-2.1M17.7 6.3l2.1-2.1")
    val More = Glyph(circle(5f, 12f, 2f) + circle(12f, 12f, 2f) + circle(19f, 12f, 2f), filled = true)
    val Lock = Glyph(rect(4f, 10f, 16f, 11f, 2f) + "M8 10V7a4 4 0 0 1 8 0v3")
    val Screen = Glyph(rect(3f, 4f, 18f, 12f, 2f) + "M8 20h8M12 16v4")
    val Plus = Glyph("M12 5v14M5 12h14")
    val Sync = Glyph("M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5")
    val Cloud = Glyph("M7 18a5 5 0 0 1-.6-10A6 6 0 0 1 18 9a4.5 4.5 0 0 1-.5 9z")
    val Close = Glyph("M6 6l12 12M18 6L6 18")
    val Warning = Glyph("M12 4l9 16H3zM12 10v4M12 17v.4")
}

@Composable
fun Icon(glyph: Glyph, size: Dp = 18.dp, color: Color = Ink.Paper, stroke: Float = 2.2f, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val k = this.size.minDimension / 24f
        scale(k, k, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            if (glyph.filled) drawPath(glyph.path, color)
            else drawPath(glyph.path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private val DRIVE = listOf(
    "M7.3 0h7.4l7.3 12.7h-7.4z" to Color(0xFFFFC107), "M7.3 0L0 12.7 3.7 19.1 11 6.4z" to Color(0xFF1FA463), "M3.7 19.1h14.6L22 12.7H7.4z" to Color(0xFF4285F4),
).map { (d, c) -> PathParser().parsePathString(d).toPath() to c }

@Composable
fun DriveMark(width: Dp = 22.dp, tint: Color? = null, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width, width * (20f / 22f))) {
        val k = size.width / 22f
        scale(k, k, pivot = androidx.compose.ui.geometry.Offset.Zero) { DRIVE.forEach { (p, c) -> drawPath(p, tint ?: c) } }
    }
}
