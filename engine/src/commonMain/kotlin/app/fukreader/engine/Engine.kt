package app.fukreader.engine

import app.cash.sqldelight.db.SqlDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.cache.PageStore
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.SignInRequired
import app.fukreader.engine.drive.TokenProvider
import app.fukreader.engine.library.Comics
import app.fukreader.engine.library.Downloads
import app.fukreader.engine.library.LibraryStore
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
    val downloads = Downloads(store, drive, platform.files, platform.dataDir / "offline", scope, platform.io)
    val comics = Comics(store, drive, downloads, platform.localOpener, pages, covers, platform.thumbnailer, platform.files, platform.io)
    val driveSync = DriveSync(drive, store)
    private val progressSync = ProgressSync(drive, store, ::deviceId)

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()
    private var syncing: Job? = null
    private var pushing: Job? = null

    init {
        scope.launch { store.get(CACHE_LIMIT)?.toLongOrNull()?.let { pages.setLimit(it) } }
    }

    /** Call when the app opens or returns to the front. */
    fun onForeground() { if (auth.signedIn.value) { sync(); downloads.resume() } }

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
