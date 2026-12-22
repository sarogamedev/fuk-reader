package app.fukreader.ui.app

import app.fukreader.engine.library.holdings
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import app.fukreader.engine.Engine
import app.fukreader.engine.SignInCancelled
import app.fukreader.engine.SyncStatus
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.LocalFile
import app.fukreader.engine.library.LocalRoot
import app.fukreader.engine.library.Title
import app.fukreader.engine.sync.DriveSync
import app.fukreader.ui.platform.isDesktop
import app.fukreader.ui.library.CoverImages
import app.fukreader.ui.reader.Fit
import app.fukreader.ui.reader.TurnStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Connect : Screen
    data object Folders : Screen
    data class Home(val filter: Filter = Filter.ALL) : Screen
    data object Offline : Screen
    data object Local : Screen
    data object Settings : Screen
    data class Series(val titleId: String) : Screen
    /** [from] names the cover the reader opens out of. [within] is the series being read, if that decides which issue is next. */
    data class Reader(val issueId: String, val from: String, val within: String? = null) : Screen
}

enum class Filter(val label: String) { ALL("All"), READING("Reading"), UNREAD("Unread"), FINISHED("Finished"), ONGOING("Ongoing") }
enum class Sort(val label: String) { ADDED("Recently added"), READ("Recently read"), NAME("Name") }

fun Filter.keeps(t: Title) = when (this) { Filter.ALL -> true; Filter.READING -> t.isReading; Filter.UNREAD -> t.isUnread; Filter.FINISHED -> t.isFinished; Filter.ONGOING -> false /* see AppModel.keeps */ }

/** What the app needs from the window or activity around it. */
interface Host {
    /** "this Mac", "this PC" or "this device" */
    val deviceName: String
    /** What to press to search, on computers. */
    val searchKeys: String get() = "⌘F"
    /** The window buttons sit in the app's own bars, as on the Mac, so those leave room for them. */
    val buttonsInBar: Boolean get() = isDesktop
    suspend fun pickComics(): List<LocalFile>
    /** One or more folders, depending on what the system's picker allows. */
    suspend fun pickFolders(): List<LocalRoot>
    val fullscreen: Boolean get() = false
    /** App version, device and system, for the speed test. */
    suspend fun about(): String = "FU#K READER on $deviceName"
    fun toggleFullscreen() = Unit
    fun openUrl(url: String) = Unit
}

/** What is being ticked on the current screen. */
enum class Picking { TITLES, ISSUES, DOWNLOADS }

/** A removal waiting for a yes. */
sealed interface Ask {
    val all: List<Issue>
    data class Titles(val titles: List<Title>) : Ask { override val all get() = titles.flatMap { it.issues } }
    data class Issues(val issues: List<Issue>) : Ask { override val all get() = issues }
}

/** Makes empty bar space move the window on the Mac. */
val LocalWindowDrag = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.ui.Modifier> { androidx.compose.ui.Modifier }

/** App-wide UI state. Main thread only. */
@Stable
class AppModel(val engine: Engine, val host: Host, val scope: CoroutineScope) {
    var library by mutableStateOf(Library()); private set
    var prefs by mutableStateOf<Map<String, String>?>(null); private set
    var sync by mutableStateOf<SyncStatus>(SyncStatus.Idle); private set
    var signedIn by mutableStateOf(engine.auth.signedIn.value); private set
    var downloading by mutableStateOf<Map<String, Float>>(emptyMap()); private set
    var query by mutableStateOf("")
    private var facts by mutableStateOf<Map<String, app.fukreader.engine.library.Fact>>(emptyMap())
    var factsLeft by mutableStateOf(0); private set
    /** What is known about a series. Null if nobody has asked yet. */
    fun fact(t: Title) = if (lookUp && t.isSeries) facts[t.factKey] else null
    /** Still being published, as far as anybody has looked. */
    fun ongoing(t: Title) = fact(t)?.ongoing == true
    fun keeps(f: Filter, t: Title) = if (f == Filter.ONGOING) ongoing(t) else f.keeps(t)
    fun holdings(t: Title) = if (t.isSeries) t.holdings(fact(t)) else null
    var notice by mutableStateOf<String?>(null)
    var connecting by mutableStateOf(false); private set
    /** True while a page has the whole screen, so the system's own bars can leave too. */
    var immersive by mutableStateOf(false)
    /** The shelf deals its covers out once per launch. */
    var dealt = false

    val covers = CoverImages(engine)
    val heroes = Heroes()
    val stack = mutableStateListOf<Screen>()
    val screen: Screen? get() = stack.lastOrNull()
    // ---- speed test ----
    var testing by mutableStateOf(false)
    var report by mutableStateOf<String?>(null)
    /** Overrides the page turn setting while testing. */
    var trial by mutableStateOf<TurnStyle?>(null)
    var scroller: androidx.compose.foundation.gestures.ScrollableState? = null
    var reader: app.fukreader.ui.reader.ReaderState? = null

