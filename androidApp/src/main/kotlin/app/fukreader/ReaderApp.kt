package app.fukreader

import android.app.Application
import android.net.Uri
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.Engine
import app.fukreader.engine.Platform
import app.fukreader.engine.archive.ByteSource
import app.fukreader.engine.archive.CorruptArchive
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.SimulatedAuth
import app.fukreader.engine.driveHttp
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
        )).also { e -> e.scope.launch { e.downloads.active.filter { it }.distinctUntilChanged().collect { DownloadWorker.start(this@ReaderApp) } } }
    }
}

/** A file the person picked, read in place through Android's document provider. */
private class UriByteSource(private val app: Application, private val uri: Uri) : ByteSource {
    override val size: Long = app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: throw CorruptArchive("This file has been moved or deleted")

    override suspend fun stream(offset: Long, length: Long, priority: Priority, sink: suspend (ByteArray, Int) -> Unit) = withContext(Dispatchers.IO) {
        val file = app.contentResolver.openFileDescriptor(uri, "r") ?: throw CorruptArchive("This file has been moved or deleted")
        file.use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { ch ->
                val buf = ByteArray(256 * 1024); var done = 0L
                while (done < length) {
                    val n = ch.read(ByteBuffer.wrap(buf, 0, minOf(buf.size.toLong(), length - done).toInt()), offset + done)
                    if (n <= 0) throw CorruptArchive("The file ends early")
                    sink(buf, n); done += n
                }
            }
        }
    }
}
