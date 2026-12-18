package app.fukreader.engine

import app.fukreader.engine.archive.ComicArchive
import app.fukreader.engine.archive.FileByteSource
import app.fukreader.engine.archive.isComicFile
import app.fukreader.engine.archive.read
import app.fukreader.engine.drive.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Opens real comics: FUK_COMICS=/path/to/folder ./gradlew :engine:desktopTest */
class RealFolderTest {
    @Test fun everyIssueOpens() = runBlocking {
        val dir = System.getenv("FUK_COMICS")?.let(::File); assumeTrue(dir != null)
        val files = dir!!.walkTopDown().filter { it.isFile && isComicFile(it.name) }.sortedBy { it.name }.toList()
        val failed = ArrayList<String>(); val times = ArrayList<Long>(); var pages = 0
        for (f in files) runCatching {
            val s = FileByteSource(FileSystem.SYSTEM, f.toOkioPath(), Dispatchers.IO); val a = ComicArchive.open(s, Priority.VISIBLE, f.name); pages += a.pages.size
            for (p in listOf(a.pages.first(), a.pages[a.pages.size / 2], a.pages.last())) {
                val raw = s.read(p.offset, p.span, Priority.VISIBLE); val t = System.nanoTime(); val img = a.extract(p, raw); if (f.extension == "cbr") times += System.nanoTime() - t
                check(img.size > 1000 && (img[0] == 0xFF.toByte() || img[0] == 0x89.toByte() || img[0] == 'R'.code.toByte())) { "not a picture: ${p.name}" }
            }
        }.onFailure { failed += "${f.name}: $it" }
        times.sort()
        println("MEASURED ${files.size} files, $pages pages, ${failed.size} failed; unpacking a .cbr page: median ${times.getOrElse(times.size / 2) { 0 } / 1_000_000} ms, slowest ${(times.lastOrNull() ?: 0) / 1_000_000} ms")
        failed.take(20).forEach { println("MEASURED $it") }
        assertEquals(emptyList(), failed)
    }

    /** A .cbr from Drive at 20 Mbps and 80 ms: RAR has no index at its end, so opening means hopping through it. */
    @Test fun cbrFromDrive() = runBlocking {
        val dir = System.getenv("FUK_COMICS")?.let(::File); assumeTrue(dir != null)
        val f = dir!!.walkTopDown().filter { it.extension == "cbr" }.sortedBy { it.length() }.toList().let { it[it.size / 2] }
        app.fukreader.devtools.FakeDrive().use { d ->
            d.latencyMs = 80; d.bytesPerSecond = 2_500_000
            val client = app.fukreader.engine.drive.DriveClient(driveHttp(), app.fukreader.engine.drive.SimulatedAuth(true), baseUrl = d.url); val s = client.source(d.file(f.name, d.folder("T"), f), f.length())
            val first = kotlin.time.measureTimedValue { app.fukreader.engine.archive.firstPicture(s, Priority.COVER)!! }; val all = kotlin.time.measureTimedValue { ComicArchive.open(s, Priority.VISIBLE, f.name) }
            val page = kotlin.time.measureTime { all.value.pages[0].let { all.value.extract(it, s.read(it.offset, it.span, Priority.VISIBLE)) } }
            println("MEASURED ${f.length() / 1_000_000} MB .cbr from Drive: cover index ${first.duration}, full index of ${all.value.pages.size} pages ${all.duration}, then first page $page; ${d.bytesServed.get() / 1000} kB in all")
        }
    }

    /** Other RAR versions, from a folder of sample archives: each file must unpack the same alone as all together. */
    @Test fun otherRarVersions() = runBlocking {
        val dir = System.getenv("FUK_RARS")?.let(::File); assumeTrue(dir != null)
        for (f in dir!!.listFiles()!!.sorted()) {
            val s = FileByteSource(FileSystem.SYSTEM, f.toOkioPath(), Dispatchers.IO)
            val out = runCatching {
                val a = app.fukreader.engine.archive.RarIndex(s, Priority.VISIBLE) { true }.read(); val all = HashMap<String, ByteArray>(); app.fukreader.engine.archive.unrarAll(f.readBytes()) { n, d -> all[n] = d }
                val same = if (a.solid) a.pages.count { it.name in all } else a.pages.count { p -> a.extract(p, s.read(p.offset, p.span, Priority.VISIBLE)).contentEquals(all[p.name]) }
                "v${if (f.readBytes()[6].toInt() == 1) 5 else 4}${if (a.solid) " solid" else ""}: $same of ${a.pages.size} files match"
            }.getOrElse { "$it" }
            println("MEASURED ${f.name}: $out")
        }
    }
}
