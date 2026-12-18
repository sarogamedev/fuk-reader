package app.fukreader.ui.series

import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.library.Title
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Ask
import app.fukreader.ui.app.Picking
import app.fukreader.ui.app.hero
import app.fukreader.ui.design.*
import app.fukreader.ui.library.Cover
import app.fukreader.ui.library.coverText
import app.fukreader.ui.motion.Motion
import kotlin.time.Instant

@Composable
fun SeriesScreen(model: AppModel, titleId: String, wide: Boolean, top: Dp, bottom: Dp) {
    // Keep showing the title while it animates away after being removed.
    var last by remember { mutableStateOf<Title?>(null) }
    val title = model.library.title(titleId)?.also { last = it } ?: last ?: return
    if (model.library.title(titleId) == null) androidx.compose.runtime.LaunchedEffect(Unit) { if (model.screen == app.fukreader.ui.app.Screen.Series(titleId)) model.back() }
    var newest by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(title.next.id) { model.engine.comics.prepare(title.next) }
    val shown = app.fukreader.ui.motion.rampUp(title.issues.size * 2)
    // The series in this folder, each with the issues that lie here.
    val groups = remember(model.library, title) { if (title.isSeries) emptyList() else { val here = title.issues.mapTo(HashSet()) { it.id }; model.library.series.mapNotNull { s -> s.issues.filter { it.id in here }.ifEmpty { null }?.let { s.copy(issues = it) } } } }
    val together = groups.size > 1 && model.bySeriesInside
    val issues: List<Any> = remember(title, groups, together, newest, shown) {
        fun List<Issue>.turned() = if (newest) reversed() else this
        (if (together) groups.flatMap { listOf<Any>(it) + it.issues.turned() } else title.issues.turned()).take(shown)
    }
    val switch: (@Composable (Modifier) -> Unit)? = if (groups.size < 2) null else { m -> Segments(listOf(false, true), model.bySeriesInside, { if (it) "By series" else "Reading order" }, { model.bySeriesInside = it }, m) }
    if (model.picking == Picking.ISSUES) androidx.compose.runtime.SideEffect { model.pickable = title.issues.map { it.id } }
    if (wide) Wide(model, title, issues, switch, newest) { newest = !newest } else Phone(model, title, issues, switch, newest, top, bottom) { newest = !newest }
}

private fun continueText(t: Title, page: Boolean): String {
    val n = t.next; val number = n.short
    return when { n.isReading -> "Continue $number" + if (page) " · p.${n.position!!.page + 1}" else ""; t.isFinished -> "Read again"; else -> "Read $number" }
}