    /** Lets ⌘F or Ctrl F put the cursor in the search field. */
    val searchRequester = androidx.compose.ui.focus.FocusRequester()
    val searchFocus: androidx.compose.ui.Modifier get() = androidx.compose.ui.Modifier.focusRequester(searchRequester)
    /** The open reader, so the window can send it key presses. */
    var onReaderKey: ((KeyEvent) -> Boolean)? = null
    var onBookmark: (() -> Unit)? = null

    init {
        scope.launch { engine.status.collect { sync = it } }
        scope.launch { engine.downloads.progress.collect { downloading = it } }
        scope.launch { engine.auth.signedIn.collect { if (it != signedIn) { signedIn = it; if (it) engine.onForeground() } } }
        scope.launch { engine.store.settings.collect { prefs = it; engine.facts.enabled.value = it["facts"] == "1"; begin() } }
        scope.launch { engine.facts.facts.collect { facts = it } }
        scope.launch { engine.facts.left.collect { factsLeft = it } }
        scope.launch { engine.store.library.collect { library = it; begin(); engine.makeCovers(it) } }
    }

    /** Picks the first screen once the database has answered. */
    private fun begin() {
        if (stack.isNotEmpty() || prefs == null || !library.loaded) return
        stack += if (library.titles.isNotEmpty() || prefs!![DriveSync.ROOT] != null) Screen.Home() else Screen.Connect
        engine.onForeground()
        if (library.titles.isEmpty()) splash = null else scope.launch { splash = pickSplash() }
    }

    /** Covers for the opening screen. Empty while they are being chosen; null once it has gone, or if there is nothing to show. */
    var splash by mutableStateOf<List<app.fukreader.engine.library.Issue>?>(emptyList()); private set
    fun endSplash() { splash = null }

    /** Any three covers that are already on this device, so real ones show at once. Null, and no splash, until there are three. */
    private suspend fun pickSplash(): List<app.fukreader.engine.library.Issue>? {
        val chosen = ArrayList<app.fukreader.engine.library.Issue>()
        for (i in library.issues.shuffled()) {
            if (chosen.none { it.cacheKey == i.cacheKey } && engine.comics.hasCover(i) && runCatching { covers.load(i, false) }.isSuccess) chosen += i
            if (chosen.size == 3) return chosen
        }
        return null
    }

    // ---- selecting ----

    var picking by mutableStateOf<Picking?>(null); private set
    val picked = mutableStateSetOf<String>()
    /** Everything the screen shows that could be ticked. */
    var pickable by mutableStateOf<List<String>>(emptyList())
    var adding by mutableStateOf(false)
    var importing by mutableStateOf(false); private set
    var ask by mutableStateOf<Ask?>(null)

    /** Starts selecting if needed, and ticks or unticks [id]. */
    fun pick(kind: Picking, id: String? = null) {
        if (picking != kind) { picked.clear(); picking = kind }
        if (id != null && !picked.remove(id)) picked += id
    }
    fun pickAll(on: Boolean) { picked.clear(); if (on) picked += pickable }
    fun stopPicking() { picking = null; picked.clear() }
    val pickedTitles get() = if (picking == Picking.TITLES) picked.mapNotNull(library::title) else emptyList()
    val pickedIssues get() = if (picking == Picking.TITLES) pickedTitles.flatMap { it.issues } else library.issues.filter { it.id in picked }

    fun remove(what: Ask) {
        ask = null; stopPicking()
        act {
            engine.downloads.remove(what.all.filter { it.offline != app.fukreader.engine.library.OfflineState.NONE })
            if (what is Ask.Titles) {
                // A series is only a view: what goes are its issues, wherever they lie.
                val (series, folders) = what.titles.partition { it.isSeries }
                engine.store.remove(series.flatMap { it.issues }.mapNotNull { library.issue(it.id) }, folders)
            } else engine.store.remove(what.all, emptyList())
            notice = if (what is Ask.Titles) "Removed ${if (what.titles.size == 1) what.titles[0].name else "${what.titles.size} titles"}" else "Removed ${if (what.all.size == 1) what.all[0].longLabel else "${what.all.size} issues"}"
        }
    }

    // ---- navigation ----

    fun open(s: Screen) { if (screen != s) { stopPicking(); heroes.depart(); stack += s } }
    fun tab(s: Screen) { stopPicking(); adding = false; while (stack.size > 0) stack.removeAt(stack.lastIndex); stack += s }
    fun back() { if (ask != null) ask = null else if (adding) adding = false else if (picking != null) stopPicking() else if (stack.size > 1) { heroes.depart(); stack.removeAt(stack.lastIndex) } else if (screen !is Screen.Home && library.titles.isNotEmpty()) tab(Screen.Home()) }
    val canGoBack get() = ask != null || adding || picking != null || stack.size > 1 || (screen != Screen.Home() && screen != Screen.Connect && library.titles.isNotEmpty())
    fun read(issue: Issue, from: String) = open(reader(issue, from))
    private fun reader(issue: Issue, from: String) = Screen.Reader(issue.id, from, issue.titleId.takeIf { library.title(it)?.isSeries == true })
    fun replaceReader(issue: Issue) { stack[stack.lastIndex] = reader(issue, "next") }

