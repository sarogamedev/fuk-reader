package app.fukreader.ui.design

import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.motion.PressFeedback
import kotlin.math.roundToInt

/** Clickable that gives under the finger, lifts under the pointer and shows keyboard focus. [onHold] also answers a right click. */
fun Modifier.press(onClick: () -> Unit, label: String? = null, role: Role = Role.Button, shape: Shape = PressShape, lift: Float = 1f, enabled: Boolean = true, onHold: (() -> Unit)? = null): Modifier =
    (if (onHold == null) clickable(null, PressFeedback(lift, shape), enabled = enabled, role = role, onClick = onClick)
    else pointerInput(onHold) {
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; onHold() } } }
    }.combinedClickable(null, PressFeedback(lift, shape), enabled = enabled, role = role, onLongClick = onHold, onClick = onClick))
        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)

private val PressShape = RoundedCornerShape(12.dp)

/** The design's halftone dots: radius 1.1 on a grid of [step]. */
fun Modifier.halftone(step: Dp = 6.dp, strength: Float = .28f): Modifier = drawBehind { halftone(step, strength) }

private val tiles = HashMap<Pair<Int, Float>, ShaderBrush>()

/** One small tile is shared by every cover in the app. */
fun DrawScope.halftone(step: Dp = 6.dp, strength: Float = .28f, alpha: Float = 1f) {
    val cell = step.toPx().roundToInt().coerceAtLeast(2)
    val brush = tiles.getOrPut(cell to strength) {
        val tile = ImageBitmap(cell, cell)
        Canvas(tile).drawCircle(Offset(cell / 2f, cell / 2f), 1.25.dp.toPx(), Paint().apply { color = Color.Black.copy(alpha = strength); isAntiAlias = true })
        ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
    }
    drawRect(brush, alpha = alpha)
}

@Composable
fun Logo(size: Dp, font: Int, corner: Dp, modifier: Modifier = Modifier) = Box(
    modifier.size(size).rotate(-6f).clip(RoundedCornerShape(corner)).background(Ink.Accent), Alignment.Center,
) { Display("F#", font, Ink.Background) }

@Composable
fun FilledButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.Accent, ink: Color = Ink.Background,
    height: Dp = 56.dp, corner: Dp = 14.dp, size: Int = 16, weight: Int = 700, enabled: Boolean = true, pad: Dp = 18.dp, lead: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(corner)
    Row(
        modifier.press(onClick, shape = shape, enabled = enabled).height(height).clip(shape).background(if (enabled) color else Ink.Track).padding(horizontal = pad),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) { lead?.invoke(); Label(text, size, weight, if (enabled) ink else Ink.Muted, maxLines = 1) }
}

@Composable
fun OutlineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Box(modifier.press(onClick, shape = shape).height(52.dp).border(1.5.dp, Ink.Outline, shape).padding(horizontal = 18.dp), Alignment.Center) { Label(text, 15, 600, maxLines = 1) }
}

@Composable
fun IconBox(glyph: Glyph, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 44.dp, corner: Dp = 12.dp, background: Color = Ink.Surface, tint: Color = Ink.Paper, icon: Dp = 20.dp, border: Color? = null) {
    val shape = RoundedCornerShape(corner)
    Box(
        modifier.press(onClick, label, shape = shape).size(size).clip(shape).background(background).then(if (border != null) Modifier.border(1.dp, border, shape) else Modifier), Alignment.Center,
    ) { Icon(glyph, icon, tint) }
}

@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, color: Color = Ink.Accent) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), Motion.smooth())
    Box(modifier.fillMaxWidth().height(height).drawBehind {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(Ink.Track, cornerRadius = r)
        if (shown > 0f) drawRoundRect(color, size = Size((size.width * shown).coerceAtLeast(size.height), size.height), cornerRadius = r)
    })
}

@Composable
fun Pill(text: String, background: Color, ink: Color, size: Int = 11, modifier: Modifier = Modifier, padH: Dp = 8.dp, padV: Dp = 3.dp) =
    Box(modifier.clip(CircleShape).background(background).padding(padH, padV)) { Label(text, size, 700, ink, maxLines = 1, lineHeight = 1.2f, tabular = true) }

@Composable
fun FilterChip(text: String, count: Int, on: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) Ink.Accent else Ink.Surface, Motion.smooth()); val fg by animateColorAsState(if (on) Ink.Background else Ink.Soft, Motion.smooth())
    val line by animateColorAsState(if (on) Ink.Accent else Ink.Track, Motion.smooth())
    Row(
        Modifier.press(onClick, role = Role.Tab, shape = CircleShape).height(38.dp).clip(CircleShape).background(bg).border(1.dp, line, CircleShape).padding(horizontal = 16.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) { Label(text, 14, 600, fg, maxLines = 1); Label("$count", 12, 700, fg.copy(alpha = .7f), tabular = true) }
}

