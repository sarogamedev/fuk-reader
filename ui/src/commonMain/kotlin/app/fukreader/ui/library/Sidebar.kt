package app.fukreader.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.fukreader.engine.SyncStatus
import app.fukreader.engine.library.SourceKind
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Filter
import app.fukreader.ui.app.Screen
import app.fukreader.ui.app.keeps
import app.fukreader.ui.design.*
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.platform.isDesktop

@Composable
fun Sidebar(model: AppModel, modifier: Modifier = Modifier) = Row(modifier.fillMaxHeight().width(240.dp).background(Ink.Sidebar)) {
    val here = model.stack.lastOrNull { it !is Screen.Reader && it !is Screen.Series } ?: Screen.Home()
    val lib = model.library
    // Leaves room for the window buttons at the top on the Mac.
    Column(Modifier.weight(1f).padding(start = 12.dp, end = 12.dp, top = if (isDesktop) 50.dp else 24.dp, bottom = 16.dp), Arrangement.spacedBy(22.dp)) {
        Row(Modifier.fillMaxWidth().then(app.fukreader.ui.app.LocalWindowDrag.current).padding(horizontal = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Logo(28.dp, 13, 7.dp); Display("FU#K READER", 15) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label("LIBRARY", 11, 700, Ink.Dim, Modifier.padding(start = 8.dp, bottom = 6.dp), tracking = 1f)
            Item("All titles", model.shelf.size, here == Screen.Home(Filter.ALL)) { model.tab(Screen.Home(Filter.ALL)) }
            Item("Continue reading", model.shelf.count(Filter.READING::keeps), here == Screen.Home(Filter.READING)) { model.tab(Screen.Home(Filter.READING)) }
            Item("Unread", model.shelf.count(Filter.UNREAD::keeps), here == Screen.Home(Filter.UNREAD)) { model.tab(Screen.Home(Filter.UNREAD)) }
            Item("Finished", model.shelf.count(Filter.FINISHED::keeps), here == Screen.Home(Filter.FINISHED)) { model.tab(Screen.Home(Filter.FINISHED)) }
            val running = model.shelf.count(model::ongoing); if (running > 0) Item("Ongoing", running, here == Screen.Home(Filter.ONGOING)) { model.tab(Screen.Home(Filter.ONGOING)) }
            Item("Downloaded", lib.offline.size, here == Screen.Offline) { model.tab(Screen.Offline) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("SOURCES", 11, 700, Ink.Dim, Modifier.padding(horizontal = 8.dp), tracking = 1f)
            if (model.rootPath != null) DriveCard(model)
            Link(Glyphs.Screen, "On ${model.host.deviceName}", here == Screen.Local, Ink.Soft) { model.tab(Screen.Local) }
            Link(Glyphs.Plus, "Add comics", false, Ink.Muted) { model.adding = true }
        }
        Spacer(Modifier.weight(1f))
        Link(Glyphs.Settings, "Settings", here == Screen.Settings, Ink.Soft) { model.tab(Screen.Settings) }
    }
    Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Line))
}

@Composable
private fun Item(text: String, count: Int, on: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (on) Ink.Selected else Ink.Sidebar, Motion.fade(140)); val dot by animateColorAsState(if (on) Ink.Accent else Ink.Faint, Motion.fade(140))
    Row(Modifier.press(onClick, shape = RoundedCornerShape(7.dp)).fillMaxWidth().height(32.dp).clip(RoundedCornerShape(7.dp)).background(bg).padding(horizontal = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(dot)); Label(text, 13, if (on) 600 else 400, if (on) Ink.Paper else Ink.Soft, Modifier.weight(1f), maxLines = 1); Label("$count", 13, if (on) 500 else 400, Ink.Muted, tabular = true)
    }
}

@Composable
private fun Link(glyph: Glyph, text: String, on: Boolean, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) =
    Row(Modifier.press(onClick, shape = RoundedCornerShape(7.dp)).fillMaxWidth().height(32.dp).clip(RoundedCornerShape(7.dp)).background(if (on) Ink.Selected else Ink.Sidebar).padding(horizontal = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Icon(glyph, 16.dp, if (on) Ink.Paper else color, 2f); Label(text, 13, if (on) 600 else 400, if (on) Ink.Paper else color, maxLines = 1)
    }

@Composable
private fun DriveCard(model: AppModel) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Ink.Raised).padding(10.dp), Arrangement.spacedBy(8.dp)) {
    val issues = model.library.issues.filter { it.source == SourceKind.DRIVE }; val failed = model.sync as? SyncStatus.Failed
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        DriveMark(16.dp); Label("Google Drive", 13, 600, modifier = Modifier.weight(1f))
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (failed != null || !model.signedIn) Ink.Hot else Ink.Green))
    }
    Label("${model.rootPath}\n${plural(issues.size, "comic")} · ${formatBytes(issues.sumOf { it.size })} · ${syncText(model).replaceFirstChar { it.lowercase() }}", 12, color = Ink.Muted, lineHeight = 1.4f)
    if (!model.signedIn || failed?.signIn == true) Label("Sign in again", 12, 600, Ink.Hot, Modifier.press({ model.connect { model.syncNow() } }))
    else Label("Change folder…", 12, 600, Ink.Accent, Modifier.press({ model.open(Screen.Folders) }))
}
