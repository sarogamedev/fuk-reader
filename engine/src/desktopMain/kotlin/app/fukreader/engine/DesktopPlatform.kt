package app.fukreader.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.archive.FileByteSource
import app.fukreader.engine.library.Thumbnailer
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.io.File
import java.util.Properties

fun desktopPlatform(data: File, cache: File, auth: DriveAuth, thumbnailer: Thumbnailer, driveUrl: String = "https://www.googleapis.com"): Platform {
    data.mkdirs()
    val driver = JdbcSqliteDriver("jdbc:sqlite:${File(data, "library.db").path}", Properties().apply { put("journal_mode", "WAL"); put("synchronous", "NORMAL"); put("busy_timeout", "5000") }, ComicDb.Schema)
    return Platform(
        driver, FileSystem.SYSTEM, data.toOkioPath(), cache.toOkioPath(), driveHttp(), auth, thumbnailer,
        { FileByteSource(FileSystem.SYSTEM, it.toPath(), Dispatchers.IO) }, Dispatchers.IO, driveUrl,
    )
}
