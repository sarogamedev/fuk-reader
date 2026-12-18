package app.fukreader

import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.Engine
import app.fukreader.engine.Platform
import app.fukreader.engine.archive.ByteSource
import app.fukreader.engine.archive.CorruptArchive
import app.fukreader.engine.archive.isComicFile
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.SimulatedAuth
import app.fukreader.engine.driveHttp
import app.fukreader.engine.library.LocalEntry
import app.fukreader.engine.library.LocalFile
import app.fukreader.ui.platform.shrinkImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.FileInputStream
import java.nio.ByteBuffer

class ReaderApp : Application() {
    /** Shared by the activity and the download worker, so there is only ever one of everything. */
    val engine: Engine by lazy {
        val simulated = BuildConfig.SIMULATED_DRIVE.ifEmpty { null }
        val auth = if (simulated != null) SimulatedAuth(getDatabasePath("library.db").exists()) else GoogleAndroidAuth(this)
        Engine(Platform(
            AndroidSqliteDriver(ComicDb.Schema, this, "library.db"), FileSystem.SYSTEM, filesDir.toOkioPath(), cacheDir.toOkioPath(), driveHttp(), auth,
            { b, w -> shrinkImage(b, w) }, { UriByteSource(this, Uri.parse(it)) }, Dispatchers.IO, simulated ?: "https://www.googleapis.com",
            { listTree(this, Uri.parse(it)) }, quietThreads(), { !getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered },
        )).also { e -> e.scope.launch { e.downloads.active.filter { it }.distinctUntilChanged().collect { DownloadWorker.start(this@ReaderApp) } } }
    }
}

/** A file the person picked, read in place through Android's document provider. Asking the provider for it is slow, so it is asked once. */
private class UriByteSource(app: Application, uri: Uri) : ByteSource {
    private val file = runCatching { app.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: throw CorruptArchive("This file has been moved or deleted")
    private val channel = FileInputStream(file.fileDescriptor).channel
    override val size: Long = file.statSize

    override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) = withContext(Dispatchers.IO) {
        val buf = ByteArray(minOf(256L * 1024, length).toInt()); var done = 0L
        while (done < length) {
            val n = channel.read(ByteBuffer.wrap(buf, 0, minOf(buf.size.toLong(), length - done).toInt()), offset + done)
            if (n <= 0) throw CorruptArchive("The file ends early")
            sink(buf, n); done += n
        }
    }

    override fun close() { runCatching { channel.close() }; runCatching { file.close() } }
}

/** Covers and thumbnails are made here. Background priority: the system hands these threads only what drawing leaves over. */
private fun quietThreads() = Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() / 3).coerceIn(2, 3)) { work ->
    Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "quiet")
}.asCoroutineDispatcher()

/** Every comic under a folder the person gave access to. Null if that access is gone, so nothing is mistaken for deleted. */
private fun listTree(app: Application, tree: Uri): List<LocalEntry>? {
    if (app.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) return null
    val out = ArrayList<LocalEntry>(); val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    fun walk(id: String, path: List<String>): Boolean {
        val below = ArrayList<Pair<String, String>>()
        (app.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null) ?: return false).use { c ->
            while (c.moveToNext()) {
                val child = c.getString(0); val name = c.getString(1) ?: continue
                if (c.getString(2) == Document.MIME_TYPE_DIR) { if (!name.startsWith(".")) below += child to name }
                else if (isComicFile(name)) out += LocalEntry(path, LocalFile(name, DocumentsContract.buildDocumentUriUsingTree(tree, child).toString(), path.lastOrNull(), c.getLong(3), c.getLong(4)))
            }
        }
        return path.size >= 8 || below.all { (child, name) -> walk(child, path + name) }
    }
    return runCatching { out.takeIf { walk(DocumentsContract.getTreeDocumentId(tree), emptyList()) } }.getOrNull()
}
