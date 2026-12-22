package app.fukreader.ui.reader

import kotlinx.coroutines.flow.first
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.cache.PageLoader
import app.fukreader.engine.cache.PageState
import app.fukreader.engine.library.Issue
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.LocalArrival
import app.fukreader.ui.app.hero
import app.fukreader.ui.design.*
import app.fukreader.ui.library.Cover
import app.fukreader.ui.library.coverText
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.platform.decodeBitmap
import app.fukreader.ui.platform.isDesktop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ReaderScreen(model: AppModel, issueId: String, from: String, within: String?, wide: Boolean, top: Dp, bottom: Dp) {
    // Taken once: saving the position updates the library after every turn, which is no business of this screen.
    val (issue, following) = remember(issueId) {
        Snapshot.withoutReadObservation { val i = within?.let { w -> model.library.title(w)?.issues?.firstOrNull { it.id == issueId } } ?: model.library.issue(issueId); i to i?.let { x -> model.library.title(within ?: x.titleId)?.issues?.let { l -> l.getOrNull(l.indexOfFirst { it.id == x.id } + 1) } } }
    }
    if (issue == null) return
    val main = rememberCoroutineScope(); val still = LocalReduceMotion.current
    var attempt by remember { mutableStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    // Loading stops the moment the reader closes.
    val loading = remember { CoroutineScope(model.engine.scope.coroutineContext + SupervisorJob(model.engine.scope.coroutineContext[Job])) }
    DisposableEffect(Unit) { model.engine.busy.value = true; onDispose { loading.cancel(); model.engine.busy.value = false } }

    val state by produceState<ReaderState?>(null, attempt) {
        failure = null
        try {
            val loader: PageLoader = withContext(Dispatchers.Default) { model.engine.comics.open(issue, loading) }
            val start = issue.position?.takeIf { !it.finished }?.page ?: 0
            value = ReaderState(main, loader, start, still, { p -> ended = false; if (!model.testing) model.engine.reading(issue.id, p, loader.count) }, { ended = true })
            if (!model.testing) model.engine.reading(issue.id, start, loader.count)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failure = e.message ?: "This issue could not be opened" }
    }
    LaunchedEffect(state) { if (state != null && following != null) { delay(4000); model.engine.comics.prepare(following) } }
    DisposableEffect(state) { model.reader = state; onDispose { model.reader = null } }
    LaunchedEffect(chrome) { model.immersive = !chrome }
    DisposableEffect(Unit) { onDispose { model.immersive = false } }

    BoxWithConstraints(Modifier.fillMaxSize().background(if (wide) Ink.Stage else Color.Black)) {
        val density = LocalDensity.current
        val two = wide && model.twoPages && maxWidth > maxHeight * .95f
        val full = model.host.fullscreen
        LaunchedEffect(full) { chrome = !full }
        val style = (model.trial ?: model.turnStyle).let { if (it == TurnStyle.CURL && !curlSupported) TurnStyle.SLIDE else it }; val fit = model.fit; val rtl = model.rtl
        state?.let { s -> SideEffect { s.two = two; s.fit = fit; s.rtl = rtl; s.style = style } }

        val target = with(density) {
            if (wide) StageMargin(if (chrome) 80.dp.toPx() else 8.dp.toPx(), if (chrome) 84.dp.toPx() else 8.dp.toPx(), if (chrome) 136.dp.toPx() else 8.dp.toPx())
            else if (chrome) StageMargin(0f, (top + 66.dp).toPx(), (bottom + 202.dp).toPx()) else StageMargin()
        }
        // Read while drawing, never here: sliding bars must not rebuild this screen on every frame. The springs swing a little past zero.
        val side = animateFloatAsState(target.side, Motion.smooth()); val upper = animateFloatAsState(target.top, Motion.smooth()); val lower = animateFloatAsState(target.bottom, Motion.smooth())
        val margin = remember { { StageMargin(side.value.coerceAtLeast(0f), upper.value.coerceAtLeast(0f), lower.value.coerceAtLeast(0f)) } }
        // On a phone pages are always decoded for the whole screen, so showing and hiding the bars never decodes them again.
        val settled = if (wide) target else StageMargin()
        val barred = with(density) { StageMargin(0f, if (wide) 84.dp.toPx() else (top + 66.dp).toPx(), if (wide) 136.dp.toPx() else (bottom + 202.dp).toPx()) }
        state?.let { s -> SideEffect { s.marginNow = margin } }

        val stage = state
        val landed = LocalArrival.current?.transition?.let { it.currentState == EnterExitState.Visible && it.targetState == EnterExitState.Visible } ?: true
        val leaving = LocalArrival.current?.transition?.targetState == EnterExitState.PostExit; val aloft by remember(from) { derivedStateOf { model.heroes.flying(from) } }
        val settledIn = landed && !leaving && !aloft
        val pageReady by remember(stage) { derivedStateOf { stage != null && stage.spread.first in stage.textures.ready } }
        // The flying cover hands over to the real page once it has landed and the page is there.
        val showStage = stage != null && settledIn && (pageReady || stage.style == TurnStyle.VERTICAL || rememberWaited(stage, 900))
        val handover by animateFloatAsState(if (showStage) 1f else 0f, Motion.fade(if (showStage) 240 else 90))

        if (stage != null) Box(Modifier.fillMaxSize().graphicsLayer { alpha = handover }) {
            if (stage.style == TurnStyle.VERTICAL) VerticalStrip(model, stage, barred, { chrome = !chrome })
            else PageStage(stage, settled, { chrome = !chrome })
        }
        // Always there, usually invisible: it is also where the cover takes off from on the way back.
        val away by remember { derivedStateOf { handover >= .99f } }
        LandingCover(model, issue, from, margin, away) { 1f - handover }

        val broken by remember(stage) { derivedStateOf { stage?.textures?.broken?.get(stage.page) } }
        if (stage != null) broken?.let { e -> Trouble(e.message ?: "This page could not be shown", "Try again") { stage.textures.retry(stage.page) } }
        failure?.let { Trouble(it, "Try again") { attempt++ } }

        Keys(model, stage, full, { chrome = it }) { if (ended && following != null) { model.replaceReader(following); true } else false }
        if (full) WakeOnMove({ chrome = true }) { chrome = false }

        // Side arrows, Mac only
        if (wide && stage != null && stage.style != TurnStyle.VERTICAL) {
            val show by animateFloatAsState(if (chrome) 1f else 0f, Motion.fade())
            Arrow(Glyphs.Back, if (model.rtl) "Next pages" else "Previous pages", model.rtl, Modifier.align(Alignment.CenterStart).padding(start = 16.dp).graphicsLayer { alpha = show }, chrome) { if (model.rtl) stage.next() else stage.previous() }
            Arrow(Glyphs.Forward, if (model.rtl) "Previous pages" else "Next pages", !model.rtl, Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).graphicsLayer { alpha = show }, chrome) { if (model.rtl) stage.previous() else stage.next() }
        }

        val bars = if (still) fadeIn(Motion.fade()) to fadeOut(Motion.fade()) else null
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), bars?.first ?: (slideInVertically(Motion.smooth()) { -it } + fadeIn()), bars?.second ?: (slideOutVertically(Motion.smooth()) { -it } + fadeOut())) {
            if (wide) WideTop(model, issue, stage, two) else PhoneTop(model, issue, stage, top)
        }
        AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter), bars?.first ?: (slideInVertically(Motion.smooth()) { it } + fadeIn()), bars?.second ?: (slideOutVertically(Motion.smooth()) { it } + fadeOut())) {
            if (wide) WideBottom(model, issue, stage) else PhoneBottom(model, issue, stage, bottom)
        }
        AnimatedVisibility(ended, Modifier.align(Alignment.BottomCenter).padding(bottom = if (chrome) (if (wide) 124.dp else bottom + 206.dp) else bottom + 24.dp), slideInVertically(Motion.snappy()) { it } + fadeIn(), slideOutVertically(Motion.smooth()) { it } + fadeOut()) {
            EndCard(model, issue, following) { ended = false }
        }
    }
}

