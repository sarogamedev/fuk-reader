package app.fukreader.ui.library

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.SyncStatus
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.library.Title
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Filter
import app.fukreader.ui.app.LocalWindowDrag
import app.fukreader.ui.app.Picking
import app.fukreader.ui.app.Screen
import app.fukreader.ui.app.Sort
import app.fukreader.ui.app.ago
import app.fukreader.ui.app.hero
import app.fukreader.ui.design.*
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.time.Clock

/** The shelf. [wide] is the Mac layout; the other is the phone's. */
@Composable
fun LibraryScreen(model: AppModel, initial: Filter, wide: Boolean, onlyLocal: Boolean = false, top: Dp = 0.dp, bottom: Dp = 0.dp) {
    var filter by remember(initial) { mutableStateOf(initial) }
    val shelf = model.shelf
    val source = remember(shelf, onlyLocal) { if (onlyLocal) shelf.filter { it.source == SourceKind.LOCAL } else shelf }
    val q = model.query.trim()
    val running = source.filter(model::ongoing).mapTo(HashSet()) { it.id }
    val titles = remember(source, filter, q, running, model.sort) {
        source.filter { model.keeps(filter, it) && (q.isEmpty() || it.name.contains(q, true)) }.let { l ->
            when (model.sort) { Sort.ADDED -> l.sortedByDescending { it.added }; Sort.READ -> l.sortedByDescending { it.lastRead }; Sort.NAME -> l.sortedBy { it.name.lowercase() } }
        }
    }
    val hits = remember(source, q) { if (q.length < 2) emptyList() else source.flatMap { it.issues }.filter { it.longLabel.contains(q, true) || it.fileName.contains(q, true) }.take(40) }
    val reading = model.library.continueReading.filter { !onlyLocal || it.source == SourceKind.LOCAL }
    val plain = filter == Filter.ALL && q.isEmpty()
    val deal = remember { !model.dealt }
    LaunchedEffect(titles.isNotEmpty()) { if (titles.isNotEmpty()) { snapshotFlow { model.splash }.first { it == null }; delay(900); model.dealt = true } }

    val side = if (wide) 24.dp else 20.dp
    if (model.picking == Picking.TITLES) androidx.compose.runtime.SideEffect { model.pickable = titles.map { it.id } }
    val low = bottom + if (model.picking != null) 120.dp else 0.dp
    Column(Modifier.fillMaxSize()) {
        if (wide) WideBar(model, if (onlyLocal) "On ${model.host.deviceName}" else when (filter) { Filter.ALL -> "All titles"; else -> filter.label }, onlyLocal)
        LazyVerticalGrid(
            if (wide) GridCells.Adaptive(146.dp) else GridCells.Fixed(3), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(side, if (wide) 24.dp else top + 12.dp, side, low + 24.dp),
            horizontalArrangement = Arrangement.spacedBy(if (wide) 20.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (wide) 24.dp else 16.dp),
        ) {
            if (!wide) full("head") { PhoneHead(model, filter, source, { filter = it }) }
            if (plain && reading.isNotEmpty()) full("continue") { if (wide) ContinueRow(model, reading.take(3)) else ContinueCard(model, reading.first(), "cont-") }
            if (titles.isNotEmpty()) full("count") { TitlesHeading(model, titles.size, wide, onlyLocal) }
            itemsIndexed(titles, key = { _, t -> "t-" + t.id }, contentType = { _, _ -> "title" }) { i, t ->
                TitleTile(model, t, wide, Modifier.animateItem(Motion.fade(), Motion.smooth(), Motion.fade(120)).then(if (deal) Modifier.dealt(i, model) else Modifier))
            }
            if (hits.isNotEmpty()) {
                full("hits") { Label("Issues", if (wide) 18 else 17, 700) }
                items(hits, key = { "h-" + it.id }, span = { GridItemSpan(maxLineSpan) }) { IssueHit(model, it) }
            }
            if (titles.isEmpty() && hits.isEmpty()) full("none") { EmptyShelf(model, filter, q, source.isEmpty()) }
            if (wide && plain && model.library.fresh.isNotEmpty() && !onlyLocal) {
                full("new") { Label("NEW IN DRIVE · LAST SYNC", 13, 700, Ink.Muted, tracking = 1f) }
                full("newrow") { FreshRow(model, model.library.fresh) }
            }
        }
    }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }) { content() }

