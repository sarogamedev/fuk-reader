package app.fukreader

import kotlin.math.roundToInt
import java.util.concurrent.TimeUnit
import androidx.profileinstaller.ProfileVerifier
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.fukreader.engine.archive.isComicFile
import app.fukreader.engine.library.LocalFile
import app.fukreader.engine.library.LocalRoot
import app.fukreader.ui.app.App
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Host
import app.fukreader.ui.app.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext

/** Survives rotation and theme changes, so the reader keeps its place. */
class Session : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var activity: MainActivity? = null
    private var built: AppModel? = null
    fun model(app: ReaderApp) = built ?: AppModel(app.engine, object : Host {
        override val deviceName = "this device"
        override suspend fun pickComics() = activity?.pick().orEmpty()
        override suspend fun pickFolders() = activity?.pickFolder().orEmpty()
        override fun openUrl(url: String) { activity?.runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
        override suspend fun about(): String {
            val compiled = withContext(Dispatchers.IO) { runCatching { ProfileVerifier.getCompilationStatusAsync().get(3, TimeUnit.SECONDS).isCompiledWithProfile }.getOrNull() }
            return "FU#K READER ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${activity?.display()?.refreshRate?.roundToInt() ?: "?"} Hz · compile profile: ${when (compiled) { true -> "yes"; false -> "no"; null -> "unknown" }}"
        }
    }, scope).also { built = it }
    override fun onCleared() = scope.cancel()
}

class MainActivity : ComponentActivity() {
    private var signIn: CompletableDeferred<ActivityResult>? = null
    private var picking: CompletableDeferred<List<Uri>>? = null
    private val signInScreen = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { signIn?.complete(it) }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picking?.complete(it) }
    private var pickingFolder: CompletableDeferred<Uri?>? = null
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { pickingFolder?.complete(it) }
    private val notify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        // Ask for the panel's fastest mode; page turns are drawn every frame.
        display()?.supportedModes?.maxByOrNull { it.refreshRate }?.let { m -> window.attributes = window.attributes.apply { preferredRefreshRate = m.refreshRate } }
        // Android 15 slows the screen down for animations it thinks are minor. A turning page isn't.
        if (Build.VERSION.SDK_INT >= 35) window.isFrameRatePowerSavingsBalanced = false
        val app = application as ReaderApp; val session = ViewModelProvider(this)[Session::class.java].also { it.activity = this }
        (app.engine.auth as? GoogleAndroidAuth)?.show = ::showSignIn
        val model = session.model(app); val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        setContent {
            App(model)
            LaunchedEffect(Unit) {
                snapshotFlow { model.screen is Screen.Reader }.collect { if (it) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            LaunchedEffect(Unit) { snapshotFlow { model.immersive }.collect { if (it) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars()) } }
            // Dark clock and battery over the bright title header.
            LaunchedEffect(Unit) { snapshotFlow { model.screen is Screen.Series }.collect { bars.isAppearanceLightStatusBars = it && resources.configuration.screenWidthDp < 840 } }
            LaunchedEffect(Unit) { snapshotFlow { model.downloading.isNotEmpty() }.collect { if (it && Build.VERSION.SDK_INT >= 33) notify.launch(android.Manifest.permission.POST_NOTIFICATIONS) } }
        }
    }

    @Suppress("DEPRECATION")
    fun display() = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay

    override fun onStart() { super.onStart(); (application as ReaderApp).engine.onForeground() }
    override fun onDestroy() { ViewModelProvider(this)[Session::class.java].let { if (it.activity === this) it.activity = null }; super.onDestroy() }

    private suspend fun showSignIn(intent: PendingIntent): Pair<Int, Intent?> {
        val wait = CompletableDeferred<ActivityResult>().also { signIn = it }
        signInScreen.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        return wait.await().let { it.resultCode to it.data }
    }

    suspend fun pick(): List<LocalFile> {
        val wait = CompletableDeferred<List<Uri>>().also { picking = it }
        picker.launch(arrayOf("*/*")) // Android has no common type for .cbz
        val uris = wait.await()
        return withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@use null
                    val name = c.getString(0); if (!isComicFile(name)) null else LocalFile(name, uri.toString(), folderOf(uri), c.getLong(1), 0)
                }
            }.also { if (it.isEmpty() && uris.isNotEmpty()) throw Exception("Only .cbz and .cbr files can be opened") }
        }
    }

    /** "primary:Comics/Saga/Saga 001.cbz" → "Saga". Some providers don't say. */
    private fun folderOf(uri: Uri): String? = runCatching { android.provider.DocumentsContract.getDocumentId(uri).substringAfter(':').split('/').dropLast(1).lastOrNull()?.takeIf { it.isNotEmpty() && it !in setOf("Download", "Documents") } }.getOrNull()

    suspend fun pickFolder(): List<LocalRoot> {
        val wait = CompletableDeferred<Uri?>().also { pickingFolder = it }
        folderPicker.launch(null)
        val uri = wait.await() ?: return emptyList()
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val id = android.provider.DocumentsContract.getTreeDocumentId(uri)
        return listOf(LocalRoot(uri.toString(), id.substringAfter(':').substringAfterLast('/').ifEmpty { "Comics" }))
    }
}