/** True once [ms] have passed without the page arriving, so its loading tile can be shown instead of the cover. */
@Composable
private fun rememberWaited(key: Any, ms: Long): Boolean { var done by remember(key) { mutableStateOf(false) }; LaunchedEffect(key) { delay(ms); done = true }; return done }

/** The cover in the place where the first page will be; it is what flies in from the shelf and back. */
@Composable
private fun LandingCover(model: AppModel, issue: Issue, from: String, margin: () -> StageMargin, hidden: Boolean, alpha: () -> Float) {
    val image = model.covers.any(issue); val aspect = image?.let { it.width.toFloat() / it.height } ?: .65f
    Cover(
        model.covers, issue,
        Modifier.layout { m, c ->
            val gap = margin(); val w = (c.maxWidth - 2 * gap.side).coerceAtLeast(1f); val h = (c.maxHeight - gap.top - gap.bottom).coerceAtLeast(1f)
            val ph = minOf(h, w / aspect); val pw = ph * aspect; val p = m.measure(Constraints.fixed(pw.roundToInt().coerceAtLeast(1), ph.roundToInt().coerceAtLeast(1)))
            layout(c.maxWidth, c.maxHeight) { p.place((gap.side + (w - pw) / 2).roundToInt(), (gap.top + (h - ph) / 2).roundToInt()) }
        }.graphicsLayer { this.alpha = alpha().coerceIn(0f, 1f) }.hero(from, 2.dp, issue, soft = hidden), 2.dp, coverText(issue.titleName), 40, 20.dp,
    )
}