/** Covers are dealt onto the shelf one after another, the first time it is shown. */
@Composable
private fun Modifier.dealt(i: Int, model: AppModel): Modifier {
    if (LocalReduceMotion.current) return this
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { snapshotFlow { model.splash }.first { it == null }; delay(40L * i.coerceAtMost(14)); t.animateTo(1f, Motion.drift()) }
    return graphicsLayer { alpha = (t.value * 2).coerceIn(0f, 1f); translationY = (1 - t.value) * 90.dp.toPx(); rotationZ = (1 - t.value) * if (i % 2 == 0) -9f else 8f; val k = .86f + .14f * t.value; scaleX = k; scaleY = k }
}

@Composable
private fun PhoneHead(model: AppModel, filter: Filter, source: List<Title>, onFilter: (Filter) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Display("Library", 32, modifier = Modifier.weight(1f), lineHeight = 1.2f, maxLines = 1); if (model.rootPath != null) SyncPill(model)
        IconBox(Glyphs.Plus, "Add comics", { model.adding = true }, size = 36.dp, corner = 18.dp, icon = 16.dp)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SearchField(model.query, { model.query = it }, Modifier.weight(1f))
        IconBox(Glyphs.Filter, "Sort: ${model.sort.label}", { model.sort = Sort.entries[(model.sort.ordinal + 1) % Sort.entries.size] }, size = 48.dp, corner = 14.dp, icon = 18.dp, border = Ink.Selected)
    }
    Row(
        Modifier.layout { m, c -> val extra = 40.dp.roundToPx(); val p = m.measure(c.copy(maxWidth = c.maxWidth + extra, minWidth = c.maxWidth + extra)); layout(c.maxWidth, p.height) { p.place(-extra / 2, 0) } }
            .horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), Arrangement.spacedBy(8.dp),
    ) { Filter.entries.forEach { f -> val n = source.count { model.keeps(f, it) }; if (f != Filter.ONGOING || n > 0 || f == filter) FilterChip(f.label, n, f == filter) { onFilter(f) } } }
}

@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(Unit) { while (isActive) { delay(20_000); now = Clock.System.now().toEpochMilliseconds() } }
    return now
}

@Composable
fun syncText(model: AppModel): String {
    val now = rememberNow()
    return when (val s = model.sync) {
        SyncStatus.Running -> "Syncing…"
        is SyncStatus.Failed -> if (s.signIn) "Sign in again" else "Sync failed"
        SyncStatus.Idle -> if (!model.signedIn) "Not connected" else model.lastSync?.let { "Synced " + ago(it, maxOf(now, it)) } ?: "Sync"
    }
}

@Composable
private fun SyncPill(model: AppModel) {
    val failed = model.sync as? SyncStatus.Failed
    Row(
        Modifier.press({ if (failed != null) { model.notice = failed.message; if (failed.signIn) model.connect { model.syncNow() } else model.syncNow() } else model.syncNow() }, "Sync with Google Drive", shape = CircleShape)
            .height(36.dp).clip(CircleShape).background(Ink.Surface).padding(horizontal = 12.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) { SpinningDrive(model.sync == SyncStatus.Running, 16.dp); Label(syncText(model), 12, color = if (failed != null) Ink.Hot else Ink.Soft, maxLines = 1, tabular = true) }
}

@Composable
fun SpinningDrive(on: Boolean, width: Dp) {
    val still = LocalReduceMotion.current
    val turn = remember { Animatable(0f) }
    LaunchedEffect(on) { if (on && !still) while (isActive) { turn.animateTo(turn.value + 120f, Motion.smooth()); delay(90) } else turn.animateTo(kotlin.math.ceil(turn.value / 120f) * 120f, Motion.smooth()) }
    DriveMark(width, modifier = Modifier.graphicsLayer { rotationZ = turn.value })
}

@Composable
private fun ContinueCard(model: AppModel, i: Issue, hero: String) {
    val p = i.position!!
    Row(
        Modifier.press({ model.read(i, hero + i.id) }, "Continue ${i.longLabel}", shape = RoundedCornerShape(16.dp)).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.Surface).padding(12.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Cover(model.covers, i, Modifier.hero(hero + i.id, 6.dp, i).size(54.dp, 80.dp), 6.dp, coverText(i.titleName), 10, 5.dp, row = true)
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            Label("CONTINUE READING", 11, 700, Ink.Accent, tracking = 1.2f); Label(i.longLabel, 16, 700, maxLines = 1)
            val left = p.count - p.page - 1
            Label("Page ${p.page + 1} of ${p.count} · ${plural(left, "page")} left", 12, color = Ink.Muted, maxLines = 1, tabular = true); ProgressLine(i.fraction)
        }
        Box(Modifier.size(44.dp).clip(CircleShape).background(Ink.Accent), Alignment.Center) { Icon(Glyphs.Play, 18.dp, Ink.Background) }
    }
}

