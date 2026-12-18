package app.fukreader.ui.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SourceKind
import app.fukreader.ui.design.*
import app.fukreader.ui.library.SpinningDrive
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion

/** A card over a dimmed screen: from the bottom on a phone, in the middle on the Mac. */
@Composable
fun Sheet(open: Boolean, wide: Boolean, bottom: Dp, onClose: () -> Unit, content: @Composable () -> Unit) {
    val still = LocalReduceMotion.current
    AnimatedVisibility(open, Modifier.fillMaxSize(), fadeIn(Motion.fade(160)), fadeOut(Motion.fade(160))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .62f)).pointerInput(Unit) { detectTapGestures { onClose() } }, if (wide) Alignment.Center else Alignment.BottomCenter) {
            val shape = if (wide) RoundedCornerShape(20.dp) else RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            Column(
                Modifier.then(if (still) Modifier else Modifier.animateEnterExit(slideInVertically(Motion.snappy()) { if (wide) it / 8 else it }, slideOutVertically(Motion.smooth()) { if (wide) it / 12 else it }))
                    .pointerInput(Unit) { detectTapGestures { } }.widthIn(max = if (wide) 480.dp else 640.dp).fillMaxWidth().clip(shape).background(Ink.Sidebar).padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = if (wide) 20.dp else bottom + 18.dp),
                Arrangement.spacedBy(16.dp),
            ) { content() }
        }
    }
}

/** Adds folders, files or Drive. Stays open, so several folders can be added one after another. */
@Composable
fun AddSheet(model: AppModel, wide: Boolean, bottom: Dp) = Sheet(model.adding, wide, bottom, { model.adding = false }) {
    val folders by remember { model.engine.store.folders }.collectAsState(emptyList())
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Display("Add comics", 24); IconBox(Glyphs.Close, "Close", { model.adding = false }, size = 36.dp, icon = 14.dp, background = Ink.Raised) }
    if (folders.isNotEmpty()) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Raised).heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        folders.forEach { f ->
            val titles = model.library.titles.filter { t -> t.issues.any { it.root == f.location } }
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(Glyphs.Folder, 18.dp, Ink.Accent)
                Column(Modifier.weight(1f)) { Label(f.name, 14, 600, maxLines = 1); Label("${plural(titles.size, "title")} · ${plural(titles.sumOf { it.issues.size }, "issue")}", 12, color = Ink.Muted, tabular = true) }
                Box(Modifier.press({ model.ask = Ask.Titles(titles) }, "Remove ${f.name}").size(40.dp), Alignment.Center) { Icon(Glyphs.Close, 13.dp, Ink.Muted) }
            }
        }
    }
    val busy = model.importing
    Choice(if (folders.isEmpty()) "Add a folder" else "Add another folder", "Each folder becomes a title. New issues in it show up by themselves.", busy, { if (busy) SpinningDots() else Icon(Glyphs.Folder, 20.dp, Ink.Background) }, true) { model.addFolders() }
    Choice("Add single files", ".cbz and .cbr", busy, { Icon(Glyphs.Plus, 20.dp, Ink.Paper) }, false) { model.openLocal() }
    Choice(if (model.signedIn) "Google Drive folder" else "Connect Google Drive", if (model.signedIn) model.rootPath ?: "Choose a folder" else "Stream your comics without filling up ${model.host.deviceName}", false, { DriveMark(20.dp) }, false) { model.adding = false; model.connect() }
}

@Composable
private fun SpinningDots() = SpinningDrive(true, 18.dp)

@Composable
private fun Choice(title: String, text: String, busy: Boolean, icon: @Composable () -> Unit, strong: Boolean, onClick: () -> Unit) = Row(
    Modifier.press(onClick, title, shape = RoundedCornerShape(14.dp), enabled = !busy).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (strong) Ink.Accent else Ink.Raised).padding(14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(24.dp), Alignment.Center) { icon() }
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Label(title, 15, 700, if (strong) Ink.Background else Ink.Paper, maxLines = 1); Label(text, 12, if (strong) 500 else 400, if (strong) Ink.Background else Ink.Muted) }
}