@Composable
private fun Keys(model: AppModel, s: ReaderState?, full: Boolean, setChrome: (Boolean) -> Unit, advance: () -> Boolean) {
    DisposableEffect(s, full, advance) {
        model.onReaderKey = handler@{ e ->
            if (e.type != KeyEventType.KeyDown) return@handler false
            val rtl = model.rtl
            when (e.key) {
                Key.DirectionRight -> if (rtl) s?.previous() else if (!advance()) s?.next()
                Key.DirectionLeft -> if (rtl) { if (!advance()) s?.next() } else s?.previous()
                Key.Spacebar, Key.PageDown, Key.DirectionDown -> if (!advance()) s?.next()
                Key.PageUp, Key.DirectionUp -> s?.previous()
                Key.MoveHome -> s?.go(0); Key.MoveEnd -> s?.go(s.count - 1)
                Key.F -> model.host.toggleFullscreen()
                Key.B -> model.onBookmark?.invoke()
                Key.Equals, Key.Plus -> s?.let { it.zoomBy(1.25f, Offset(it.stage.width / 2, it.stage.height / 2)); it.settleZoom() }
                Key.Minus -> s?.let { it.zoomBy(.8f, Offset(it.stage.width / 2, it.stage.height / 2)); it.settleZoom() }
                Key.Zero -> s?.resetZoom()
                Key.Escape -> if (full) model.host.toggleFullscreen() else if ((s?.zoom ?: 1f) > 1.05f) s?.resetZoom() else model.back()
                else -> return@handler false
            }
            true
        }
        onDispose { model.onReaderKey = null }
    }
}

/** In full screen the bars come back with the pointer and leave when it rests. */
@Composable
private fun BoxScope.WakeOnMove(show: () -> Unit, hide: () -> Unit) {
    var moved by remember { mutableStateOf(0) }
    LaunchedEffect(moved) { if (moved > 0) { show(); delay(2200); hide() } }
    Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) { if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Move) moved++ } } })
}

@Composable
private fun Arrow(glyph: Glyph, label: String, strong: Boolean, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) =
    Box(modifier.press(onClick, label, shape = CircleShape, lift = 1.08f, enabled = enabled).size(48.dp).clip(CircleShape).background(if (strong) Ink.Accent else Ink.Raised), Alignment.Center) { Icon(glyph, 20.dp, if (strong) Ink.Background else Ink.Paper, 2.4f) }

@Composable
private fun pageText(s: ReaderState?): String = when { s == null -> "Opening…"; s.spread.second != null -> "pages ${s.spread.first + 1}–${s.spread.last + 1} of ${s.count}"; else -> "page ${s.page + 1} of ${s.count}" }

@Composable
private fun BookmarkButton(model: AppModel, issue: Issue, s: ReaderState?, content: @Composable (on: Boolean, toggle: () -> Unit) -> Unit) {
    val marks by remember(issue.id) { model.engine.store.bookmarks(issue.id) }.collectAsState(emptyList())
    val on = s != null && s.spread.pages.any { it in marks }
    val toggle = { if (s != null) { val hit = s.spread.pages.filter { it in marks }; model.act { if (hit.isEmpty()) model.engine.store.setBookmark(issue.id, s.page, true) else hit.forEach { model.engine.store.setBookmark(issue.id, it, false) }; model.engine.pushSoon() } } }
    SideEffect { model.onBookmark = toggle }
    content(on, toggle)
}