@Composable
private fun Phone(model: AppModel, t: Title, issues: List<Any>, switch: (@Composable (Modifier) -> Unit)?, newest: Boolean, top: Dp, bottom: Dp, flip: () -> Unit) {
    val tint by animateColorAsState(model.covers.tint(t.cover), Motion.fade(400))
    var menu by remember { mutableStateOf(false) }
    val mixed = t.issues.any { it.short == it.label }; val place = remember(t) { t.issues.withIndex().associate { it.value.id to it.index + 1 } }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(tint).halftone().padding(start = 20.dp, end = 20.dp, top = top + 8.dp, bottom = 20.dp), Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                IconBox(Glyphs.Back, "Back to library", { model.back() }, background = Ink.Background); IconBox(if (menu) Glyphs.Close else Glyphs.More, "More options", { menu = !menu }, background = Ink.Background)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Bottom) {
                Cover(model.covers, t.cover, Modifier.hero("title-" + t.id, 6.dp, t.cover).shadow(14.dp, RoundedCornerShape(6.dp)).size(96.dp, 144.dp), 6.dp, coverText(t.name), 18, 9.dp, tinted = true)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Display(t.name, if (t.name.length > 22) 24 else 30, Ink.Background, lineHeight = 1f, maxLines = 3)
                    Label("${plural(t.issues.size, "issue")} · ${formatBytes(t.size)} · ${t.readCount} read", 13, 600, Ink.Background, tabular = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (t.source == SourceKind.DRIVE) DriveMark(14.dp, Ink.Background); Label(t.path, 12, 500, Ink.Background, maxLines = 1)
                    }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(menu) {
            Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), Arrangement.spacedBy(10.dp)) {
                FilledButton(if (t.isFinished) "Mark unread" else "Mark all read", { model.markRead(t.issues, !t.isFinished); menu = false }, Modifier.weight(1f), Ink.Surface, Ink.Paper, 44.dp, 12.dp, 13, 600)
                FilledButton("Remove title", { menu = false; model.ask = Ask.Titles(listOf(t)) }, Modifier.weight(1f), Ink.Surface, Ink.Hot, 44.dp, 12.dp, 13, 600)
                if (t.issues.any { it.offline != OfflineState.NONE }) FilledButton("Remove downloads", { model.removeDownload(t.issues); menu = false }, Modifier.weight(1f), Ink.Surface, Ink.Paper, 44.dp, 12.dp, 13, 600)
            }
        }
        val list = androidx.compose.foundation.lazy.rememberLazyListState(); app.fukreader.ui.app.Scrollable(model, list); CoversAhead(model, list, issues)
        LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottom + if (model.picking != null) 150.dp else 24.dp)) {
            item("go") {
                Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(10.dp)) {
                    FilledButton(continueText(t, true), { model.read(t.next, "title-" + t.id) }, Modifier.weight(1f), Ink.Paper, height = 50.dp, size = 15) { Icon(Glyphs.Play, 16.dp, Ink.Background) }
                    if (t.source == SourceKind.DRIVE) DownloadAll(model, t)
                }
            }
            model.holdings(t)?.let { h -> item("about") { About(model, t, h, Modifier.padding(top = 14.dp)) } }
            if (switch != null) item("switch") { Box(Modifier.padding(top = 16.dp)) { switch(Modifier.fillMaxWidth()) } }
            item("head") {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Label("All issues", 17, 700, modifier = Modifier.weight(1f)); SelectIssues(model); Gap(16.dp)
                    Row(Modifier.press(flip).height(32.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Label(if (newest) "Newest first" else "Issue order", 13, color = Ink.Soft); Icon(Glyphs.Sort, 14.dp, Ink.Soft) }
                }
            }
            items(issues, key = { if (it is Title) "s-" + it.id else (it as Issue).id }, contentType = { if (it is Title) "series" else "issue" }) { row ->
            if (row is Title) return@items SeriesHeader(model, row, Modifier.animateItem(placementSpec = Motion.smooth()))
            val i = row as Issue
                Column(Modifier.animateItem(placementSpec = Motion.smooth())) {
                    val choosing = model.picking == Picking.ISSUES; val on = choosing && i.id in model.picked
                    Row(Modifier.press({ if (choosing) model.pick(Picking.ISSUES, i.id) else model.read(i, "issue-" + i.id) }, i.longLabel + if (on) ", selected" else "", onHold = { model.pick(Picking.ISSUES, i.id) }).fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        if (choosing) CheckMark(on)
                        Cover(model.covers, i, Modifier.hero("issue-" + i.id, 4.dp, i).size(40.dp, 60.dp), 4.dp, i.number, 11, 4.dp, if (i.isRead) .55f else 1f, row = true)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                            Label(i.label, 15, 600, maxLines = 2, lineHeight = 1.2f)
                            // In a story arc the place in the reading order says more than the file name.
                            Label(listOfNotNull(if (mixed) "${place[i.id]} of ${t.issues.size}" else i.fileName, i.pageCount?.let { "$it pp" }, formatBytes(i.size)).joinToString(" · "), 12, color = Ink.Muted, maxLines = 1)
                        }
                        OfflineMark(model, i, hideCloud = true)
                        val (text, bg, fg) = when { i.isRead -> Triple("Read", Ink.Line, Ink.Muted); i.isReading -> Triple("${(i.fraction * 100).toInt()}%", Ink.Accent, Ink.Background); i.isNew -> Triple("NEW", Ink.Hot, Ink.Background); else -> Triple("Unread", Color.Transparent, Ink.Soft) }
                        Pill(text, bg, fg, padH = 9.dp, padV = 4.dp)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
                }
            }
        }
    }
}

@Composable
private fun CoversAhead(model: AppModel, list: androidx.compose.foundation.lazy.LazyListState, rows: List<Any>) {
    androidx.compose.runtime.LaunchedEffect(list, rows) {
        androidx.compose.runtime.snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last -> model.engine.coversAhead(rows.drop(last - 1).take(40).filterIsInstance<Issue>()) }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { model.engine.coversAhead(emptyList()) } }
}

