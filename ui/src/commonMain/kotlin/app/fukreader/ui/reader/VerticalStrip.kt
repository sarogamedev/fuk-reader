package app.fukreader.ui.reader

import app.fukreader.ui.app.Scrollable
import app.fukreader.ui.app.AppModel
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged

/** Continuous scroll, for long-strip comics. [margin] keeps the first and last page clear of the bars; it does not change when they hide. */
@Composable
fun VerticalStrip(model: AppModel, state: ReaderState, margin: StageMargin, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val list = rememberLazyListState(state.page); val tap by rememberUpdatedState(onTap); val density = LocalDensity.current
    Scrollable(model, list)
    LaunchedEffect(state) {
        snapshotFlow { // the page under the middle of the screen
            val mid = list.layoutInfo.viewportEndOffset / 2
            list.layoutInfo.visibleItemsInfo.firstOrNull { it.offset <= mid && it.offset + it.size > mid }?.index
        }.distinctUntilChanged().collect { if (it != null && list.isScrollInProgress) state.scrolledTo(it) }
    }
    LaunchedEffect(state.page) {
        if (!list.isScrollInProgress && list.layoutInfo.visibleItemsInfo.none { it.index == state.page && it.offset <= list.layoutInfo.viewportEndOffset / 2 }) list.animateScrollToItem(state.page)
    }
    BoxWithConstraints(modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tap() } }, contentAlignment = Alignment.TopCenter) {
        val width = minOf(maxWidth, 860.dp); val px = with(density) { width.roundToPx() }
        LaunchedEffect(state, px) {
            snapshotFlow { list.firstVisibleItemIndex..(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: list.firstVisibleItemIndex) to list.lastScrolledBackward }.distinctUntilChanged().collect { (seen, up) ->
                val down = (1..4).map { seen.last + it }; val back = (1..4).map { seen.first - it }
                state.textures.keepStrips(seen.toList() + if (up) back + down.take(2) else down + back.take(2), px)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), list, with(density) { PaddingValues(top = margin.top.coerceAtLeast(0f).toDp(), bottom = margin.bottom.coerceAtLeast(0f).toDp()) }, horizontalAlignment = Alignment.CenterHorizontally) {
            items(state.count, key = { it }, contentType = { "page" }) { p ->
                val loaded = state.textures.strips[p]
                if (loaded == null) Canvas(Modifier.width(width).aspectRatio(state.textures.aspect(p))) { drawTexture(PageTextures.blank(p), Rect(Offset.Zero, size), .8f) }
                else Column(Modifier.width(width)) {
                    loaded.forEach { t -> Canvas(Modifier.width(width).aspectRatio(t.width.toFloat() / t.height)) { drawTexture(t, Rect(Offset.Zero, size)) } }
                }
            }
        }
    }
}