// ---- phone ----

@Composable
private fun PhoneTop(model: AppModel, issue: Issue, s: ReaderState?, top: Dp) = Row(
    Modifier.fillMaxWidth().background(Ink.Background.copy(alpha = .94f)).padding(start = 12.dp, end = 12.dp, top = top + 4.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    IconBox(Glyphs.Back, "Back to issues", { model.back() }, background = Color.Transparent)
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { Label(issue.longLabel, 15, 700, maxLines = 1); Label(pageText(s).replaceFirstChar { it.uppercase() }, 12, color = Ink.Muted, tabular = true) }
    BookmarkButton(model, issue, s) { on, toggle ->
        val tint by animateColorAsState(if (on) Ink.Accent else Ink.Paper, Motion.fade()); val pop by animateFloatAsState(if (on) 1.12f else 1f, Motion.stamp())
        Box(Modifier.press(toggle, if (on) "Remove bookmark" else "Bookmark this page").size(44.dp).graphicsLayer { scaleX = pop; scaleY = pop }, Alignment.Center) { Icon(if (on) Glyphs.BookmarkFilled else Glyphs.Bookmark, 20.dp, tint, 2f) }
    }
}

@Composable
private fun PhoneBottom(model: AppModel, issue: Issue, s: ReaderState?, bottom: Dp) = Column(
    Modifier.fillMaxWidth().background(Ink.Background.copy(alpha = .94f)).padding(top = 14.dp, bottom = bottom + 12.dp), Arrangement.spacedBy(12.dp),
) {
    if (s != null) { Strip(model, issue, s, 38.dp, 56.dp, 16.dp); Scrubber(s, Modifier.padding(horizontal = 16.dp)) } else Gap(h = 92.dp)
    Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        @Composable fun Key(text: String, strong: Boolean = false, onClick: () -> Unit) = FilledButton(text, onClick, Modifier.weight(1f), if (strong) Ink.Accent else Ink.Raised, if (strong) Ink.Background else Ink.Paper, 44.dp, 12.dp, 12, if (strong) 700 else 600, pad = 4.dp)
        Key("‹ Prev") { s?.previous() }; Key(model.fit.label) { model.fit = Fit.entries[1 - model.fit.ordinal] }; Key(if (model.rtl) "R → L" else "L → R") { model.rtl = !model.rtl }; Key("Next ›", true) { s?.next() }
    }
}

// ---- Mac ----