/** Whether the whole series is here, and the facts behind it. */
@Composable
private fun About(model: AppModel, t: Title, h: app.fukreader.engine.library.Holdings, modifier: Modifier) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val num = app.fukreader.engine.library.Holdings::number
    val fact = h.fact; val asked = model.fact(t)
    androidx.compose.runtime.LaunchedEffect(t.factKey, model.lookUp) { if (model.lookUp) model.engine.facts.first(t) }
    val published = fact?.let { f -> "${f.publisher} published " + if (f.ended == null) "${plural(h.total!!, "issue")} so far, since ${f.began}" else plural(h.total!!, "issue") + " in " + if (f.ended == f.began) "${f.began}" else "${f.began}–${f.ended}" }
    val (head, body) = when {
        h.disagrees -> "${plural(h.here, "issue")} here" to "The Grand Comics Database lists only ${h.total}. This may be a different edition"
        h.complete && fact != null -> (if (fact.ended == null) "All ${h.total} issues so far are here" else if (h.total == 1) "The only issue is here" else "All ${h.total} issues are here") to published
        h.missing.isNotEmpty() && fact != null -> "Missing ${h.missingText}" to "${h.here} of ${h.total} issues are here. $published"
        h.complete -> (if (h.total == 1) "The only issue is here" else "All ${h.total} issues are here") to null
        h.missing.isNotEmpty() -> "Missing ${h.missingText}" to if (h.total != null) "${h.here} of ${h.total} issues are here" else "Gaps between ${num(h.first)} and ${num(h.last)}. The file names don't say how many were published"
        h.first > 1 -> (if (h.first == h.last) "Only ${num(h.first)} is here" else "${num(h.first)} to ${num(h.last)}, without gaps") to "Earlier issues aren't here. The file names don't say how many were published"
        else -> (if (h.first == h.last) "${num(1)} is here" else "${num(1)} to ${num(h.last)}, without gaps") to "The file names don't say how many were published"
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Surface).press({ open = !open }, "$head. ${if (open) "Hide" else "Show"} details", shape = RoundedCornerShape(14.dp)).padding(14.dp), Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            if (h.complete) Icon(Glyphs.Check, 16.dp, Ink.Green, 2.8f) else if (h.missing.isNotEmpty()) Icon(Glyphs.Warning, 16.dp, Ink.Hot)
            Label(head, 14, 700, modifier = Modifier.weight(1f), lineHeight = 1.35f); Label(if (open) "Hide" else "Details", 13, 600, Ink.Accent)
        }
        if (body != null) Label(body, 12, color = Ink.Muted, lineHeight = 1.4f)
        androidx.compose.animation.AnimatedVisibility(open) {
            Column(Modifier.padding(top = 10.dp), Arrangement.spacedBy(7.dp)) {
                val years = t.issues.mapNotNull { it.year }; val pages = t.issues.sumOf { it.pageCount ?: 0 }; val (span, folders) = t.path.split(" · ", limit = 2).let { if (it.size == 2) it[0] to it[1] else null to it[0] }
                if (fact != null) { Fact("Publisher", fact.publisher); Fact("Published", if (fact.ended == null) "${fact.began}, still running" else if (fact.ended == fact.began) "${fact.began}" else "${fact.began}–${fact.ended}"); if (fact.format.isNotBlank()) Fact("Format", fact.format.replaceFirstChar { it.uppercase() }) }
                else if (years.isNotEmpty() && span != null) Fact("Published", span)
                Fact("Issues here", "${h.here}" + (h.total?.let { " of $it" } ?: "") + if (t.issues.size != h.here) " · ${plural(t.issues.size, "file")}" else "")
                Fact("Numbers", if (h.first == h.last) num(h.first) else "${num(h.first)}–${num(h.last)}")
                if (h.missing.isNotEmpty()) Fact("Missing", h.missingText, Ink.Hot)
                Fact("Read", "${t.readCount} of ${t.issues.size}")
                if (pages > 0) Fact("Pages", "$pages" + if (t.issues.any { it.pageCount == null }) " so far" else "")
                Fact("Size", formatBytes(t.size)); Fact("Folder", folders.removePrefix("In "))
            }
        }
        // Where the numbers come from, or how to get them.
        val link = Modifier.padding(top = 6.dp)
        when {
            fact != null -> if (open) Label("Source: Grand Comics Database (CC BY-SA 4.0)", 12, 600, Ink.Accent, link.press({ model.host.openUrl(fact.url) }, "Open this series on comics.org"))
            !model.lookUp -> if (!h.complete) Label("Check with the Grand Comics Database", 13, 600, Ink.Accent, link.press({ model.lookUp = true }))
            asked == null -> Label("Looking it up…", 12, color = Ink.Muted, modifier = link)
            else -> Label("Not found in the Grand Comics Database", 12, color = Ink.Muted, modifier = link)
        }
    }
}