@Composable
private fun ContinueRow(model: AppModel, issues: List<Issue>) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Label("CONTINUE READING", 13, 700, Ink.Accent, tracking = 1f)
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        issues.forEach { i ->
            Row(
                Modifier.weight(1f).press({ model.read(i, "cont-" + i.id) }, "Continue ${i.longLabel}", lift = 1.015f).clip(RoundedCornerShape(12.dp)).background(Ink.Surface).padding(12.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Cover(model.covers, i, Modifier.hero("cont-" + i.id, 5.dp, i).size(52.dp, 78.dp), 5.dp, row = true)
                Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                    Label(i.longLabel, 14, 700, maxLines = 1); Label("Page ${i.position!!.page + 1} of ${i.position!!.count}", 12, color = Ink.Muted, tabular = true); ProgressLine(i.fraction)
                }
            }
        }
        repeat(3 - issues.size) { Box(Modifier.weight(1f)) }
    }
}

@Composable
private fun TitlesHeading(model: AppModel, count: Int, wide: Boolean, onlyLocal: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (!wide) ShelfSwitch(model, Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, if (wide) Alignment.CenterVertically else Alignment.Bottom) { HeadingRow(model, count, wide, onlyLocal) }
}

/** Folders as they are on disk or Drive, or every comic with its issues together. */
@Composable
private fun ShelfSwitch(model: AppModel, modifier: Modifier) = Segments(listOf(false, true), model.bySeries, { if (it) "By series" else "By folder" }, { if (it != model.bySeries) { model.stopPicking(); model.bySeries = it } }, modifier)

@Composable
private fun androidx.compose.foundation.layout.RowScope.HeadingRow(model: AppModel, count: Int, wide: Boolean, onlyLocal: Boolean) {
    Row {
        Label(if (model.bySeries) "Series " else "Titles ", if (wide) 18 else 17, 700)
        Label(if (wide) (if (onlyLocal) "· on ${model.host.deviceName}" else if (model.signedIn) "· from Google Drive" else "· $count") else "· $count", if (wide) 18 else 17, 500, Ink.Muted)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (wide) ShelfSwitch(model, Modifier.width(220.dp)) else Label(model.sort.label, 13, color = Ink.Muted)
        Label(if (model.picking == Picking.TITLES) "Done" else "Select", 13, 600, Ink.Accent, Modifier.press({ if (model.picking == Picking.TITLES) model.stopPicking() else model.pick(Picking.TITLES) }).padding(vertical = 4.dp))
    }
}

