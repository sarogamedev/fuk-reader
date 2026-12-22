package app.fukreader.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.engine.archive.FileByteSource
import app.fukreader.engine.archive.isComicFile
import app.fukreader.engine.library.LocalEntry
import app.fukreader.engine.library.LocalFile
import app.fukreader.engine.library.Thumbnailer
import kotlinx.coroutines.Dispatchers
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import java.io.File
import java.util.Properties

fun desktopPlatform(data: File, cache: File, auth: DriveAuth, thumbnailer: Thumbnailer, driveUrl: String = "https://www.googleapis.com", factsUrl: String = "https://www.comics.org/api/v2"): Platform {
    data.mkdirs()
    val driver = JdbcSqliteDriver("jdbc:sqlite:${File(data, "library.db").path}", Properties().apply { put("journal_mode", "WAL"); put("synchronous", "NORMAL"); put("busy_timeout", "5000") }, ComicDb.Schema)
    return Platform(
        driver, FileSystem.SYSTEM, data.toOkioPath(), cache.toOkioPath(), driveHttp(), auth, thumbnailer,
        { FileByteSource(FileSystem.SYSTEM, it.toPath(), Dispatchers.IO) }, Dispatchers.IO, driveUrl, { listFolder(it) }, factsUrl = factsUrl,
    )
}

/** Every comic under a folder on disk. */
fun listFolder(location: String): List<LocalEntry>? {
    val root = File(location).takeIf { it.isDirectory } ?: return null
    return root.walkTopDown().onEnter { !it.name.startsWith(".") || it == root }.filter { it.isFile && isComicFile(it.name) }
        .map { LocalEntry(it.parentFile.relativeTo(root).invariantSeparatorsPath.split('/').filter(String::isNotEmpty), LocalFile(it.name, it.path, it.parentFile.name, it.length(), it.lastModified())) }.toList()
}