@Composable
private fun Fact(name: String, value: String, color: Color = Ink.Paper) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { Label(name, 13, color = Ink.Muted, modifier = Modifier.width(92.dp)); Label(value, 13, 600, color, Modifier.weight(1f), lineHeight = 1.35f, tabular = true) }

/** Starts a series within a folder. Opens the series by itself. */
@Composable
private fun SeriesHeader(model: AppModel, s: Title, modifier: Modifier) = Row(
    modifier.press({ model.open(app.fukreader.ui.app.Screen.Series(s.id)) }, "${s.name}, ${plural(s.issues.size, "issue")}").fillMaxWidth().padding(top = 22.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
) { Label(s.name, 16, 700, Ink.Accent, Modifier.weight(1f, fill = false), maxLines = 1); Label("${s.issues.size}", 13, 600, Ink.Muted, tabular = true); model.holdings(s)?.let { app.fukreader.ui.library.HoldingsLine(it, 12) }; Icon(Glyphs.Forward, 12.dp, Ink.Dim, 2.4f) }

@Composable
private fun SelectIssues(model: AppModel) = Label(if (model.picking == Picking.ISSUES) "Done" else "Select", 13, 600, Ink.Accent, Modifier.press({ if (model.picking == Picking.ISSUES) model.stopPicking() else model.pick(Picking.ISSUES) }).padding(vertical = 6.dp))

@Composable
private fun DownloadAll(model: AppModel, t: Title) {
    val left = t.issues.filter { it.offline != OfflineState.READY }; val queued = t.issues.count { it.offline == OfflineState.QUEUED }
    Box(
        Modifier.press({ if (queued > 0) model.removeDownload(t.issues.filter { it.offline == OfflineState.QUEUED }) else model.download(left) }, if (queued > 0) "Stop downloading" else "Download all issues for offline reading", shape = RoundedCornerShape(14.dp), enabled = left.isNotEmpty())
            .size(50.dp).clip(RoundedCornerShape(14.dp)).background(Ink.Surface), Alignment.Center,
    ) {
        if (queued > 0) Ring((t.issues.size - left.size + left.sumOf { (model.downloading[it.id] ?: 0f).toDouble() }.toFloat()) / t.issues.size, 22.dp)
        else Icon(if (left.isEmpty()) Glyphs.Check else Glyphs.Download, 20.dp, if (left.isEmpty()) Ink.Green else Ink.Paper)
    }
}

/** Cloud, ring, tick or warning. Tap to download or remove. */
@Composable
fun OfflineMark(model: AppModel, i: Issue, hideCloud: Boolean = false) {
    if (i.source == SourceKind.LOCAL) { if (!hideCloud) Icon(Glyphs.Check, 14.dp, Ink.Green, 2.6f); return }
    if (hideCloud && i.offline == OfflineState.NONE) return
    val (label, action) = when (i.offline) {
        OfflineState.NONE -> "In Drive only. Download" to { model.download(listOf(i)) }
        OfflineState.FAILED -> "Download failed. Try again" to { model.download(listOf(i)) }
        OfflineState.QUEUED -> "Downloading. Stop" to { model.removeDownload(listOf(i)) }
        OfflineState.READY -> "Downloaded. Remove" to { model.removeDownload(listOf(i)) }
    }
    Box(Modifier.press(action, label, shape = RoundedCornerShape(8.dp)).size(28.dp), Alignment.Center) {
        when (i.offline) {
            OfflineState.NONE -> Icon(Glyphs.Cloud, 14.dp, Ink.Dim); OfflineState.FAILED -> Icon(Glyphs.Warning, 15.dp, Ink.Hot)
            OfflineState.QUEUED -> Ring(model.downloading[i.id] ?: 0f, 15.dp); OfflineState.READY -> Icon(Glyphs.Check, 14.dp, Ink.Green, 2.6f)
        }
    }
}

// ---- Mac ----

@Composable
private fun Wide(model: AppModel, t: Title, issues: List<Any>, switch: (@Composable (Modifier) -> Unit)?, newest: Boolean, flip: () -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().height(56.dp).then(app.fukreader.ui.app.LocalWindowDrag.current).padding(horizontal = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.press({ model.back() }, "Back to all titles", shape = RoundedCornerShape(8.dp)).height(32.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Icon(Glyphs.Back, 14.dp, Ink.Muted, 2.4f); Label("All titles", 13, color = Ink.Muted) }
        Label("/", 13, color = Ink.Faint); Label(t.name, 13, 700, modifier = Modifier.weight(1f), maxLines = 1)
        SelectIssues(model); Gap(8.dp); Label("Remove title", 13, 600, Ink.Hot, Modifier.press({ model.ask = Ask.Titles(listOf(t)) }).padding(vertical = 6.dp))
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
    val mixed = t.issues.any { it.short == it.label }; val a = if (mixed) 27f else 18f; val c = if (mixed) 17f else 26f
    val list = androidx.compose.foundation.lazy.rememberLazyListState(); app.fukreader.ui.app.Scrollable(model, list); CoversAhead(model, list, issues)
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(24.dp, 24.dp, 24.dp, if (model.picking != null) 150.dp else 24.dp)) {
        item("head") {
            Row(Modifier.padding(bottom = 20.dp), Arrangement.spacedBy(24.dp), Alignment.Bottom) {
                Cover(model.covers, t.cover, Modifier.hero("title-" + t.id, 8.dp, t.cover).shadow(16.dp, RoundedCornerShape(8.dp)).size(128.dp, 192.dp), 8.dp, coverText(t.name), 24, 12.dp, tinted = true)
                Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
                    Label(if (t.source == SourceKind.DRIVE) "TITLE · GOOGLE DRIVE" else "TITLE · ${model.host.deviceName.uppercase()}", 12, 700, Ink.Accent, tracking = 1f)
                    Display(t.name, if (t.name.length > 20) 30 else 44, lineHeight = 1f, maxLines = 3)
                    Label("${plural(t.issues.size, "issue")} · ${formatBytes(t.size)} · ${t.readCount} read" + if (t.newCount > 0) " · ${t.newCount} new since last sync" else "", 14, color = Ink.Body, tabular = true)
                    Label(t.path, 12, color = Ink.Dim, maxLines = 1)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledButton(continueText(t, false), { model.read(t.next, "title-" + t.id) }, height = 40.dp, corner = 10.dp, size = 14) { Icon(Glyphs.Play, 14.dp, Ink.Background) }
                    if (t.source == SourceKind.DRIVE) {
                        val left = t.issues.filter { it.offline != OfflineState.READY }; val busy = t.issues.filter { it.offline == OfflineState.QUEUED }
                        FilledButton(if (busy.isNotEmpty()) "Stop" else if (left.isEmpty()) "Downloaded" else "Download all", { if (busy.isNotEmpty()) model.removeDownload(busy) else model.download(left) }, color = Ink.Surface, ink = Ink.Paper, height = 40.dp, corner = 10.dp, size = 14, weight = 600, pad = 16.dp) {
                            if (busy.isNotEmpty()) Ring((t.issues.size - left.size + left.sumOf { (model.downloading[it.id] ?: 0f).toDouble() }.toFloat()) / t.issues.size, 14.dp) else Icon(if (left.isEmpty()) Glyphs.Check else Glyphs.Download, 14.dp, if (left.isEmpty()) Ink.Green else Ink.Paper)
                        }
                    }
                    FilledButton(if (t.isFinished) "Mark unread" else "Mark all read", { model.markRead(t.issues, !t.isFinished) }, color = Ink.Surface, ink = Ink.Paper, height = 40.dp, corner = 10.dp, size = 14, weight = 600, pad = 16.dp)
                }
            }
        }
        model.holdings(t)?.let { h -> item("about") { About(model, t, h, Modifier.padding(bottom = 18.dp).widthIn(max = 640.dp)) } }
        if (switch != null) item("switch") { Box(Modifier.padding(bottom = 14.dp)) { switch(Modifier.width(280.dp)) } }
        item("columns") {
            Cells(34.dp) {
                Row(Modifier.weight(a).press(flip), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Head("ISSUE"); Icon(Glyphs.Sort, 11.dp, if (newest) Ink.Accent else Ink.Dim) }
                Head("FILE", c); Head("PAGES", 8f, TextAlign.End); Head("SIZE", 10f, TextAlign.End); Head("ADDED", 11f); Head("PROGRESS", 19f); Head("OFFLINE", 8f, TextAlign.Center)
            }
        }
        items(issues, key = { if (it is Title) "s-" + it.id else (it as Issue).id }, contentType = { if (it is Title) "series" else "issue" }) { row ->
            if (row is Title) return@items SeriesHeader(model, row, Modifier.animateItem(placementSpec = Motion.smooth()))
            val i = row as Issue
            val choosing = model.picking == Picking.ISSUES; val on = choosing && i.id in model.picked
            Cells(44.dp, Modifier.animateItem(placementSpec = Motion.smooth()).press({ if (choosing) model.pick(Picking.ISSUES, i.id) else model.read(i, "issue-" + i.id) }, i.longLabel + if (on) ", selected" else "", shape = RoundedCornerShape(6.dp), onHold = { model.pick(Picking.ISSUES, i.id) }).rowHover(i.isReading || on)) {
                Row(Modifier.weight(a), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    if (choosing) CheckMark(on)
                    Cover(model.covers, i, Modifier.hero("issue-" + i.id, 3.dp, i).size(24.dp, 36.dp), 3.dp, dim = if (i.isRead) .55f else 1f, row = true); Label(i.label, 13, 600, maxLines = 1)
                }
                Label(i.fileName, 13, 500, Ink.Muted, Modifier.weight(c), maxLines = 1); Label(i.pageCount?.toString() ?: "–", 13, 500, modifier = Modifier.weight(8f), align = TextAlign.End, tabular = true)
                Label(formatBytes(i.size), 13, 500, Ink.Muted, Modifier.weight(10f), align = TextAlign.End, tabular = true); Label(shortDate(i.added), 13, 500, Ink.Muted, Modifier.weight(11f), maxLines = 1)
                Row(Modifier.weight(19f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    when {
                        i.isReading -> { ProgressLine(i.fraction, Modifier.width(60.dp)); Label("p.${i.position!!.page + 1} / ${i.position!!.count}", 13, 700, Ink.Accent, tabular = true, maxLines = 1) }
                        i.isRead -> Label("Read", 13, 500, Ink.Dim); i.isNew -> Pill("NEW", Ink.Hot, Ink.Background, 10); else -> Label("Unread", 13, 500, Ink.Soft)
                    }
                }
                Box(Modifier.weight(8f), Alignment.Center) { OfflineMark(model, i) }
            }
        }
    }
}

@Composable
private fun Modifier.rowHover(active: Boolean): Modifier {
    var over by remember { mutableStateOf(false) }
    val bg by animateColorAsState(if (active) Ink.RowActive else if (over) Ink.Bar else Ink.Background, Motion.fade(120))
    return this.background(bg).then(Modifier.pointerHover { over = it })
}

private fun Modifier.pointerHover(on: (Boolean) -> Unit) = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) when (awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).type) {
            androidx.compose.ui.input.pointer.PointerEventType.Enter -> on(true); androidx.compose.ui.input.pointer.PointerEventType.Exit -> on(false); else -> Unit
        }
    }
}

@Composable
private fun Cells(height: Dp, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Column {
    Row(modifier.fillMaxWidth().height(height).padding(horizontal = 12.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically, content); Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
}

@Composable private fun Head(text: String) = Label(text, 11, 700, Ink.Dim, tracking = .8f, maxLines = 1)
@Composable private fun RowScope.Head(text: String, weight: Float, align: TextAlign = TextAlign.Start) = Label(text, 11, 700, Ink.Dim, Modifier.weight(weight), tracking = .8f, maxLines = 1, align = align)

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private fun shortDate(ms: Long): String {
    val s = Instant.fromEpochMilliseconds(ms).toString(); val year = s.take(4); val now = kotlin.time.Clock.System.now().toString().take(4)
    return MONTHS[s.substring(5, 7).toInt() - 1] + " " + s.substring(8, 10).trimStart('0') + if (year != now) ", $year" else ""
}