/** Asks once before anything leaves the shelf, and says what happens to the files. */
@Composable
fun AskSheet(model: AppModel, wide: Boolean, bottom: Dp) {
    val last = remember { arrayOfNulls<Ask>(1) }; model.ask?.let { last[0] = it }
    Sheet(model.ask != null, wide, bottom, { model.ask = null }) {
        val ask = last[0] ?: return@Sheet
        val issues = ask.all; val drive = issues.any { it.source == SourceKind.DRIVE }; val local = issues.any { it.source == SourceKind.LOCAL }
        Display(when (ask) { is Ask.Titles -> if (ask.titles.size == 1) "Remove “${ask.titles[0].name}”?" else "Remove ${ask.titles.size} titles?"; is Ask.Issues -> if (issues.size == 1) "Remove “${issues[0].longLabel}”?" else "Remove ${issues.size} issues?" }, 22, maxLines = 3)
        Label(
            (if (ask is Ask.Titles) "${plural(issues.size, "issue")} will leave your shelf. " else "") + "Your comic files are not deleted: they stay " + (if (drive && local) "where they are" else if (drive) "in Google Drive" else "on ${model.host.deviceName}") + "." +
                if (issues.any { it.offline == OfflineState.READY }) " Offline copies are removed." else "", 14, color = Ink.Body, lineHeight = 1.5f,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledButton("Keep", { model.ask = null }, Modifier.weight(1f), Ink.Raised, Ink.Paper, 50.dp, 14.dp, 15, 600); FilledButton("Remove", { model.remove(ask) }, Modifier.weight(1f), Ink.Hot, height = 50.dp, size = 15)
        }
    }
}

/** What can be done with everything that is ticked. */
@Composable
fun PickBar(model: AppModel, wide: Boolean, bottom: Dp, modifier: Modifier) = AnimatedVisibility(model.picking != null, modifier, slideInVertically(Motion.snappy()) { it } + fadeIn(), slideOutVertically(Motion.smooth()) { it } + fadeOut()) {
    val kind = remember { arrayOf(Picking.TITLES) }; model.picking?.let { kind[0] = it }
    val titles = model.pickedTitles; val issues = model.pickedIssues; val n = model.picked.size; val any = n > 0
    val shape = if (wide) RoundedCornerShape(18.dp) else RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    Column(
        Modifier.then(if (wide) Modifier.padding(bottom = 22.dp).widthIn(max = 620.dp) else Modifier).fillMaxWidth().clip(shape).background(Ink.Raised).pointerInput(Unit) { detectTapGestures { } }.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = if (wide) 14.dp else bottom + 12.dp), Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            IconBox(Glyphs.Close, "Stop selecting", { model.stopPicking() }, size = 40.dp, icon = 14.dp, background = Ink.Selected)
            Label(if (any) "$n selected" else "Tap to select", 15, 700, modifier = Modifier.weight(1f).padding(start = 4.dp), tabular = true)
            val all = model.pickable.isNotEmpty() && model.picked.containsAll(model.pickable)
            FilledButton(if (all) "Select none" else "Select all", { model.pickAll(!all) }, color = Ink.Selected, ink = Ink.Paper, height = 40.dp, corner = 12.dp, size = 13, weight = 600)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable fun Act(text: String, hot: Boolean = false, onClick: () -> Unit) = FilledButton(text, onClick, Modifier.weight(1f), if (hot) Ink.Hot else Ink.Selected, if (hot) Ink.Background else Ink.Paper, 46.dp, 12.dp, 13, if (hot) 700 else 600, any, 6.dp)
            if (kind[0] == Picking.DOWNLOADS) Act("Remove downloads", true) { model.removeDownload(issues); model.stopPicking() }
            else {
                val read = any && issues.all { it.isRead }
                Act(if (read) "Mark unread" else "Mark read") { model.markRead(issues, !read); model.stopPicking() }
                if (issues.any { it.source == SourceKind.DRIVE && it.offline == OfflineState.NONE }) Act("Download") { model.download(issues); model.stopPicking() }
                Act("Remove", true) { model.ask = if (kind[0] == Picking.TITLES) Ask.Titles(titles) else Ask.Issues(issues) }
            }
        }
    }
}
