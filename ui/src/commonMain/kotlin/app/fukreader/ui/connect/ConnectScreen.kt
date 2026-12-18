package app.fukreader.ui.connect

import app.fukreader.ui.library.Cover
import app.fukreader.ui.library.CoverImages
import app.fukreader.engine.library.Issue
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Screen
import app.fukreader.ui.design.*
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.platform.deviceTilt
import app.fukreader.ui.platform.isDesktop
import kotlinx.coroutines.delay

@Composable
fun ConnectScreen(model: AppModel, wide: Boolean, top: Dp, bottom: Dp) {
    val sensor = deviceTilt(); var pointer by remember { mutableStateOf(Offset.Zero) }
    val follow = if (!isDesktop) Modifier else Modifier.pointerInput(Unit) {
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); if (e.type == PointerEventType.Move) pointer = e.changes.first().position.let { Offset(it.x / size.width * 2 - 1, it.y / size.height * 2 - 1) } } }
    }
    val tilt = { sensor?.value ?: pointer }
    Box(Modifier.fillMaxSize().background(Ink.Background).then(follow), Alignment.Center) {
        if (wide) Row(Modifier.widthIn(max = 1130.dp).padding(48.dp), Arrangement.spacedBy(88.dp), Alignment.CenterVertically) {
            Fan(tilt, 1.45f, Modifier.width(342.dp * 1.45f))
            Column(Modifier.width(390.dp).weight(1f, fill = false), Arrangement.spacedBy(28.dp)) { Brand(); Pitch(40); Actions(model) }
        } else BoxWithConstraints(Modifier.fillMaxSize()) {
            val tall = maxHeight
            Column(Modifier.fillMaxSize().then(if (tall < 720.dp) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(start = 24.dp, end = 24.dp, top = top + 16.dp, bottom = bottom + 16.dp), Arrangement.spacedBy(28.dp)) {
                Brand(); Fan(tilt, 1f, Modifier.align(Alignment.CenterHorizontally).width(342.dp)); Pitch(34)
                if (tall >= 720.dp) Spacer(Modifier.weight(1f)); Actions(model)
            }
        }
    }
}

@Composable internal fun Brand() = Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Logo(36.dp, 17, 8.dp); Display("FU#K READER", 20, tracking = .5.sp) }

@Composable
private fun Pitch(size: Int) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Display("Every .cbz you own. One shelf.", size, tracking = (-.5).sp)
    Label("Connect Google Drive and FU#K READER finds your CBZ files, groups them into titles, and remembers your page in every issue.", 15, color = Ink.Body, lineHeight = 1.5f)
}

@Composable
private fun Actions(model: AppModel) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    FilledButton(if (model.connecting) "Waiting for Google…" else if (model.signedIn) "Choose your comics folder" else "Connect Google Drive", { model.connect() }, Modifier.fillMaxWidth(), Ink.Paper) { DriveMark(22.dp) }
    OutlineButton("Add comics from ${model.host.deviceName}", { model.adding = true }, Modifier.fillMaxWidth())
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp), Arrangement.spacedBy(8.dp)) {
        Icon(Glyphs.Lock, 14.dp, Ink.Muted, 2f, Modifier.padding(top = 1.dp))
        Label("Google grants read-only access to your Drive; the app only opens the folders you pick. Your comics are never changed. Only your reading position is saved back.", 12, color = Ink.Muted, lineHeight = 1.45f)
    }
}

private class Card(val text: String, val color: Color, val x: Float, val y: Float, val w: Float, val h: Float, val angle: Float, val depth: Float, val number: String? = null, val font: Int = 22)
private val CARDS = listOf(
    Card("IRON\nHALO", Ink.Hot, 22f, 30f, 150f, 222f, -9f, .5f), Card("DEAD\nSIGNAL", Ink.Cyan, 174f, 22f, 150f, 222f, 8f, .7f),
    Card("NEON\nSAINTS", Ink.Accent, 91f, 6f, 160f, 240f, 0f, 1.25f, "#08", 26),
)

/**
 * Three covers fan out of one pile, then float with the phone's tilt or the pointer.
 * Given [issues], it shows their real covers, the first one in front; otherwise the design's sample cards.
 */
@Composable
internal fun Fan(tilt: () -> Offset, scale: Float, modifier: Modifier, covers: CoverImages? = null, issues: List<Issue> = emptyList()) = Box(modifier.height(270.dp * scale)) {
    val still = LocalReduceMotion.current
    CARDS.forEachIndexed { i, c ->
        val t = remember { Animatable(if (still) 1f else 0f) }; val sway = remember { Animatable(0f) }; val bob = remember { Animatable(0f) }
        LaunchedEffect(Unit) { if (!still) { delay(120L + 90 * (2 - i)); t.animateTo(1f, Motion.drift()) } }
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { tilt().x }.collect { if (!still) sway.snapTo(sway.value + (it - sway.value) * .22f) } }
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { tilt().y }.collect { if (!still) bob.snapTo(bob.value + (it - bob.value) * .22f) } }
        val shape = RoundedCornerShape(6.dp * scale); val issue = if (covers == null) null else issues.getOrNull((i + 1) % 3)
        Box(
            Modifier.offset(c.x.dp * scale, c.y.dp * scale).graphicsLayer {
                val p = t.value
                val centre = (91f + 80f - (c.x + c.w / 2)) * scale * density
                translationX = centre * (1 - p) + sway.value * 15f * c.depth * scale * density; translationY = (1 - p) * 46f * density + bob.value * 10f * c.depth * scale * density
                rotationZ = c.angle * p; rotationY = sway.value * 9f * c.depth; rotationX = -bob.value * 7f * c.depth; cameraDistance = 14f
                alpha = (p * 3).coerceIn(0f, 1f)
            }.size(c.w.dp * scale, c.h.dp * scale).shadow(if (c.number != null) 24.dp else 18.dp, shape).clip(shape).then(if (issue != null) Modifier else Modifier.background(c.color).halftone(7.dp)),
        ) {
            if (issue != null && covers != null) Cover(covers, issue, Modifier.fillMaxSize(), 6.dp * scale)
            else Box(Modifier.fillMaxSize().padding(13.dp * scale)) {
                c.number?.let { Label(it, (11 * scale).toInt(), 700, Ink.Background) }
                Display(c.text, (c.font * scale).toInt(), Ink.Background, Modifier.align(Alignment.BottomStart), lineHeight = 1f)
            }
            Box(Modifier.fillMaxSize().border(3.dp, Ink.Background, shape))
        }
    }
}
