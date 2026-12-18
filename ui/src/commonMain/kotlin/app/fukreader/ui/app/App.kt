package app.fukreader.ui.app

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.ui.connect.ConnectScreen
import app.fukreader.ui.design.*
import app.fukreader.ui.folders.FolderScreen
import app.fukreader.ui.library.LibraryScreen
import app.fukreader.ui.library.Sidebar
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import app.fukreader.ui.offline.OfflineScreen
import app.fukreader.ui.platform.SystemBack
import app.fukreader.ui.platform.systemReducesMotion
import app.fukreader.ui.reader.ReaderScreen
import app.fukreader.ui.series.SeriesScreen
import app.fukreader.ui.settings.SettingsScreen
import kotlinx.coroutines.delay

private val SIDEBAR = 240.dp
private val TABS = 66.dp

@Composable
fun App(model: AppModel) {
    CompositionLocalProvider(LocalFonts provides rememberFonts(), LocalReduceMotion provides systemReducesMotion(), LocalHeroes provides model.heroes) {
        val still = LocalReduceMotion.current
        SystemBack(model.canGoBack) { model.back() }
        BoxWithConstraints(Modifier.fillMaxSize().background(Ink.Background)) {
            val wide = maxWidth >= 840.dp; val screen = model.screen ?: return@BoxWithConstraints Splash(model, wide)
            val (top, bottom) = steadyInsets(maxWidth, screen is Screen.Reader)
            val framed = screen !is Screen.Reader && screen != Screen.Connect && screen != Screen.Folders
            val saved = rememberSaveableStateHolder()
            Box(Modifier.fillMaxSize()) {
                AnimatedContent(screen, Modifier.fillMaxSize(), contentKey = { if (it is Screen.Home) "home" else it }, transitionSpec = {
                    val deeper = depth(targetState) > depth(initialState)
                    when {
                        still -> fadeIn(Motion.fade()) togetherWith fadeOut(Motion.fade())
                        targetState is Screen.Reader || initialState is Screen.Reader -> fadeIn(tween(240, 40)) togetherWith fadeOut(tween(if (targetState is Screen.Reader) 220 else 130))
                        depth(targetState) == depth(initialState) -> (fadeIn(Motion.fade(200)) + scaleIn(Motion.smooth(), .985f)) togetherWith fadeOut(Motion.fade(120))
                        else -> (fadeIn(tween(220, 70)) + slideInVertically(Motion.smooth()) { if (deeper) it / 14 else -it / 22 }) togetherWith fadeOut(tween(90))
                    }.using(SizeTransform(clip = false))
                }) { s ->
                    CompositionLocalProvider(LocalArrival provides this@AnimatedContent) {
                        saved.SaveableStateProvider(if (s is Screen.Home) "home" else s.toString()) {
                            val frame = Modifier.fillMaxSize().padding(start = if (wide) SIDEBAR else 0.dp); val low = if (wide) bottom else bottom + TABS
                            when (s) {
                                Screen.Connect -> ConnectScreen(model, wide, top, bottom)
                                Screen.Folders -> FolderScreen(model, wide, top, bottom)
                                is Screen.Home -> Box(frame) { LibraryScreen(model, s.filter, wide, false, top, low) }
                                Screen.Local -> Box(frame) { LibraryScreen(model, Filter.ALL, wide, true, top, low) }
                                Screen.Offline -> Box(frame) { OfflineScreen(model, wide, top, low) }
                                Screen.Settings -> Box(frame) { SettingsScreen(model, wide, top, low) }
                                is Screen.Series -> Box(frame) { SeriesScreen(model, s.titleId, wide, top, bottom) }
                                is Screen.Reader -> ReaderScreen(model, s.issueId, s.from, s.within, wide, top, bottom)
                            }
                        }
                    }
                }
                AnimatedVisibility(wide && framed, Modifier.align(Alignment.CenterStart), if (still) fadeIn() else slideInHorizontally(Motion.smooth()) { -it }, if (still) fadeOut() else slideOutHorizontally(Motion.smooth()) { -it }) { Sidebar(model) }
                AnimatedVisibility(!wide && framed && screen !is Screen.Series && model.picking == null, Modifier.align(Alignment.BottomCenter), if (still) fadeIn() else slideInVertically(Motion.smooth()) { it }, if (still) fadeOut() else slideOutVertically(Motion.smooth()) { it }) { TabBar(model, screen, bottom) }
                HeroLayer(model.heroes, model.covers)
            }
            PickBar(model, wide, bottom, Modifier.align(Alignment.BottomCenter).padding(start = if (wide) SIDEBAR else 0.dp))
            SpeedTest(model)
            Splash(model, wide)
            AddSheet(model, wide, bottom); AskSheet(model, wide, bottom)
            val raised = model.adding || model.picking != null // never over the sheet or the selection bar
            Notice(model, if (raised) Modifier.align(Alignment.TopCenter).padding(top = top + 14.dp) else Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + if (!wide && framed) TABS + 12.dp else 20.dp))
        }
    }
}

