package app.fukreader.ui.app

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.fukreader.ui.design.FilledButton
import app.fukreader.ui.design.Ink
import app.fukreader.ui.design.Label
import app.fukreader.ui.reader.TurnStyle
import app.fukreader.ui.reader.curlSupported
import kotlin.time.TimeSource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Lets the speed test scroll the list on screen. */
@Composable
fun Scrollable(model: AppModel, state: ScrollableState) = DisposableEffect(state) { model.scroller = state; onDispose { if (model.scroller === state) model.scroller = null } }

private class Meter {
    private val gaps = ArrayList<Long>(); private var last = -1L; var on = false
        set(v) { field = v; last = -1L }
    fun frame(now: Long) { if (on) { if (last >= 0) gaps += now - last; last = now } }
    /** "312 frames, 4 late, longest 21 ms": late is more than half a frame behind. */
    fun take(): String {
        val ms = gaps.map { it / 1e6 }.sorted(); gaps.clear(); if (ms.isEmpty()) return "nothing measured"
        val usual = ms[ms.size / 2]; return "${ms.size} frames at ${(1000 / usual + .5).toInt()} Hz, ${ms.count { it > usual * 1.5 }} late, longest ${(ms.last() + .5).toInt()} ms"
    }
}

/** Uses the app like a reader would and times every frame. Reading positions are left alone. */
@Composable
fun SpeedTest(model: AppModel) {
    if (!model.testing) return
    LaunchedEffect(Unit) {
        val meter = Meter(); val out = ArrayList<String>(); val start = TimeSource.Monotonic
        coroutineScope {
            val clock = launch { while (true) withFrameNanos(meter::frame) }
            suspend fun part(name: String, block: suspend () -> Unit) { meter.on = true; try { block() } finally { meter.on = false }; out += "$name: ${meter.take()}" }
            suspend fun scroll(by: Float, times: Int, ms: Int) = repeat(times) { model.scroller?.animateScrollBy(by, tween(ms)); delay(60) }
            try {
                val title = model.library.titles.maxByOrNull { it.issues.size } ?: return@coroutineScope
                val issue = title.issues.getOrElse(title.issues.size / 2) { title.cover }
                model.tab(Screen.Home()); delay(900)
                part("Open a title") { model.open(Screen.Series(title.id)); delay(900) }
                part("Scroll a list, first time") { scroll(3200f, 6, 420) }
                part("Scroll it again") { scroll(-3200f, 6, 420) }
                val t = start.markNow(); model.trial = if (curlSupported) TurnStyle.CURL else TurnStyle.SLIDE
                model.read(issue, "issue-" + issue.id)
                val ready = withTimeoutOrNull(20_000) { while (model.reader?.let { it.spread.first in it.textures.ready } != true) delay(8); true }
                if (ready == null) { out += "The issue did not open within 20 seconds"; return@coroutineScope }
                out += "First page ready after ${t.elapsedNow().inWholeMilliseconds} ms"; delay(1500)
                val r = model.reader!!
                part("Turn pages, one by one") { repeat(8) { r.next(); delay(900) } }
                part("Turn pages, fast") { repeat(8) { r.next(); delay(170) }; delay(900) }
                part("Turn back, fast") { repeat(8) { r.previous(); delay(170) }; delay(900) }
                model.trial = TurnStyle.VERTICAL; delay(1200)
                part("Vertical scroll") { scroll(2600f, 8, 480) }
                model.back(); delay(700)
            } finally { clock.cancel() }
        }
        out.add(0, model.host.about())
        model.trial = null; model.testing = false; model.tab(Screen.Settings); model.report = out.joinToString("\n")
    }
    Box(Modifier.fillMaxSize().padding(bottom = 260.dp), Alignment.BottomCenter) {
        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Ink.Paper).padding(16.dp, 12.dp)) { Label("Testing. Please don't touch the screen.", 13, 600, Ink.Background) }
    }
}

@Composable
fun SpeedReport(model: AppModel) {
    val text = model.report ?: return; val clipboard = LocalClipboardManager.current
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Ink.Background).padding(14.dp), Arrangement.spacedBy(12.dp)) {
        for (line in text.lines()) Label(line, 12, color = Ink.Soft, lineHeight = 1.45f)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { FilledButton("Copy results", { clipboard.setText(AnnotatedString(text)); model.notice = "Copied" }, Modifier.widthIn(min = 120.dp), height = 40.dp, corner = 10.dp, size = 13) }
    }
}