@Composable
fun SearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, height: Dp = 48.dp, corner: Dp = 14.dp, font: Int = 15, outlined: Boolean = true, trail: (@Composable RowScope.() -> Unit)? = null) {
    val shape = RoundedCornerShape(corner)
    val style = TextStyle(color = Ink.Paper, fontFamily = LocalFonts.current.text, fontSize = font.sp, fontWeight = FontWeight(500))
    BasicTextField(
        value, onChange, modifier.height(height).semantics { contentDescription = "Search titles and issues" }, textStyle = style, singleLine = true, cursorBrush = SolidColor(Ink.Accent),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    ) { field ->
        Row(
            Modifier.fillMaxWidth().clip(shape).background(Ink.Surface).then(if (outlined) Modifier.border(1.dp, Ink.Selected, shape) else Modifier).padding(horizontal = if (outlined) 14.dp else 10.dp),
            Arrangement.spacedBy(if (outlined) 10.dp else 8.dp), Alignment.CenterVertically,
        ) {
            Icon(Glyphs.Search, if (outlined) 18.dp else 14.dp, Ink.Muted)
            Box(Modifier.weight(1f)) { if (value.isEmpty()) Label("Search titles and issues", font, 500, Ink.Muted, maxLines = 1); field() }
            if (value.isNotEmpty()) Box(Modifier.press({ onChange("") }, "Clear search", shape = CircleShape).size(24.dp), Alignment.Center) { Icon(Glyphs.Close, 13.dp, Ink.Muted) } else trail?.invoke(this)
        }
    }
}

@Composable
fun CheckMark(on: Boolean, modifier: Modifier = Modifier) {
    val t by animateFloatAsState(if (on) 1f else 0f, Motion.snappy())
    val bg by animateColorAsState(if (on) Ink.Accent else Color.Transparent, Motion.fade(120)); val line by animateColorAsState(if (on) Ink.Accent else Ink.Faint, Motion.fade(120))
    Box(modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(bg).border(2.dp, line, RoundedCornerShape(7.dp)), Alignment.Center) {
        Icon(Glyphs.Check, 14.dp, Ink.Background, 3.2f, Modifier.graphicsLayer { scaleX = t; scaleY = t; alpha = t.coerceIn(0f, 1f) })
    }
}

/** A choice of a few options; the marker slides to the chosen one. */
@Composable
fun <T> Segments(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val at by animateFloatAsState(options.indexOf(selected).coerceAtLeast(0).toFloat(), Motion.snappy())
    Box(modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(Ink.Raised).drawBehind {
        val p = 4.dp.toPx(); val w = (size.width - 2 * p) / options.size
        drawRoundRect(Ink.Accent, Offset(p + at * w, p), Size(w, size.height - 2 * p), CornerRadius(9.dp.toPx()))
    }) {
        Row(Modifier.fillMaxWidth().padding(4.dp)) {
            options.forEach { o ->
                val fg by animateColorAsState(if (o == selected) Ink.Background else Ink.Soft, Motion.fade())
                Box(Modifier.weight(1f).fillMaxHeight().press({ onSelect(o) }, role = Role.RadioButton, shape = RoundedCornerShape(9.dp)), Alignment.Center) { Label(label(o), 13, 600, fg, maxLines = 1) }
            }
        }
    }
}

/** A thin ring that fills as a download runs. */
@Composable
fun Ring(fraction: Float, size: Dp = 16.dp, color: Color = Ink.Accent) {
    val f by animateFloatAsState(fraction, Motion.smooth())
    Box(Modifier.size(size).drawBehind {
        val s = Stroke(2.2.dp.toPx()); val inset = s.width / 2; val box = Size(this.size.width - s.width, this.size.height - s.width)
        drawArc(Ink.Outline, 0f, 360f, false, Offset(inset, inset), box, style = s); drawArc(color, -90f, 360f * f, false, Offset(inset, inset), box, style = s)
    })
}

@Composable fun Gap(w: Dp = 0.dp, h: Dp = 0.dp) = Spacer(Modifier.width(w).height(h))

fun formatBytes(b: Long): String = when {
    b >= 1000L shl 20 -> ((b * 10 + (1L shl 29)) / (1L shl 30)).let { "${it / 10}.${it % 10} GB" }
    b >= 1L shl 20 -> "${(b + (1L shl 19)) / (1L shl 20)} MB"
    else -> "${(b + 1023) / 1024} KB"
}

fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "1 $one" else "$n $many"
