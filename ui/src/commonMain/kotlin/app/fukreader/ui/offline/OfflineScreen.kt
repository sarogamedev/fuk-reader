package app.fukreader.ui.offline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SourceKind
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Picking
import app.fukreader.ui.app.Screen
import app.fukreader.ui.app.hero
import app.fukreader.ui.design.*
import app.fukreader.ui.library.Cover
import app.fukreader.ui.library.coverText
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.series.OfflineMark

@Composable
fun OfflineScreen(model: AppModel, wide: Boolean, top: Dp, bottom: Dp) {
    val groups = model.library.offline.groupBy { it.titleName }
    val ready = model.library.offline.filter { it.offline == OfflineState.READY }
    val local = model.library.titles.filter { it.source == SourceKind.LOCAL }
    if (model.picking != null) androidx.compose.runtime.SideEffect { model.pickable = if (model.picking == Picking.TITLES) local.map { it.id } else model.library.offline.map { it.id } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(if (wide) 24.dp else 20.dp, top + if (wide) 28.dp else 12.dp, if (wide) 24.dp else 20.dp, bottom + if (model.picking != null) 120.dp else 24.dp)) {
        item("head") {
            Column(Modifier.padding(bottom = 20.dp), Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Display("Offline", 32, lineHeight = 1.2f); FilledButton("Add comics", { model.adding = true }, height = 38.dp, corner = 19.dp, size = 13, pad = 16.dp) { Icon(Glyphs.Plus, 14.dp, Ink.Background, 2.6f) } }
                Label(if (groups.isEmpty()) "Everything here opens without a connection." else "${plural(ready.size, "issue")} on ${model.host.deviceName} · ${formatBytes(ready.sumOf { it.size })}", 14, color = Ink.Body, tabular = true)
            }
        }
        if (local.isNotEmpty()) {
            item("local") { Heading(model, "On ${model.host.deviceName}", Picking.TITLES) }
            items(local, key = { it.id }) { t ->
                val choosing = model.picking == Picking.TITLES; val on = choosing && t.id in model.picked
                Column(Modifier.animateItem(placementSpec = Motion.smooth())) {
                    Row(Modifier.press({ if (choosing) model.pick(Picking.TITLES, t.id) else model.open(Screen.Series(t.id)) }, t.name + if (on) ", selected" else "", onHold = { model.pick(Picking.TITLES, t.id) }).fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        androidx.compose.animation.AnimatedVisibility(choosing) { CheckMark(on) }
                        Cover(model.covers, t.cover, Modifier.hero("title-" + t.id, 4.dp, t.cover).size(40.dp, 60.dp), 4.dp, coverText(t.name), 8, 4.dp, row = true)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { Label(t.name, 15, 600, maxLines = 2, lineHeight = 1.2f); Label("${plural(t.issues.size, "issue")} · ${formatBytes(t.size)} · ${t.readCount} read", 12, color = Ink.Muted, tabular = true) }
                        Icon(Glyphs.Chevron, 14.dp, Ink.Faint)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
                }
            }
        }
        if (groups.isNotEmpty()) item("down") { Heading(model, "Downloaded from Drive", Picking.DOWNLOADS) }
        if (groups.isEmpty() && local.isEmpty()) item("none") {
            Column(Modifier.fillMaxWidth().padding(vertical = 56.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                Icon(Glyphs.Download, 34.dp, Ink.Faint); Label("Add folders or files from ${model.host.deviceName}, or open a Drive title and tap its download button.", 14, color = Ink.Body, align = TextAlign.Center, lineHeight = 1.5f)
            }
        }
        groups.forEach { (name, issues) ->
            item("g-$name") { Label(name, 14, 600, Ink.Soft, Modifier.padding(top = 8.dp, bottom = 4.dp)) }
            items(issues, key = { it.id }) { i ->
                Column(Modifier.animateItem(placementSpec = Motion.smooth())) {
                    val choosing = model.picking == Picking.DOWNLOADS; val on = choosing && i.id in model.picked
                    Row(Modifier.press({ if (choosing) model.pick(Picking.DOWNLOADS, i.id) else model.read(i, "off-" + i.id) }, i.longLabel + if (on) ", selected" else "", onHold = { model.pick(Picking.DOWNLOADS, i.id) }).fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        androidx.compose.animation.AnimatedVisibility(choosing) { CheckMark(on) }
                        Cover(model.covers, i, Modifier.hero("off-" + i.id, 4.dp, i).size(40.dp, 60.dp), 4.dp, i.number, 11, 4.dp, row = true)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                            Label(i.label, 15, 600, maxLines = 1)
                            val f = model.downloading[i.id]
                            Label(when (i.offline) { OfflineState.QUEUED -> if (f != null) "${(f * 100).toInt()}% of ${formatBytes(i.size)}" else "Waiting"; OfflineState.FAILED -> "Download failed. Tap the sign to try again."; else -> formatBytes(i.size) }, 12, color = if (i.offline == OfflineState.FAILED) Ink.Hot else Ink.Muted, tabular = true)
                            if (f != null) ProgressLine(f, height = 3.dp)
                        }
                        OfflineMark(model, i)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
                }
            }
        }
    }
}

@Composable
private fun Heading(model: AppModel, text: String, kind: Picking) = Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Label(text, 17, 700)
    Label(if (model.picking == kind) "Done" else "Select", 13, 600, Ink.Accent, Modifier.press({ if (model.picking == kind) model.stopPicking() else model.pick(kind) }).padding(vertical = 6.dp))
}
