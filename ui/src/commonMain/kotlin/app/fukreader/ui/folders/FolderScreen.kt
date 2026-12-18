package app.fukreader.ui.folders

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fukreader.engine.drive.DriveFile
import app.fukreader.engine.sync.FolderStats
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Screen
import app.fukreader.ui.design.*
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private class Crumb(val id: String, val name: String)

/** Browses Drive's folders and counts the comics in each. */
private class Browser(private val model: AppModel, private val scope: CoroutineScope) {
    val path = mutableStateListOf(Crumb("root", "My Drive"))
    var folders by mutableStateOf<List<DriveFile>?>(null); private set
    var loose by mutableStateOf(FolderStats()); private set
    val stats = mutableStateMapOf<String, FolderStats>()
    /** Choices the person made; everything else follows whether the folder holds comics. */
    val chosen = mutableStateMapOf<String, Boolean>()
    var counting by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var job: Job? = null
    val here get() = path.last()

    fun isOn(f: DriveFile) = chosen[f.id] ?: ((stats[f.id]?.comics ?: 0) > 0)
    val selected get() = folders.orEmpty().filter(::isOn)
    val total get() = selected.map { stats[it.id] ?: FolderStats() }.fold(loose) { a, b -> FolderStats(a.comics + b.comics, a.bytes + b.bytes) }

    fun enter(f: DriveFile) { path += Crumb(f.id, f.name); load() }
    fun goTo(i: Int) { while (path.size > i + 1) path.removeAt(path.lastIndex); load() }

    fun load() {
        job?.cancel(); folders = null; error = null; loose = FolderStats(); counting = true
        job = scope.launch {
            try {
                val all = model.engine.drive.children(listOf(here.id))
                val list = all.filter { it.isFolder }.sortedBy { it.name.lowercase() }
                loose = all.filter { it.isComic }.let { l -> FolderStats(l.size, l.sumOf { it.size }) }
                folders = list
                for (part in list.map { it.id }.filter { it !in stats || counting }.chunked(20)) model.engine.driveSync.stats(part) { scope.launch { stats.putAll(it) } }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message }
            counting = false
        }
    }

    fun build() = model.act {
        var root = here; val names = path.mapTo(ArrayList()) { it.name }; var off = folders.orEmpty().filterNot(::isOn).map { it.id }.toSet()
        var only = selected.singleOrNull()?.takeIf { loose.comics == 0 }
        // Stopped one folder too early ("My Drive" with only "Comics" ticked)? Its subfolders are the titles.
        while (only != null) {
            val inside = model.engine.drive.children(listOf(only.id)); val subfolders = inside.filter { it.isFolder }
            if (subfolders.isEmpty()) break
            root = Crumb(only.id, only.name); names += only.name; off = emptySet()
            only = subfolders.singleOrNull()?.takeIf { inside.none { f -> f.isComic } }
        }
        model.engine.driveSync.choose(root.id, root.name, names.joinToString(" › "), off)
        model.dealt = false
        model.engine.sync(); model.tab(Screen.Home())
    }
}