@Composable
private fun WideTop(model: AppModel, issue: Issue, s: ReaderState?, two: Boolean) = Column {
    Box(Modifier.fillMaxWidth().height(52.dp).background(Ink.Bar).then(app.fukreader.ui.app.LocalWindowDrag.current).padding(end = 16.dp, start = if (model.host.buttonsInBar && !model.host.fullscreen) 84.dp else 16.dp)) {
        Row(Modifier.align(Alignment.CenterStart).press({ model.back() }, "Back to ${issue.titleName}", shape = RoundedCornerShape(8.dp)).height(32.dp).widthIn(max = 240.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Icon(Glyphs.Back, 14.dp, Ink.Soft, 2.4f); Label(issue.titleName, 13, color = Ink.Soft, maxLines = 1) }
        Row(Modifier.align(Alignment.Center)) { Label(issue.longLabel + " ", 13, 700, maxLines = 1); Label("· " + pageText(s), 13, 500, Ink.Muted, tabular = true) }
        Row(Modifier.align(Alignment.CenterEnd), Arrangement.spacedBy(6.dp)) {
            @Composable fun Tool(text: String, onClick: () -> Unit) = FilledButton(text, onClick, color = Ink.Raised, ink = Ink.Paper, height = 32.dp, corner = 8.dp, size = 12, weight = 600, pad = 12.dp)
            Tool(if (two) "Two pages" else "Single page") { model.twoPages = !model.twoPages }; Tool(model.fit.label) { model.fit = Fit.entries[1 - model.fit.ordinal] }; Tool(if (model.rtl) "R → L" else "L → R") { model.rtl = !model.rtl }
            BookmarkButton(model, issue, s) { on, toggle -> Box(Modifier.press(toggle, if (on) "Remove bookmark" else "Bookmark this page", shape = RoundedCornerShape(8.dp)).height(32.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Raised).padding(horizontal = 12.dp), Alignment.Center) { Icon(if (on) Glyphs.BookmarkFilled else Glyphs.Bookmark, 14.dp, if (on) Ink.Accent else Ink.Paper) } }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
}

@Composable
private fun WideBottom(model: AppModel, issue: Issue, s: ReaderState?) = Column(Modifier.background(Ink.Bar)) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
    Row(Modifier.fillMaxWidth().height(103.dp).padding(end = 20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { if (s != null) Strip(model, issue, s, 40.dp, 60.dp, 20.dp) }
        Label("← → turn pages\nSpace: next · F: full screen", 12, color = Ink.Muted, align = TextAlign.End, lineHeight = 1.5f)
    }
}

/** Page thumbnails that swell around the page being read, or under the pointer. */
@Composable
private fun Strip(model: AppModel, issue: Issue, s: ReaderState, w: Dp, h: Dp, edge: Dp) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val list = rememberLazyListState(); val half = (maxWidth - w) / 2; val unit = with(LocalDensity.current) { (w + 6.dp).toPx() }
    var pointer by remember { mutableStateOf<Float?>(null) }; val still = LocalReduceMotion.current; var first by remember { mutableStateOf(true) }
    LaunchedEffect(s.page) { if (!first) androidx.compose.runtime.snapshotFlow { s.turning }.first { !it }; if (first || still) list.scrollToItem(s.page) else list.animateScrollToItem(s.page); first = false }
    LazyRow(
        Modifier.fillMaxWidth().height(h + 20.dp).pointerInput(Unit) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); if (isDesktop) pointer = if (e.type == PointerEventType.Exit) null else e.changes.first().position.x } } },
        list, PaddingValues(horizontal = half), reverseLayout = s.rtl, horizontalArrangement = Arrangement.spacedBy(6.dp, if (s.rtl) Alignment.End else Alignment.Start), verticalAlignment = Alignment.Bottom,
    ) {
        items(s.count, key = { it }) { p ->
            val on = p in s.spread.pages; val ring by animateFloatAsState(if (on) 1f else 0f, Motion.fade(140))
            Box(
                Modifier.graphicsLayer {
                    if (still) return@graphicsLayer
                    val info = list.layoutInfo; val item = info.visibleItemsInfo.firstOrNull { it.index == p } ?: return@graphicsLayer
                    val x = item.offset + item.size / 2f; val mid = pointer?.let { if (s.rtl) info.viewportEndOffset - half.toPx() - it else it - half.toPx() } ?: (item.size / 2f)
                    val d = (abs(x - mid) / unit / 2.6f).coerceIn(0f, 1f); val k = 1f + .2f * (1 - d) * (1 - d) * (1 + 2 * d)
                    // Neighbours step aside so the swollen page has room.
                    translationX = ((x - mid) / unit).coerceIn(-1f, 1f) * 5.dp.toPx() * if (s.rtl) -1 else 1
                    scaleX = k; scaleY = k; transformOrigin = TransformOrigin(.5f, 1f)
                }.padding(bottom = 4.dp).drawBehind { if (ring > 0) { val o = 3.dp.toPx(); drawRoundRect(Ink.Paper.copy(alpha = ring), Offset(-o, -o), Size(size.width + 2 * o, size.height + 2 * o), CornerRadius(6.dp.toPx()), Stroke(2.dp.toPx())) } }
                    .press({ s.go(p) }, "Go to page ${p + 1}", shape = RoundedCornerShape(4.dp)).size(w, h).clip(RoundedCornerShape(4.dp)).background(Ink.Pages[(p + 1) % 5]), Alignment.BottomCenter,
            ) { Thumb(model, issue, s, p) }
        }
    }
}