@Composable
private fun TitleTile(model: AppModel, t: Title, wide: Boolean, modifier: Modifier) {
    val corner = if (wide) 8.dp else 6.dp
    val choosing = model.picking == Picking.TITLES; val on = choosing && t.id in model.picked
    Column(modifier.press({ if (choosing) model.pick(Picking.TITLES, t.id) else model.open(Screen.Series(t.id)) }, "${t.name}, ${plural(t.issues.size, "issue")}" + if (on) ", selected" else "", shape = RoundedCornerShape(corner), onHold = { model.pick(Picking.TITLES, t.id) }), Arrangement.spacedBy(if (wide) 8.dp else 6.dp)) {
        Box(Modifier.leaning(corner)) {
            Cover(
                model.covers, t.cover, Modifier.hero("title-" + t.id, corner, t.cover).then(if (wide) Modifier.shadow(12.dp, RoundedCornerShape(corner)) else Modifier).fillMaxWidth().aspectRatio(2f / 3f),
                corner, coverText(t.name), if (wide) 19 else 13, if (wide) 10.dp else 7.dp, tinted = true,
            )
            PickMark(choosing, on, corner, Modifier.matchParentSize())
            if (t.newCount > 0 && !choosing) StampBadge("${t.newCount} new", wide, Modifier.align(Alignment.TopEnd).padding(if (wide) 8.dp else 6.dp))
        }
        ProgressLine(t.readCount / t.issues.size.toFloat(), height = 3.dp, color = Ink.Paper)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(t.name, if (wide) 14 else 13, 600, maxLines = 2, lineHeight = 1.2f)
            Label(plural(t.issues.size, "issue") + if (t.isFinished) " · done" else " · ${t.readCount} read", if (wide) 12 else 11, color = Ink.Muted, maxLines = 1, tabular = true)
            model.holdings(t)?.let { HoldingsLine(it, if (wide) 12 else 11) }
        }
    }
}

/** The tick and outline on a cover while selecting. */
@Composable
fun PickMark(choosing: Boolean, on: Boolean, corner: Dp, modifier: Modifier) {
    val k by androidx.compose.animation.core.animateFloatAsState(if (choosing) 1f else 0f, Motion.snappy())
    if (k < .01f) return
    val veil by androidx.compose.animation.core.animateFloatAsState(if (on) 0f else .45f, Motion.fade(120)); val shape = RoundedCornerShape(corner)
    Box(modifier.graphicsLayer { alpha = k.coerceIn(0f, 1f) }.clip(shape).background(Ink.Background.copy(alpha = veil)).then(if (on) Modifier.border(3.dp, Ink.Accent, shape) else Modifier)) {
        Box(Modifier.align(Alignment.TopStart).padding(7.dp).graphicsLayer { scaleX = k; scaleY = k }.clip(RoundedCornerShape(7.dp)).background(Ink.Background.copy(alpha = .7f))) { CheckMark(on) }
    }
}

/** NEW badges land like a rubber stamp. */
@Composable
fun StampBadge(text: String, wide: Boolean, modifier: Modifier = Modifier) {
    val still = LocalReduceMotion.current; val t = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(text) { if (!still) { t.snapTo(0f); delay(260); t.animateTo(1f, Motion.stamp()) } }
    Pill(text, Ink.Background, Ink.Paper, if (wide) 11 else 10, modifier.graphicsLayer { val k = 2.1f - 1.1f * t.value; scaleX = k; scaleY = k; rotationZ = (1 - t.value) * -22f; alpha = (t.value * 3).coerceIn(0f, 1f) }, padV = if (wide) 3.dp else 2.dp)
}

@Composable
private fun IssueHit(model: AppModel, i: Issue) = Row(
    Modifier.press({ model.read(i, "hit-" + i.id) }, i.longLabel).fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Cover(model.covers, i, Modifier.hero("hit-" + i.id, 4.dp, i).size(40.dp, 60.dp), 4.dp, row = true)
    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Label(i.longLabel, 15, 600, maxLines = 1); Label(i.fileName, 12, color = Ink.Muted, maxLines = 1) }
}