@Composable
fun FolderScreen(model: AppModel, wide: Boolean, top: Dp, bottom: Dp) {
    val scope = rememberCoroutineScope(); val b = remember { Browser(model, scope) }
    var user by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { model.engine.driveSync.root()?.excluded?.forEach { b.chosen[it] = false }; b.load(); runCatching { user = model.engine.drive.user().displayName } }
    Box(Modifier.fillMaxSize().background(Ink.Background), Alignment.Center) {
        Column(
            Modifier.fillMaxHeight().widthIn(max = if (wide) 620.dp else 600.dp).padding(start = 20.dp, end = 20.dp, top = top + if (wide) 40.dp else 12.dp, bottom = bottom + if (wide) 32.dp else 12.dp), Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconBox(Glyphs.Back, "Back", { if (b.path.size > 1) b.goTo(b.path.size - 2) else model.back() })
                Row(Modifier.clip(CircleShape).background(Ink.Surface).padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Box(Modifier.size(26.dp).clip(CircleShape).background(Ink.Cyan), Alignment.Center) { Label(user.take(1).uppercase().ifEmpty { "·" }, 12, 700, Ink.Background) }; Label("Drive connected", 13, color = Ink.Soft)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label("STEP 2 OF 2", 12, 700, Ink.Accent, tracking = 1.5f); Display("Where do your comics live?", 30)
                Label("Open the folder that holds your titles. Each subfolder becomes a title. Each .cbz or .cbr inside it becomes an issue.", 14, color = Ink.Body, lineHeight = 1.5f)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                val scroll = rememberScrollState(); LaunchedEffect(b.path.size, scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
                Row(Modifier.weight(1f).horizontalScroll(scroll), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    b.path.forEachIndexed { i, c ->
                        if (i > 0) Icon(Glyphs.Chevron, 12.dp, Ink.Muted, 2.4f)
                        val end = i == b.path.lastIndex
                        Label(c.name, 13, if (end) 600 else 400, if (end) Ink.Paper else Ink.Muted, if (end) Modifier else Modifier.press({ b.goTo(i) }, "Go to ${c.name}"), maxLines = 1)
                    }
                }
                b.folders?.let { if (it.isNotEmpty()) Label("${b.selected.size} of ${it.size} selected", 13, 600, tabular = true) }
            }
            Box(Modifier.weight(1f)) {
                AnimatedContent(b.here.id to b.path.size, transitionSpec = {
                    val way = if (targetState.second >= initialState.second) 1 else -1
                    (slideInHorizontally(Motion.smooth()) { it / 4 * way } + fadeIn(Motion.fade())) togetherWith (slideOutHorizontally(Motion.smooth()) { -it / 4 * way } + fadeOut(Motion.fade(120)))
                }) { key -> if (key.first == b.here.id) FolderList(b) else Box(Modifier.fillMaxSize()) }
            }
            Found(b)
            FilledButton(if (b.counting && b.total.comics == 0) "Counting your comics…" else "Build my library", { b.build() }, Modifier.fillMaxWidth(), enabled = b.total.comics > 0)
        }
    }
}

@Composable
private fun FolderList(b: Browser) {
    val folders = b.folders
    when {
        b.error != null -> Message(b.error!!, "Try again") { b.load() }
        folders == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { app.fukreader.ui.library.SpinningDrive(true, 34.dp) }
        folders.isEmpty() && b.loose.comics > 0 -> Message("${plural(b.loose.comics, "comic")} right here, and no subfolders. They will become one title.", null) { }
        folders.isEmpty() -> Message("There are no folders or comics in here.", null) { }
        else -> LazyColumn(Modifier.clip(RoundedCornerShape(16.dp)).background(Ink.Surface)) {
            itemsIndexed(folders, key = { _, f -> f.id }) { i, f ->
                val s = b.stats[f.id]; val on = b.isOn(f)
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).press({ b.enter(f) }, "Open ${f.name}").padding(start = 14.dp, top = 10.dp, bottom = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                            Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(Ink.Titles[listOf(0, 2, 3, 1, 4, 5)[i % 6]]), Alignment.Center) { Icon(Glyphs.Folder, 18.dp, Ink.Background) }
                            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                                Label(f.name, 15, 600, maxLines = 1)
                                Label(if (s == null || (s.comics == 0 && b.counting)) "Looking inside…" else if (s.comics == 0) "No comics inside" else "${plural(s.comics, "comic")} · ${formatBytes(s.bytes)}", 12, color = Ink.Muted, tabular = true)
                            }
                            Icon(Glyphs.Chevron, 14.dp, Ink.Faint)
                        }
                        Box(Modifier.press({ b.chosen[f.id] = !on }, if (on) "Leave out ${f.name}" else "Include ${f.name}", Role.Checkbox).size(52.dp, 56.dp), Alignment.Center) { CheckMark(on) }
                    }
                    if (i < folders.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, action: String?, onClick: () -> Unit) = Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    Label(text, 14, color = Ink.Body, align = androidx.compose.ui.text.style.TextAlign.Center, lineHeight = 1.5f); if (action != null) OutlineButton(action, onClick)
}

@Composable
private fun Found(b: Browser) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ink.Surface).padding(14.dp), Arrangement.spacedBy(10.dp)) {
    val t = b.total; val still = LocalReduceMotion.current
    val n by androidx.compose.animation.core.animateIntAsState(t.comics, androidx.compose.animation.core.tween(if (still) 0 else 420))
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Label("Found ${plural(n, "comic")}", 13, 600, tabular = true); Label(formatBytes(t.bytes), 13, color = Ink.Muted, tabular = true) }
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(b.counting) { if (b.counting && !still) while (isActive) { sweep.snapTo(0f); sweep.animateTo(1f, androidx.compose.animation.core.tween(1000)) } else sweep.snapTo(1f) }
    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).drawBehind {
        drawRect(Ink.Track); val r = CornerRadius(size.height / 2)
        if (b.counting) drawRoundRect(Ink.Accent, Offset(size.width * (1.4f * sweep.value - .4f), 0f), Size(size.width * .4f, size.height), r) else if (t.comics > 0) drawRoundRect(Ink.Accent, cornerRadius = r)
    })
    Label("New files added to these folders sync automatically.", 12, color = Ink.Muted)
}