    // ---- actions ----

    fun connect(then: () -> Unit = { open(Screen.Folders) }) {
        if (signedIn) return then()
        if (!engine.auth.configured) { notice = "Google sign-in isn't set up yet. Add your client ID as described in docs/GOOGLE_SETUP.md."; return }
        if (connecting) return
        connecting = true
        act { try { engine.auth.signIn(); signedIn = true; then() } finally { connecting = false } }
    }

    fun openLocal() = import { addFiles(host.pickComics()) }
    fun addFolders() = import { addRoots(host.pickFolders()) }

    private fun import(block: suspend () -> Unit) { if (!importing) act { importing = true; try { block() } finally { importing = false } } }

    suspend fun addFiles(files: List<LocalFile>) {
        if (files.isEmpty()) return
        engine.store.addFiles(files); landed()
        notice = if (files.size == 1) "Added ${files[0].name}" else "Added ${files.size} issues"
    }

    suspend fun addRoots(folders: List<LocalRoot>) {
        if (folders.isEmpty()) return
        val empty = ArrayList<String>(); var n = 0
        for (f in folders) engine.addFolder(f).let { if (it == 0) empty += f.name else n += it }
        if (n > 0) landed()
        notice = listOfNotNull(if (n > 0) "Added ${if (n == 1) "1 issue" else "$n issues"}" else null, if (empty.isNotEmpty()) "No .cbz or .cbr files in ${empty.joinToString()}" else null).joinToString(". ")
    }

    private fun landed() { if (screen == Screen.Connect) { val keep = adding; tab(Screen.Home()); adding = keep } }

    fun syncNow() { if (signedIn) engine.sync() else connect { engine.sync() } }
    fun signOut() = act { engine.signOut(); if (library.titles.none { it.source == app.fukreader.engine.library.SourceKind.LOCAL }) tab(Screen.Connect) else tab(Screen.Home()) }
    fun download(issues: List<Issue>) = act { engine.downloads.add(issues) }
    fun removeDownload(issues: List<Issue>) = act { engine.downloads.remove(issues) }
    fun markRead(issues: List<Issue>, read: Boolean) = act { engine.store.markRead(issues, read); engine.pushSoon() }

    /** Runs something that may fail and tells the reader in plain words if it does. */
    fun act(block: suspend () -> Unit) {
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (_: SignInCancelled) { }
            catch (e: Exception) { notice = e.message ?: "That didn't work. Please try again." }
        }
    }

    // ---- preferences ----

    private fun pref(key: String) = prefs?.get(key)
    private fun save(key: String, value: String) = act { engine.store.put(key, value) }
    var sort: Sort
        get() = Sort.entries.firstOrNull { it.name == pref("sort") } ?: Sort.ADDED
        set(v) { save("sort", v.name) }
    var turnStyle: TurnStyle
        get() = TurnStyle.entries.firstOrNull { it.name == pref("turn") } ?: TurnStyle.CURL
        set(v) { save("turn", v.name) }
    var fit: Fit
        get() = Fit.entries.firstOrNull { it.name == pref("fit") } ?: Fit.HEIGHT
        set(v) { save("fit", v.name) }
    var rtl: Boolean
        get() = pref("rtl") == "1"
        set(v) { save("rtl", if (v) "1" else "0") }
    var twoPages: Boolean
        get() = pref("two") != "0"
        set(v) { save("two", if (v) "1" else "0") }
    /** The shelf shows series instead of folders. */
    var bySeries: Boolean
        get() = pref("shelf") == "series"
        set(v) { save("shelf", if (v) "series" else "folders") }
    /** Inside a folder of several series: each one together, instead of in reading order. */
    var bySeriesInside: Boolean
        get() = pref("inside") == "series"
        set(v) { save("inside", if (v) "series" else "order") }
    /** Ask the Grand Comics Database about series. */
    var lookUp: Boolean
        get() = pref("facts") == "1"
        set(v) { save("facts", if (v) "1" else "0") }
    /** What the shelf shows: folders as they are, or every comic with all its issues. */
    val shelf get() = if (bySeries) library.series else library.titles
    val lastSync get() = pref(DriveSync.LAST)?.toLongOrNull()
    val rootPath get() = pref(DriveSync.ROOT_PATH)
    val cacheLimit get() = pref(Engine.CACHE_LIMIT)?.toLongOrNull() ?: Engine.DEFAULT_CACHE
}
