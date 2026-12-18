package app.fukreader.engine

import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.first
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.drive.Priority
import app.cash.sqldelight.db.SqlDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.cache.PageStore
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.SignInRequired
import app.fukreader.engine.drive.TokenProvider
import app.fukreader.engine.library.Comics
import app.fukreader.engine.library.Downloads
import app.fukreader.engine.library.FolderLister
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.LibraryStore
import app.fukreader.engine.library.LocalRoot
import app.fukreader.engine.library.LocalOpener
import app.fukreader.engine.library.Thumbnailer
import app.fukreader.engine.sync.DriveSync
import app.fukreader.engine.sync.ProgressSync
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path
import kotlin.random.Random

/** Google sign-in, implemented per platform. */
interface DriveAuth : TokenProvider {
    /** False until client IDs are set up, see docs/GOOGLE_SETUP.md. */
    val configured: Boolean
    val signedIn: StateFlow<Boolean>
    suspend fun signIn()
    suspend fun signOut()
}

class SignInCancelled : Exception("Sign-in was cancelled")

/** What each platform brings. */
class Platform(
    val driver: SqlDriver, val files: FileSystem, val dataDir: Path, val cacheDir: Path, val http: HttpClient, val auth: DriveAuth,
    val thumbnailer: Thumbnailer, val localOpener: LocalOpener, val io: CoroutineDispatcher, val driveUrl: String = "https://www.googleapis.com",
    val folders: FolderLister = FolderLister { null },
    /** For heavy work nobody is waiting on: few threads, and on Android low-priority ones, so drawing always comes first. */
    val quiet: CoroutineDispatcher = io.limitedParallelism(3),
)

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Running : SyncStatus
    data class Failed(val message: String, val signIn: Boolean) : SyncStatus
}

/** Wires the pieces together and decides when to sync. One per process. */
class Engine(val platform: Platform) {
    val scope = CoroutineScope(SupervisorJob() + platform.io)
    val auth = platform.auth
    val store = LibraryStore(ComicDb(platform.driver), platform.io)
    val drive = DriveClient(platform.http, auth, baseUrl = platform.driveUrl)
    val pages = PageStore(platform.files, platform.cacheDir / "pages", platform.io, DEFAULT_CACHE)
    private val covers = PageStore(platform.files, platform.cacheDir / "covers", platform.io, 400L * MB)
    /** Page counts learned lately. Saved in batches: each save redraws the shelf. */
    private val counts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val downloads = Downloads(store, drive, platform.files, platform.dataDir / "offline", scope, platform.io)
    val comics = Comics(store, drive, downloads, platform.localOpener, pages, covers, platform.thumbnailer, platform.files, platform.io, platform.quiet) { id, n -> counts.update { it + (id to n) } }
    val driveSync = DriveSync(drive, store)
    private val progressSync = ProgressSync(drive, store, ::deviceId)

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()
    private var syncing: Job? = null
    private var pushing: Job? = null

    init {
        scope.launch { store.get(CACHE_LIMIT)?.toLongOrNull()?.let { pages.setLimit(it) } }
        scope.launch { counts.collect { if (it.isNotEmpty()) { delay(3000); store.setPageCounts(counts.getAndUpdate { emptyMap() }) } } }
    }

    /** Call when the app opens or returns to the front. */
    fun onForeground() {
        rescanFolders()
        if (auth.signedIn.value) { sync(); downloads.resume() }
    }

    /** True while an issue is open. Making covers ahead of time waits for that. */
    val busy = MutableStateFlow(false)
    private var making: Job? = null
    private var made: List<String> = emptyList()

    /** Makes the covers of comics on this device before anyone scrolls to them, titles first. */
    fun makeCovers(library: Library) {
        val local = library.titles.filter { it.source == SourceKind.LOCAL }
        val order = local.map { it.cover } + local.flatMap { it.issues.drop(1) }
        val keys = order.map { it.cacheKey }
        if (keys == made) return
        made = keys; making?.cancel()
        making = scope.launch {
            delay(1200) // the covers on screen go first
            for (i in order) { busy.first { !it }; try { if (!comics.hasCover(i)) comics.cover(i, Priority.BACKGROUND) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
        }
    }

    private var scanning: Job? = null

    /** Looks for comics added to, or deleted from, the folders on this device. */
    private fun rescanFolders() {
        if (scanning?.isActive == true) return
        scanning = scope.launch { for (r in store.rootsNow()) runCatching { platform.folders.list(r.location)?.let { store.putFolder(r, it, chosen = false) } } }
    }

    /** Adds a folder from this device. Returns how many comics it holds. */
    suspend fun addFolder(root: LocalRoot): Int {
        scanning?.join()
        val entries = platform.folders.list(root.location) ?: throw Exception("This folder can't be opened")
        if (entries.isNotEmpty()) store.putFolder(root, entries, chosen = true)
        return entries.size
    }

    fun sync(): Job {
        syncing?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
            _status.value = SyncStatus.Running
            _status.value = try {
                progressSync.sync(); driveSync.sync(); SyncStatus.Idle
            } catch (e: CancellationException) { _status.value = SyncStatus.Idle; throw e }
            catch (e: SignInRequired) { SyncStatus.Failed(e.message!!, signIn = true) }
            catch (e: Exception) { SyncStatus.Failed(e.message ?: "Sync failed", signIn = false) }
        }.also { syncing = it }
    }

    /** Saves the reader's place here at once, and on Drive a little later. */
    fun reading(issueId: String, page: Int, count: Int) {
        scope.launch { store.savePosition(issueId, page, count) }
        pushSoon()
    }

    fun pushSoon(delayMs: Long = 15_000) {
        if (!auth.signedIn.value) return
        pushing?.cancel()
        pushing = scope.launch { delay(delayMs); runCatching { progressSync.sync() } }
    }

    suspend fun setCacheLimit(bytes: Long) { store.put(CACHE_LIMIT, bytes.toString()); pages.setLimit(bytes) }
    suspend fun clearCache() { pages.clear() }

    suspend fun signOut() { syncing?.cancel(); driveSync.forget(); auth.signOut(); _status.value = SyncStatus.Idle }

    private suspend fun deviceId(): String = store.get("device") ?: Random.nextBytes(6).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }.also { store.put("device", it) }

    companion object { const val MB = 1024L * 1024; const val DEFAULT_CACHE = 2048L * MB; const val CACHE_LIMIT = "cache.limit" }
}
