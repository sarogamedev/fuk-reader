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
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.hero
import app.fukreader.ui.design.*
import app.fukreader.ui.library.Cover
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.series.OfflineMark

@Composable
fun OfflineScreen(model: AppModel, wide: Boolean, top: Dp, bottom: Dp) {
    val groups = model.library.offline.groupBy { it.titleName }
    val ready = model.library.offline.filter { it.offline == OfflineState.READY }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(if (wide) 24.dp else 20.dp, top + if (wide) 28.dp else 12.dp, if (wide) 24.dp else 20.dp, bottom + 24.dp)) {
        item("head") {
            Column(Modifier.padding(bottom = 20.dp), Arrangement.spacedBy(8.dp)) {
                Display("Offline", 32, lineHeight = 1.2f)
                Label(if (groups.isEmpty()) "Nothing downloaded" else "${plural(ready.size, "issue")} on ${model.host.deviceName} · ${formatBytes(ready.sumOf { it.size })}", 14, color = Ink.Body, tabular = true)
            }
        }
        if (groups.isEmpty()) item("none") {
            Column(Modifier.fillMaxWidth().padding(vertical = 56.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                Icon(Glyphs.Download, 34.dp, Ink.Faint); Label("Open a title and tap the download button. Those issues open without a connection.", 14, color = Ink.Body, align = TextAlign.Center, lineHeight = 1.5f)
            }
        }
        groups.forEach { (name, issues) ->
            item("g-$name") { Label(name, 17, 700, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp)) }
            items(issues, key = { it.id }) { i ->
                Column(Modifier.animateItem(placementSpec = Motion.smooth())) {
                    Row(Modifier.press({ model.read(i, "off-" + i.id) }, i.longLabel).fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        Cover(model.covers, i, Modifier.hero("off-" + i.id, 4.dp).size(40.dp, 60.dp), 4.dp, i.number, 11, 4.dp)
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
