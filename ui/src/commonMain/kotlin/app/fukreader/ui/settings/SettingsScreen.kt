package app.fukreader.ui.settings

import app.fukreader.ui.app.SpeedReport
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.Engine
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Screen
import app.fukreader.ui.design.*
import app.fukreader.ui.library.syncText
import app.fukreader.ui.reader.Fit
import app.fukreader.ui.reader.TurnStyle
import app.fukreader.ui.reader.curlSupported

@Composable
fun SettingsScreen(model: AppModel, wide: Boolean, top: Dp, bottom: Dp) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { Column(
    Modifier.widthIn(max = 668.dp).padding(if (wide) 24.dp else 20.dp, top + if (wide) 28.dp else 12.dp, if (wide) 24.dp else 20.dp, bottom + 32.dp), Arrangement.spacedBy(24.dp),
) {
    var used by remember { mutableLongStateOf(0) }; var again by remember { mutableStateOf(0) }
    LaunchedEffect(again) { used = model.engine.pages.size() }
    Display("Settings", 32, lineHeight = 1.2f)
    Group("PAGE TURN") {
        Segments(TurnStyle.entries.filter { it != TurnStyle.CURL || curlSupported }, if (curlSupported) model.turnStyle else model.turnStyle.takeIf { it != TurnStyle.CURL } ?: TurnStyle.SLIDE, { it.label }, { model.turnStyle = it }, Modifier.fillMaxWidth())
        Note(when (if (curlSupported) model.turnStyle else TurnStyle.SLIDE) {
            TurnStyle.CURL -> "The page bends under your finger like paper. Grab it anywhere, even in mid-air."
            TurnStyle.SLIDE -> "The page glides away and the next one rises from behind it."
            TurnStyle.VERTICAL -> "Pages follow each other in one long strip. Best for webtoons."
        })
    }
    Group("READING") {
        Setting("Direction") { Segments(listOf(false, true), model.rtl, { if (it) "R → L" else "L → R" }, { model.rtl = it }, Modifier.widthIn(max = 220.dp)) }
        Setting("Page size") { Segments(Fit.entries, model.fit, { it.label }, { model.fit = it }, Modifier.widthIn(max = 220.dp)) }
        if (wide) Setting("Spread") { Segments(listOf(true, false), model.twoPages, { if (it) "Two pages" else "One page" }, { model.twoPages = it }, Modifier.widthIn(max = 220.dp)) }
    }
    Group("STORAGE") {
        Setting("Cache") { Segments(listOf(1L, 2L, 5L, 10L), model.cacheLimit / (1024 * Engine.MB), { "$it GB" }, { gb -> model.act { model.engine.setCacheLimit(gb * 1024 * Engine.MB); again++ } }, Modifier.widthIn(max = 250.dp)) }
        Note("${formatBytes(used)} used. Pages you have read stay here so they open at once; the oldest make room by themselves. Downloads are kept separately.")
        FilledButton("Clear cache", { model.act { model.engine.clearCache(); again++ } }, color = Ink.Raised, ink = Ink.Paper, height = 44.dp, corner = 12.dp, size = 13, weight = 600, enabled = used > 0)
    }
    val hidden by remember { model.engine.store.hiddenCount }.collectAsState(0)
    Group("ON ${model.host.deviceName.uppercase()}") {
        Note("Add folders or single files. Folders are checked for new issues each time the app opens.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledButton("Add comics", { model.adding = true }, color = Ink.Raised, ink = Ink.Paper, height = 44.dp, corner = 12.dp, size = 13, weight = 600)
            if (hidden > 0) FilledButton("Bring back $hidden removed", { model.act { model.engine.store.restoreHidden() } }, color = Ink.Raised, ink = Ink.Paper, height = 44.dp, corner = 12.dp, size = 13, weight = 600)
        }
    }
    Group("SERIES DETAILS") {
        Setting("Look up online") { Segments(listOf(false, true), model.lookUp, { if (it) "On" else "Off" }, { model.lookUp = it }, Modifier.widthIn(max = 220.dp)) }
        Note("Asks the Grand Comics Database (comics.org) how many issues each series has, so the app can tell whether yours is complete. It sends the names and years of your series, nothing else. Each series is looked up once and remembered. Only those still being published are checked again, once a month.")
        if (model.lookUp && model.factsLeft > 0) Label("${plural(model.factsLeft, "series", "series")} still to look up", 12, 600, Ink.Accent)
    }
    Group("SPEED TEST") {
        Note("Scrolls your shelf and turns pages by itself for about half a minute, then shows how smoothly it went. Your reading positions stay as they are.")
        FilledButton(if (model.report == null) "Run speed test" else "Run again", { model.report = null; model.testing = true }, color = Ink.Raised, ink = Ink.Paper, height = 44.dp, corner = 12.dp, size = 13, weight = 600, enabled = model.library.titles.isNotEmpty())
        SpeedReport(model)
    }
    Group("GOOGLE DRIVE") {
        if (model.signedIn) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { DriveMark(20.dp); Column(Modifier.weight(1f)) { Label(model.rootPath ?: "Connected", 14, 600, maxLines = 1); Label(syncText(model), 12, color = Ink.Muted, tabular = true) } }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledButton("Change folder", { model.open(Screen.Folders) }, color = Ink.Raised, ink = Ink.Paper, height = 44.dp, corner = 12.dp, size = 13, weight = 600)
                FilledButton("Disconnect", { model.signOut() }, color = Ink.Raised, ink = Ink.Hot, height = 44.dp, corner = 12.dp, size = 13, weight = 600)
            }
            Note("Reading positions and bookmarks sync between your devices through a small hidden file in your Drive.")
        } else { Note("Connect Drive to stream your comics and pick up where you left off on any device."); FilledButton("Connect Google Drive", { model.connect() }, color = Ink.Paper, height = 48.dp, size = 15) { DriveMark(20.dp) } }
    }
} }

@Composable
private fun Group(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Label(title, 12, 700, Ink.Accent, tracking = 1.2f)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.Surface).padding(14.dp), Arrangement.spacedBy(14.dp)) { content() }
}

@Composable
private fun Setting(name: String, control: @Composable () -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Label(name, 14, 600, modifier = Modifier.weight(1f)); control() }

@Composable private fun Note(text: String) = Label(text, 12, color = Ink.Muted, lineHeight = 1.5f)