@Composable
private fun FreshRow(model: AppModel, fresh: List<Issue>) {
    // A whole new folder shows as one card, as on the canvas.
    val cards = remember(fresh) {
        fresh.groupBy { it.titleId }.values.flatMap { g -> if (g.size > 3) listOf(Triple(g.first(), "${g.first().titleName} (${g.size})", "Whole folder added · ${formatBytes(g.sumOf { it.size })}")) else g.map { Triple(it, it.longLabel, it.fileName + (it.pageCount?.let { n -> " · $n pp" } ?: "")) } }.take(8)
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        cards.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { (i, name, detail) ->
                    Row(
                        Modifier.weight(1f).press({ model.open(Screen.Series(i.titleId)) }, name, lift = 1.015f).border(1.dp, Ink.Line, RoundedCornerShape(12.dp)).padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Cover(model.covers, i, Modifier.size(36.dp, 54.dp), 4.dp, row = true)
                        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Label(name, 13, 600, maxLines = 1); Label(detail, 12, color = Ink.Muted, maxLines = 1) }
                        Pill("NEW", Ink.Hot, Ink.Background, 10)
                    }
                }
                repeat(4 - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EmptyShelf(model: AppModel, filter: Filter, query: String, bare: Boolean) = Column(
    Modifier.fillMaxWidth().padding(vertical = 64.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
) {
    val syncing = model.sync == SyncStatus.Running
    val (head, body) = when {
        query.isNotEmpty() -> "Nothing called “$query”" to "Check the spelling, or search for part of a title."
        bare && syncing -> "Reading your folder…" to "Titles appear here as soon as the first scan is done."
        bare -> "No comics here yet" to "Add folders or files from ${model.host.deviceName}, or connect Google Drive."
        filter == Filter.READING -> "Nothing on the go" to "Open any issue and it will wait for you here."
        filter == Filter.ONGOING -> "No ongoing series" to "Comics that are still being published show up here, when the shelf is sorted by series."
        filter == Filter.FINISHED -> "No finished titles yet" to "A title moves here once every issue is read."
        else -> "All caught up" to "You have started every title on your shelf."
    }
    Display(head, 22, align = androidx.compose.ui.text.style.TextAlign.Center); Label(body, 14, color = Ink.Body, align = androidx.compose.ui.text.style.TextAlign.Center)
    if (bare && !syncing && query.isEmpty()) {
        FilledButton("Add comics", { model.adding = true }, height = 48.dp, size = 15)
    }
}

@Composable
private fun WideBar(model: AppModel, title: String, onlyLocal: Boolean) = Column {
    Row(Modifier.fillMaxWidth().height(56.dp).then(LocalWindowDrag.current).padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Label(title, 15, 700, modifier = Modifier.weight(1f), maxLines = 1)
        SearchField(model.query, { model.query = it }, Modifier.width(280.dp).then(model.searchFocus), 32.dp, 8.dp, 13, outlined = false) {
            Box(Modifier.border(1.dp, Ink.Outline, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp)) { Label(model.host.searchKeys, 11, color = Ink.Muted) }
        }
        Box(Modifier.press({ model.sort = Sort.entries[(model.sort.ordinal + 1) % Sort.entries.size] }, shape = RoundedCornerShape(8.dp)).height(32.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Surface).padding(horizontal = 12.dp), Alignment.Center) { Label("Sort: ${model.sort.label}", 13, color = Ink.Soft, maxLines = 1) }
        if (onlyLocal) FilledButton("Add comics…", { model.adding = true }, height = 32.dp, corner = 8.dp, size = 13, pad = 14.dp)
        else FilledButton(if (model.signedIn) "Sync Drive" else "Connect Drive", { if (model.signedIn) model.syncNow() else model.connect() }, height = 32.dp, corner = 8.dp, size = 13, pad = 14.dp) {
            val still = LocalReduceMotion.current; val a = remember { Animatable(0f) }; val on = model.sync == SyncStatus.Running
            LaunchedEffect(on) { if (on && !still) while (isActive) a.animateTo(a.value + 360f, androidx.compose.animation.core.tween(900, easing = androidx.compose.animation.core.LinearEasing)) else a.snapTo(0f) }
            Icon(Glyphs.Sync, 14.dp, Ink.Background, 2.4f, Modifier.graphicsLayer { rotationZ = a.value })
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineSoft))
}

/** "All 9 here" or "2 missing". Says nothing when the files don't tell. */
@Composable
fun HoldingsLine(h: app.fukreader.engine.library.Holdings, size: Int, modifier: Modifier = Modifier) {
    if (h.complete) Label(if (h.fact?.ongoing == true) "All ${h.total} so far" else if (h.total == 1) "Complete" else "All ${h.total} here", size, 600, Ink.Green, modifier, maxLines = 1) else if (h.missing.isNotEmpty()) Label("${h.missing.size} missing", size, 600, Ink.Hot, modifier, maxLines = 1)
}
