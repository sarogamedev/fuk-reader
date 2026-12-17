package app.fukreader.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.fukreader.ui.res.ArchivoBlack
import app.fukreader.ui.res.Inter
import app.fukreader.ui.res.Res
import org.jetbrains.compose.resources.Font

/** Colours exactly as on the design canvas. */
object Ink {
    val Background = Color(0xFF0D0D0F)
    val Stage = Color(0xFF050506)
    val Bar = Color(0xFF121215)
    val Sidebar = Color(0xFF151518)
    val Surface = Color(0xFF17171B)
    val Raised = Color(0xFF1D1D22)
    val Selected = Color(0xFF26262C)
    val RowActive = Color(0xFF1B1B20)
    val Line = Color(0xFF24242A)
    val LineSoft = Color(0xFF1F1F24)
    val Outline = Color(0xFF34343B)
    val Track = Color(0xFF2A2A30)
    val Faint = Color(0xFF4A4A52)

    val Paper = Color(0xFFF4F1EA)
    val Soft = Color(0xFFCFCCD4)
    val Body = Color(0xFFB9B6BE)
    val Muted = Color(0xFFA3A1A8)
    val Dim = Color(0xFF8E8C94)

    val Accent = Color(0xFFB9A3FF)
    val Hot = Color(0xFFFF4D2E)
    val Cyan = Color(0xFF3DDBFF)
    val Lime = Color(0xFFB4FF39)
    val Pink = Color(0xFFFF8AD8)
    val Green = Color(0xFF28C840)

    /** Page tiles, in the order the canvas uses them. */
    val Pages = listOf(Cyan, Hot, Accent, Lime, Pink)
    /** Title colours, for covers that have not arrived yet. */
    val Titles = listOf(Accent, Lime, Hot, Cyan, Pink, Paper)
    fun title(id: String) = Titles[(id.hashCode() and 0x7fffffff) % Titles.size]
}

class Fonts(val display: FontFamily, val text: FontFamily, val measurer: TextMeasurer)
val LocalFonts = staticCompositionLocalOf<Fonts> { error("No fonts") }

@Composable
fun rememberFonts(): Fonts {
    val display = Font(Res.font.ArchivoBlack)
    val text = listOf(400, 500, 600, 700).map {
        Font(Res.font.Inter, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
    }
    // One cache for the whole app: going back to a screen costs no text layout at all.
    val measurer = rememberTextMeasurer(cacheSize = 900)
    return remember(display, text, measurer) { Fonts(FontFamily(display), FontFamily(text), measurer) }
}

/** Like BasicText, but laid out through the shared cache. */
@Composable
private fun CachedText(text: String, modifier: Modifier, style: TextStyle, color: Color, maxLines: Int) {
    val measurer = LocalFonts.current.measurer; val laid = remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout(modifier.semantics { this.text = AnnotatedString(text) }.drawBehind { laid.value?.let { drawText(it, color) } }) { _, c ->
        val r = measurer.measure(text, style, TextOverflow.Ellipsis, maxLines = maxLines, constraints = c.copy(minHeight = 0)); laid.value = r
        layout(c.constrainWidth(r.size.width), c.constrainHeight(r.size.height), mapOf(FirstBaseline to r.firstBaseline.toInt(), LastBaseline to r.lastBaseline.toInt())) { }
    }
}

@Composable
fun Label(
    text: String, size: Int = 13, weight: Int = 400, color: Color = Ink.Paper, modifier: Modifier = Modifier,
    tracking: Float = 0f, lineHeight: Float = 1.3f, maxLines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start, tabular: Boolean = false,
) = CachedText(
    text, modifier,
    TextStyle(
        fontFamily = LocalFonts.current.text, fontSize = size.sp, fontWeight = FontWeight(weight), letterSpacing = tracking.sp,
        lineHeight = lineHeight.em, textAlign = align, fontFeatureSettings = if (tabular) "tnum" else null,
    ), color, maxLines,
)

@Composable
fun Display(
    text: String, size: Int, color: Color = Ink.Paper, modifier: Modifier = Modifier, lineHeight: Float = 1.05f,
    tracking: TextUnit = 0.sp, maxLines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start,
) = CachedText(
    text, modifier,
    TextStyle(fontFamily = LocalFonts.current.display, fontSize = size.sp, letterSpacing = tracking, lineHeight = lineHeight.em, textAlign = align), color, maxLines,
)
