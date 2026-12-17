package app.fukreader.ui.app

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEvent
import app.fukreader.engine.Engine
import app.fukreader.engine.SignInCancelled
import app.fukreader.engine.SyncStatus
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.LocalFile
import app.fukreader.engine.library.Title
import app.fukreader.engine.sync.DriveSync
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
    /** [from] names the cover the reader opens out of. */
    data class Reader(val issueId: String, val from: String) : Screen
}

enum class Filter(val label: String) { ALL("All"), READING("Reading"), UNREAD("Unread"), FINISHED("Finished") }
enum class Sort(val label: String) { ADDED("Recently added"), READ("Recently read"), NAME("Name") }

fun Filter.keeps(t: Title) = when (this) { Filter.ALL -> true; Filter.READING -> t.isReading; Filter.UNREAD -> t.isUnread; Filter.FINISHED -> t.isFinished }

/** What the app needs from the window or activity around it. */
interface Host {
    /** "this Mac" or "this device" */
    val deviceName: String
    suspend fun pickComics(): List<LocalFile>
    val fullscreen: Boolean get() = false
    fun toggleFullscreen() = Unit
    fun openUrl(url: String) = Unit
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
    var notice by mutableStateOf<String?>(null)
    var connecting by mutableStateOf(false); private set
    /** True while a page has the whole screen, so the system's own bars can leave too. */
    var immersive by mutableStateOf(false)
    /** The shelf deals its covers out once per launch. */
    var dealt = false

    val covers = CoverImages(engine, scope)
    val stack = mutableStateListOf<Screen>()
    val screen: Screen? get() = stack.lastOrNull()
    /** Lets ⌘F put the cursor in the search field. */
    val searchRequester = androidx.compose.ui.focus.FocusRequester()
    val searchFocus: androidx.compose.ui.Modifier get() = androidx.compose.ui.Modifier.focusRequester(searchRequester)
    /** The open reader, so the window can send it key presses. */
    var onReaderKey: ((KeyEvent) -> Boolean)? = null
    var onBookmark: (() -> Unit)? = null

    init {
        scope.launch { engine.status.collect { sync = it } }
        scope.launch { engine.downloads.progress.collect { downloading = it } }
        scope.launch { engine.auth.signedIn.collect { if (it != signedIn) { signedIn = it; if (it) engine.onForeground() } } }
        scope.launch { engine.store.settings.collect { prefs = it; begin() } }
        scope.launch { engine.store.library.collect { library = it; begin() } }
    }

    /** Picks the first screen once the database has answered. */
    private fun begin() {
        if (stack.isNotEmpty() || prefs == null || !library.loaded) return
        stack += if (library.titles.isNotEmpty() || prefs!![DriveSync.ROOT] != null) Screen.Home() else Screen.Connect
        engine.onForeground()
    }

    // ---- navigation ----

    fun open(s: Screen) { if (screen != s) stack += s }
    fun tab(s: Screen) { while (stack.size > 0) stack.removeAt(stack.lastIndex); stack += s }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else if (screen !is Screen.Home && library.titles.isNotEmpty()) tab(Screen.Home()) }
    val canGoBack get() = stack.size > 1 || (screen != Screen.Home() && screen != Screen.Connect && library.titles.isNotEmpty())
    fun read(issue: Issue, from: String) = open(Screen.Reader(issue.id, from))
    fun replaceReader(issue: Issue) { stack[stack.lastIndex] = Screen.Reader(issue.id, "next") }

    // ---- actions ----

    fun connect(then: () -> Unit = { open(Screen.Folders) }) {
        if (signedIn) return then()
        if (!engine.auth.configured) { notice = "Google sign-in isn't set up yet. Add your client ID as described in docs/GOOGLE_SETUP.md."; return }
        if (connecting) return
        connecting = true
        act { try { engine.auth.signIn(); signedIn = true; then() } finally { connecting = false } }
    }

    fun openLocal() = act {
        val files = host.pickComics()
        if (files.isEmpty()) return@act
        engine.store.addLocal(files)
        if (screen == Screen.Connect) tab(Screen.Home())
        notice = if (files.size == 1) "Added ${files[0].name}" else "Added ${files.size} comics"
    }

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
    val lastSync get() = pref(DriveSync.LAST)?.toLongOrNull()
    val rootPath get() = pref(DriveSync.ROOT_PATH)
    val cacheLimit get() = pref(Engine.CACHE_LIMIT)?.toLongOrNull() ?: Engine.DEFAULT_CACHE
}
