package app.fukreader.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.devtools.FakeDrive
import app.fukreader.devtools.Samples
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.SimulatedAuth
import app.fukreader.engine.library.Issue
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After

/** Covers from Drive: quick to arrive, and never in the way of the page being read. */
class CoverTest {
    private val drive = FakeDrive(); private val dir = Files.createTempDirectory("covers").toFile(); private val engines = ArrayList<Engine>()
    @After fun close() { engines.forEach { it.scope.cancel() }; drive.close(); dir.deleteRecursively() }
    private fun kotlinx.coroutines.CoroutineScope.cancel() = coroutineContext[kotlinx.coroutines.Job]!!.cancel()

    private fun engine(): Engine {
        val base = dir.toOkioPath() / "d${engines.size}"; val db = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { ComicDb.Schema.create(it) }
        return Engine(Platform(db, FileSystem.SYSTEM, base / "data", base / "cache", driveHttp(), SimulatedAuth(true), { b, _ -> b }, { error("none") }, Dispatchers.IO, drive.url)).also { engines += it }
    }

    /** Requests for pictures. Page lists are looked up in the background, a little at a time, and don't count. */
    private fun downloads() = drive.ranges.count { it.last - it.first > 100_000 }

    private fun page(seed: Int, size: Int) = Random(seed).nextBytes(size)
    private fun cbz(vararg pages: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, b) in pages) Samples.stored(z, n, b) } }.toByteArray()

    /** A RAR 4 archive with its files stored as they are, the way most .cbr files are made. */
    private fun cbr(vararg pages: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o ->
        fun header(type: Int, flags: Int, rest: ByteArray) {
            val b = ByteBuffer.allocate(7 + rest.size).order(ByteOrder.LITTLE_ENDIAN); b.putShort(0).put(type.toByte()).putShort(flags.toShort()).putShort((7 + rest.size).toShort()).put(rest)
            b.putShort(0, CRC32().apply { update(b.array(), 2, b.capacity() - 2) }.value.toShort()); o.write(b.array())
        }
        o.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 7, 0)); header(0x73, 0, ByteArray(6))
        for ((n, b) in pages) {
            val name = n.encodeToByteArray(); val h = ByteBuffer.allocate(25 + name.size).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(b.size).putInt(b.size).put(3).putInt(CRC32().apply { update(b) }.value.toInt()).putInt(0).put(20).put(0x30).putShort(name.size.toShort()).putInt(0x81a4.toInt()).put(name)
            header(0x74, 0x8000, h.array()); o.write(b)
        }
        header(0x7b, 0x4000, ByteArray(0))
    }.toByteArray()

    private suspend fun Engine.issues(folder: String): List<Issue> { driveSync.choose(folder, "Comics", "Comics", emptySet()); sync().join(); return store.library.first { it.loaded && it.titles.isNotEmpty() }.issues }

    @Test fun aScreenOfCovers() = runBlocking {
        val f = drive.folder("Comics"); for (i in 1..12) drive.file("Saga %03d.cbr".format(i), f, bytes = cbr("Saga-000.jpg" to page(i, 1_600_000), "Saga-001.jpg" to page(i + 50, 900_000), "Saga-002.jpg" to page(i + 90, 900_000)))
        val e = engine(); val all = e.issues(f); drive.latencyMs = 450; drive.bytesPerSecond = 12_500_000; drive.resetStats(); var first = 0L
        val t0 = System.nanoTime(); val took = measureTime { all.map { i -> async { e.comics.cover(i).also { if (first == 0L) first = (System.nanoTime() - t0) / 1_000_000 }; Unit } }.awaitAll() }
        println("MEASURED 12 covers of 1.6 MB: all after $took, the first after $first ms, ${downloads()} downloads, ${drive.bytesServed.get() / 1_000_000} MB"); assertTrue(took.inWholeMilliseconds < 5000, "took $took")
        drive.latencyMs = 0; drive.bytesPerSecond = 0
        for ((n, i) in all.withIndex()) assertContentEquals(page(n + 1, 1_600_000), e.comics.cover(i))
    }

    @Test fun oneRequestEachAndTheRightPicture() = runBlocking {
        val f = drive.folder("Comics"); val cover = page(1, 700_000); val other = page(2, 300_000); val big = page(3, 4_000_000)
        drive.file("A 1.cbr", f, bytes = cbr("ComicInfo.xml" to page(9, 3_000), "A-000.jpg" to cover, "A-001.jpg" to other)); drive.file("B 1.cbz", f, bytes = cbz("ComicInfo.xml" to page(9, 9_000), "B-000.jpg" to cover, "B-001.jpg" to other))
        drive.file("C 1.cbr", f, bytes = cbr("C-000.jpg" to big)); drive.file("D 1.cbz", f, bytes = cbz("D-014.jpg" to other, "D-001.jpg" to cover)); drive.file("E 1.cbr", f, bytes = cbz("E-001.jpg" to cover, "E-002.jpg" to other))
        val e = engine(); val all = e.issues(f).associateBy { it.fileName.take(1) }
        for ((name, want, requests) in listOf(Triple("A", cover, 1), Triple("C", big, 2), Triple("D", cover, 2), Triple("E", cover, 2))) {
            drive.resetStats(); assertContentEquals(want, e.comics.cover(all.getValue(name)), name); assertTrue(downloads() <= requests, "$name took ${downloads()} downloads")
        }
        drive.resetStats(); e.comics.cover(all.getValue("A")); assertTrue(downloads() == 0)
        // A .cbz: the cover, then its page list when there is time, so the list can say how many pages it has.
        drive.resetStats(); assertContentEquals(cover, e.comics.cover(all.getValue("B"))); kotlinx.coroutines.withTimeout(10_000) { e.store.library.first { l -> l.issues.first { it.fileName == "B 1.cbz" }.pageCount == 2 } }; assertTrue(downloads() == 1)
    }

    @Test fun coversMakeWayForAPage() = runBlocking {
        val f = drive.folder("Comics"); for (i in 1..8) drive.file("Saga %03d.cbr".format(i), f, bytes = cbr("Saga-000.jpg" to page(i, 2_500_000))); drive.file("Zed 001.cbz", f, bytes = cbz("1.jpg" to page(77, 400_000), "2.jpg" to page(78, 400_000)))
        val e = engine(); val all = e.issues(f); drive.latencyMs = 60; drive.bytesPerSecond = 2_500_000
        val covers = all.filter { "Saga" in it.fileName }.map { i -> async { e.comics.cover(i) } }; delay(700)
        val took = measureTime { e.comics.open(all.first { "Zed" in it.fileName }, e.scope).let { it.focus(0); assertContentEquals(page(77, 400_000), it.bytes(0)) } }
        println("MEASURED page opened while 8 covers load: $took"); assertTrue(took.inWholeMilliseconds < 1500, "the page waited $took behind covers")
        drive.bytesPerSecond = 0; for ((n, c) in covers.awaitAll().withIndex()) assertContentEquals(page(n + 1, 2_500_000), c) // interrupted, yet whole
    }

    @Test fun theShelfIsReadyBeforeAnyoneLooks() = runBlocking {
        val f = drive.folder("Comics"); val arc = drive.folder("Arc", f); for (i in 1..9) drive.file("%03d ${listOf("Saga", "Thor", "Hulk")[i % 3]} %03d (2015).cbr".format(i, i), arc, bytes = cbr("x-000.jpg" to page(i, 50_000)))
        val e = engine(); val all = e.issues(f); val lib = e.store.library.first { it.loaded && it.titles.isNotEmpty() }; e.makeCovers(lib)
        kotlinx.coroutines.withTimeout(10_000) { while (!lib.series.all { e.comics.hasCover(it.cover) }) delay(20) }; delay(200); assertTrue(all.count { e.comics.hasCover(it) } == 3, "only one per series, to save data")
        e.coversAhead(all); kotlinx.coroutines.withTimeout(10_000) { while (!all.all { e.comics.hasCover(it) }) delay(20) }
    }

    /** 24 pages in the given order, as scan groups name them: "Saga 001-000.jpg" is the cover. */
    private fun issue(seed: Int, order: List<Int> = (0..23).toList(), size: Int = 1_800_000) = cbr(*order.map { "Saga 001-%03d.jpg".format(it) to page(seed * 100 + it, size) }.toTypedArray())

    @Test fun openingTakesMoments() = runBlocking {
        val f = drive.folder("Comics"); val order = (0..23).shuffled(Random(5)); for (i in 1..3) drive.file("Saga 00$i.cbr", f, bytes = issue(i, if (i == 3) order else (0..23).toList()))
        val e = engine(); val all = e.issues(f); drive.latencyMs = 450; drive.bytesPerSecond = 12_500_000
        suspend fun open(i: Issue, n: Int) = measureTime { e.comics.open(i, e.scope).let { it.focus(0); assertTrue(it.count == 24); assertContentEquals(page(n * 100, 1_800_000), it.bytes(0)) } }
        drive.resetStats(); val cold = open(all[0], 1); println("MEASURED opening a 43 MB .cbr never seen before: $cold, ${drive.requests.get()} requests, ${drive.bytesServed.get() / 1_000_000} MB")
        assertTrue(cold.inWholeMilliseconds < 6000, "took $cold")
        e.comics.cover(all[1]); val ready = measureTime { kotlinx.coroutines.withTimeout(40_000) { e.store.library.first { l -> l.issues.first { it.id == all[1].id }.pageCount == 24 } } }
        val warm = open(all[1], 2); println("MEASURED opening it once its cover has been on screen: $warm (page list ready $ready after the cover)"); assertTrue(warm.inWholeMilliseconds < 500, "took $warm")
        println("MEASURED opening one with its pages stored in random order: ${open(all[2], 3)}")
    }

    @Test fun theCoverIsAlwaysPageOne() = runBlocking {
        val f = drive.folder("Comics"); fun p(n: Int) = page(900 + n, 120_000)
        fun names(form: String, vararg n: Int) = n.map { form.format(it) to p(it) }.toTypedArray()
        val files = linkedMapOf(
            "In order" to cbr(*names("A 001-%03d.jpg", 0, 1, 2, 3)), "Shuffled" to cbr(*names("A 001-%03d.jpg", 7, 3, 1, 0, 5, 2)), "Shuffled zip" to cbz(*names("A 001-%03d.jpg", 7, 3, 1, 0, 5, 2)),
            "From one" to cbr(*names("P%05d.jpg", 1, 2, 3)), "Cover last" to cbr(*names("A 013-%03d.jpg", 1, 2, 3, 4, 0)), "Cover last zip" to cbz(*names("A 013-%03d.jpg", 1, 2, 3, 4, 0)), "One before zero" to cbr(*names("A 001-%03d.jpg", 1, 0, 2)), "One, then shuffled" to cbr(*names("A 001-%03d.jpg", 1, 5, 3, 0)), "Second cover first" to cbr("A 001-000b.jpg" to p(50), "A 001-000a.jpg" to p(0), "A 001-001.jpg" to p(1)),
            "One page" to cbr("A-001.jpg" to p(1)), "No numbers" to cbr("b.jpg" to p(2), "a.jpg" to p(1), "c.jpg" to p(3)), "Years" to cbr("A (2015).jpg" to p(9), "A (2014).jpg" to p(1)),
        )
        files.entries.forEachIndexed { i, (n, b) -> drive.file("$n ${if ("zip" in n) "x.cbz" else "x.cbr"}", f, bytes = b) }
        val e = engine(); val all = e.issues(f).associateBy { it.fileName.substringBefore(" x.") }
        for (n in files.keys) { val i = all.getValue(n); val c = e.comics.cover(i); val l = e.comics.open(i, e.scope).also { it.focus(0) }; assertContentEquals(l.bytes(0), c, "$n: the cover is not the page the issue opens with"); assertContentEquals(if (n in listOf("From one", "One page", "No numbers", "Years")) p(1) else p(0), c, n) }
    }

    @Test fun wrongCoversFromEarlierVersionsAreReplaced() = runBlocking {
        val f = drive.folder("Comics"); drive.file("Good 1.cbr", f, bytes = issue(1, size = 90_000)); drive.file("Bad 1.cbr", f, bytes = issue(2, listOf(4, 2, 0, 1, 3), 90_000))
        val e = engine(); val all = e.issues(f); val store = app.fukreader.engine.cache.PageStore(FileSystem.SYSTEM, dir.toOkioPath() / "d0" / "cache" / "covers", Dispatchers.IO, 1 shl 30)
        for ((i, n) in all.sortedBy { it.fileName }.zip(listOf(204, 100))) store.write("cover/${i.cacheKey}", page(n, 90_000)) // Bad shows page 4
        for (i in all) { assertTrue(!e.comics.hasCover(i)); assertContentEquals(page(if ("Bad" in i.fileName) 200 else 100, 90_000), e.comics.cover(i)); assertTrue(e.comics.hasCover(i)) }
    }
}