@Composable
private fun BoxScope.Thumb(model: AppModel, issue: Issue, s: ReaderState, p: Int) {
    val load by s.loader.state(p).collectAsState()
    val image by produceState<ImageBitmap?>(null, load == PageState.Ready) {
        if (value == null) value = withContext(Dispatchers.Default) { runCatching { model.engine.comics.pageThumb(issue, p)?.let(::decodeBitmap) }.getOrNull() }
    }
    val shown by animateFloatAsState(if (image != null) 1f else 0f, Motion.fade(220))
    image?.let { Image(it, null, Modifier.matchParentSize().graphicsLayer { alpha = shown }, contentScale = ContentScale.Crop) }
    if (image == null) Label("${p + 1}", 10, 700, Ink.Background, Modifier.padding(bottom = 3.dp))
    else Label("${p + 1}", 9, 700, Ink.Paper, Modifier.padding(bottom = 2.dp).clip(RoundedCornerShape(4.dp)).background(Ink.Background.copy(alpha = .78f)).padding(horizontal = 4.dp, vertical = 1.dp))
}

/** Drag to riffle through the issue: pages flick past as you go. */
@Composable
private fun Scrubber(s: ReaderState, modifier: Modifier) {
    var held by remember { mutableStateOf<Float?>(null) }
    val at by animateFloatAsState(held ?: (s.page / (s.count - 1f).coerceAtLeast(1f)), if (held != null) androidx.compose.animation.core.snap() else Motion.smooth())
    val grip by animateFloatAsState(if (held != null) 1.35f else 1f, Motion.snappy())
    LaunchedEffect(Unit) { // latest position wins; quick turns never queue up
        androidx.compose.runtime.snapshotFlow { held?.let { (it * (s.count - 1)).roundToInt() } }.collect { p -> if (p != null && p !in s.spread.pages) { s.go(p, quick = true); delay(110) } }
    }
    Box(modifier.fillMaxWidth().height(24.dp).semantics { contentDescription = "Page ${s.page + 1} of ${s.count}" }.pointerInput(s) {
        awaitEachGesture {
            val d = awaitFirstDown(); fun set(x: Float) { val f = (x / size.width).coerceIn(0f, 1f); held = if (s.rtl) 1 - f else f }
            set(d.position.x); d.consume()
            while (true) { val e = awaitPointerEvent(); val c = e.changes.first(); if (!c.pressed) break; set(c.position.x); c.consume() }
            held?.let { s.go((it * (s.count - 1)).roundToInt(), quick = true) }; held = null
        }
    }.drawBehind {
        val y = size.height / 2; val r = 9.dp.toPx(); val x = r + (size.width - 2 * r) * if (s.rtl) 1 - at else at; val t = 4.dp.toPx()
        drawRoundRect(Ink.Outline, Offset(0f, y - t / 2), Size(size.width, t), CornerRadius(t / 2))
        if (s.rtl) drawRoundRect(Ink.Accent, Offset(x, y - t / 2), Size(size.width - x, t), CornerRadius(t / 2)) else drawRoundRect(Ink.Accent, Offset(0f, y - t / 2), Size(x, t), CornerRadius(t / 2))
        drawCircle(Ink.Accent, r * grip, Offset(x, y))
    })
}

@Composable
private fun EndCard(model: AppModel, issue: Issue, next: Issue?, close: () -> Unit) = Row(
    Modifier.padding(horizontal = 16.dp).widthIn(max = 460.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.Surface).padding(12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Cover(model.covers, next ?: issue, Modifier.size(52.dp, 78.dp), 5.dp)
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Label(if (next != null) "UP NEXT" else "THE END", 11, 700, Ink.Accent, tracking = 1.2f)
        Label(next?.longLabel ?: "That was the last issue", 15, 700, maxLines = 1); Label(if (next != null) "${issue.number ?: issue.label} finished" else issue.titleName, 12, color = Ink.Muted, maxLines = 1)
    }
    if (next != null) FilledButton("Read", { model.replaceReader(next) }, height = 44.dp, corner = 12.dp, size = 14) else FilledButton("Close", { close(); model.back() }, height = 44.dp, corner = 12.dp, size = 14)
}

@Composable
private fun BoxScope.Trouble(text: String, action: String, onClick: () -> Unit) = Column(
    Modifier.align(Alignment.Center).padding(32.dp).widthIn(max = 340.dp).clip(RoundedCornerShape(18.dp)).background(Ink.Surface).padding(22.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
) { Icon(Glyphs.Warning, 28.dp, Ink.Hot); Label(text, 14, color = Ink.Soft, align = TextAlign.Center, lineHeight = 1.5f); FilledButton(action, onClick, height = 44.dp, corner = 12.dp, size = 14) }
