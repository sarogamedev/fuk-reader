package app.fukreader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.fukreader.ui.design.Ink
import kotlinx.coroutines.flow.distinctUntilChanged

/** Continuous scroll, for long-strip comics. */
@Composable
fun VerticalStrip(state: ReaderState, margin: StageMargin, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState(state.page)
    LaunchedEffect(state) {
        snapshotFlow { // the page under the middle of the screen
            val mid = list.layoutInfo.viewportEndOffset / 2
            list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset <= mid && it.offset + it.size > mid }?.index
        }.distinctUntilChanged().collect { if (it != null && list.isScrollInProgress) state.scrolledTo(it) }
    }
    LaunchedEffect(state.page) {
        if (!list.isScrollInProgress && list.layoutInfo.visibleItemsInfo.none { it.index == state.page && it.offset <= list.layoutInfo.viewportEndOffset / 2 }) list.animateScrollToItem(state.page)
    }
    BoxWithConstraints(modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } }, contentAlignment = Alignment.TopCenter) {
        val width = minOf(maxWidth, 860.dp); val px = with(LocalDensity.current) { width.roundToPx() }
        LazyColumn(Modifier.fillMaxSize(), list, with(LocalDensity.current) { androidx.compose.foundation.layout.PaddingValues(top = margin.top.toDp(), bottom = margin.bottom.toDp()) }, horizontalAlignment = Alignment.CenterHorizontally) {
            items(state.count, key = { it }) { p ->
                val slices by produceState<List<Texture>?>(null, p, px) { value = runCatching { state.textures.slices(p, px) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else null } }
                val loaded = slices
                if (loaded == null) Box(Modifier.width(width).aspectRatio(state.textures.aspect(p)).background(Ink.Surface)) {
                    Canvas(Modifier.fillMaxSize()) { drawTexture(PageTextures.blank(p), Rect(Offset.Zero, size), .8f) }
                } else Column(Modifier.width(width)) {
                    loaded.forEach { t -> Canvas(Modifier.width(width).aspectRatio(t.width.toFloat() / t.height)) { drawTexture(t, Rect(Offset.Zero, size)) } }
                }
            }
        }
    }
}