/**
 * Space taken by the system's bars at the top and bottom. The reader hides those bars, which slides them away over many frames;
 * following along would lay out the whole app again for each one, so the space stays reserved instead.
 */
@Composable
private fun steadyInsets(width: Dp, reading: Boolean): Pair<Dp, Dp> {
    val density = LocalDensity.current; val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout); val keys = WindowInsets.ime
    val seen = remember(width) { intArrayOf(0, 0) }
    val px by remember(width, reading, bars, keys, density) {
        derivedStateOf {
            seen[0] = maxOf(seen[0], bars.getTop(density)); seen[1] = maxOf(seen[1], bars.getBottom(density))
            seen[0] to if (reading) seen[1] else maxOf(seen[1], keys.getBottom(density))
        }
    }
    return with(density) { px.first.toDp() to px.second.toDp() }
}

private fun depth(s: Screen) = when (s) { Screen.Connect -> 0; Screen.Folders -> 1; is Screen.Series -> 2; is Screen.Reader -> 3; else -> 1 }

@Composable
private fun TabBar(model: AppModel, here: Screen, bottom: Dp) = Column(Modifier.background(Ink.Bar)) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
    Row(Modifier.fillMaxWidth().height(TABS).padding(horizontal = 4.dp)) {
        @Composable fun Tab(glyph: Glyph, text: String, on: Boolean, go: () -> Unit) {
            val c by animateColorAsState(if (on) Ink.Accent else Ink.Muted, Motion.fade())
            Column(Modifier.weight(1f).press(go, text, Role.Tab).height(TABS), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(glyph, 22.dp, c, 2f); Label(text, 11, 600, c) }
        }
        Tab(Glyphs.Books, "Library", here is Screen.Home) { model.tab(Screen.Home()) }
        Tab(Glyphs.Folder, "Drive", false) { model.connect() }
        Tab(Glyphs.Download, "Offline", here == Screen.Offline) { model.tab(Screen.Offline) }
        Tab(Glyphs.Settings, "Settings", here == Screen.Settings) { model.tab(Screen.Settings) }
    }
    Box(Modifier.height(bottom))
}

@Composable
private fun Notice(model: AppModel, modifier: Modifier) {
    val text = model.notice
    LaunchedEffect(text) { if (text != null) { delay(2200L + text.length * 45L); model.notice = null } }
    AnimatedContent(text, modifier, transitionSpec = { (slideInVertically(Motion.snappy()) { it } + fadeIn()) togetherWith fadeOut(Motion.fade(140)) }) { t ->
        if (t != null) Box(Modifier.padding(horizontal = 20.dp).widthIn(max = 480.dp).press({ model.notice = null }, shape = RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).background(Ink.Paper).padding(16.dp, 13.dp)) { Label(t, 13, 600, Ink.Background, lineHeight = 1.4f) }
    }
}
