package app.fukreader.engine

import app.fukreader.devtools.FakeDrive
import app.fukreader.devtools.Samples
import app.fukreader.engine.archive.ComicArchive
import app.fukreader.engine.archive.CorruptArchive
import app.fukreader.engine.archive.NaturalOrder
import app.fukreader.engine.cache.PageLoader
import app.fukreader.engine.cache.PageState
import app.fukreader.engine.cache.PageStore
import app.fukreader.engine.drive.DriveClient
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.drive.RequestGate
import app.fukreader.engine.drive.SignInRequired
import app.fukreader.engine.drive.TokenProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class StreamingTest {
    private val drive = FakeDrive()
    private val http = HttpClient(OkHttp)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = Files.createTempDirectory("pages").toFile()
    private val store = PageStore(FileSystem.SYSTEM, dir.toOkioPath(), Dispatchers.IO, 500_000_000)
    private var token = "good"
    private val client = DriveClient(http, object : TokenProvider {
        override suspend fun token(stale: String?): String { if (stale == token && stale == "old") token = "good"; return token }
    }, baseUrl = drive.url, firstBackoffMs = 10)

    @After fun close() { scope.cancel(); http.close(); drive.close(); dir.deleteRecursively() }

    private fun page(i: Int, size: Int = 50_000) = Random(i).nextBytes(size)

    private fun zip(n: Int, deflate: Boolean = false, size: Int = 50_000, comment: Int = 0) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z ->
            for (i in n downTo 1) { // stored in reverse, to prove sorting
                if (deflate) { z.putNextEntry(ZipEntry("Book/page $i.jpg")); z.write(page(i, size)); z.closeEntry() }
                else Samples.stored(z, "Book/page $i.jpg", page(i, size))
            }
            Samples.stored(z, "__MACOSX/Book/._page 1.jpg", ByteArray(10)); Samples.stored(z, "ComicInfo.xml", ByteArray(99)); Samples.stored(z, "Book/.hidden.png", ByteArray(9))
            if (comment > 0) z.setComment("x".repeat(comment))
        }
    }.toByteArray()

    private fun upload(bytes: ByteArray): Pair<String, Long> = drive.file("c${bytes.size}.cbz", drive.folder("T"), bytes = bytes) to bytes.size.toLong()
    private suspend fun open(bytes: ByteArray) = upload(bytes).let { (id, n) -> client.source(id, n).let { it to ComicArchive.open(it, Priority.VISIBLE) } }
    private suspend fun loader(bytes: ByteArray) = open(bytes).let { (s, a) -> PageLoader(scope, a, s, store, "k${bytes.size}") }

    @Test fun naturalOrder() = assertEquals(
        listOf("ch1/2.jpg", "ch1/10.jpg", "ch2/1.jpg", "ch10/1.jpg", "p1.jpg", "p01b.jpg", "P2.jpg", "p10.jpg"),
        listOf("p10.jpg", "ch10/1.jpg", "P2.jpg", "ch1/10.jpg", "p01b.jpg", "ch2/1.jpg", "p1.jpg", "ch1/2.jpg").sortedWith(NaturalOrder),
    )

    @Test fun storedAndDeflated() = runBlocking {
        for (deflate in listOf(false, true)) {
            val l = loader(zip(12, deflate)); assertEquals(12, l.count); l.focus(0)
            for (i in listOf(0, 1, 11)) { l.focus(i); assertContentEquals(page(i + 1), l.bytes(i)) }
        }
    }

    @Test fun fiveHundredPagesAndLongComment() = runBlocking {
        val (_, a) = open(zip(500, size = 900)); assertEquals(500, a.pages.size); assertEquals("Book/page 500.jpg", a.pages.last().name)
        assertEquals(20, open(zip(20, comment = 65_000)).second.pages.size)
        // 3000 pages: an index larger than the first read
        assertEquals(3000, open(zip(3000, size = 40)).second.pages.size)
    }

    @Test fun zip64() = runBlocking {
        // More than 65,535 entries forces a ZIP64 index.
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> for (i in 1..66_000) Samples.stored(z, "$i.txt", ByteArray(1)); Samples.stored(z, "a1.jpg", page(1)) }
        val (s, a) = open(out.toByteArray()); assertEquals(1, a.pages.size)
        assertContentEquals(page(1), PageLoader(scope, a, s, store, "z64").also { it.focus(0) }.bytes(0))
    }

    @Test fun corruptFiles(): Unit = runBlocking {
        assertFailsWith<CorruptArchive> { open(ByteArray(5000)) }
        assertFailsWith<CorruptArchive> { open(zip(5).copyOf(100_000)) }
        // One damaged page must not take the others down.
        val bytes = zip(6); val (_, a) = open(bytes); val hurt = a.pages[2]
        bytes[(hurt.offset + 5000).toInt()] = (bytes[(hurt.offset + 5000).toInt()] + 1).toByte()
        val l = loader(bytes + ByteArray(0)); l.focus(0)
        withTimeout(5.seconds) { for (i in listOf(0, 1, 3, 4)) assertContentEquals(page(i + 1), l.bytes(i)) }
        assertIs<CorruptArchive>((l.state(2).first { it is PageState.Failed } as PageState.Failed).error)
    }

    @Test fun survivesDropsRateLimitsAndExpiredTokens() = runBlocking {
        val l = loader(zip(10)); drive.dropNext.set(2); drive.failNext.set(2); drive.failStatus = 429
        l.focus(0); assertContentEquals(page(1), withTimeout(10.seconds) { l.bytes(0) })
        drive.failStatus = 503; drive.failNext.set(3); l.focus(8); assertContentEquals(page(9), withTimeout(10.seconds) { l.bytes(8) })
        drive.acceptedToken = "good"; token = "old"; assertEquals("Nova Reader", client.user().displayName)
        token = "bad"; assertFailsWith<SignInRequired> { client.user() }; Unit
    }

    @Test fun resumesInsteadOfRestarting() = runBlocking {
        val (id, n) = upload(page(9, 4_000_000)); drive.dropNext.set(1); drive.resetStats(); var got = 0L
        client.download(id, 0, n, Priority.VISIBLE) { _, c -> got += c }
        assertEquals(n, got); assertTrue(drive.ranges[1].first > 1_000_000, "restarted at ${drive.ranges[1].first}")
    }

    @Test fun scrubbingCancelsStaleWork() = runBlocking {
        val l = loader(zip(60, size = 400_000)); drive.latencyMs = 30; drive.bytesPerSecond = 2_500_000; drive.resetStats()
        for (p in 0..50 step 5) { l.focus(p); delay(40) }
        val t = measureTime { l.focus(55); l.bytes(55) }
        assertTrue(t < 1.seconds, "landing page took $t")
        assertTrue(drive.bytesServed.get() < 5_000_000, "served ${drive.bytesServed.get()}")
        assertTrue(drive.maxActive.get() <= 6, "${drive.maxActive.get()} at once")
    }

    @Test fun gateKeepsASlotForVisiblePages() = runBlocking {
        val gate = RequestGate(4); var waited = 0L
        coroutineScope {
            val jobs = List(12) { launch(Dispatchers.Default) { gate.run(Priority.COVER) { delay(300) } } }
            delay(50); val t = System.nanoTime(); gate.run(Priority.VISIBLE) { waited = (System.nanoTime() - t) / 1_000_000 }
            jobs.forEach { it.cancel() }
        }
        assertTrue(waited < 50, "waited $waited ms")
        // Hammer it with cancellations: no slot may leak.
        coroutineScope { List(400) { i -> async(Dispatchers.Default) { runCatching { withTimeout((1..8).random().toLong()) { gate.run(Priority.entries[i % 5]) { delay(3) } } } } }.awaitAll() }
        withTimeout(2.seconds) { List(8) { async { gate.run(Priority.BACKGROUND) { delay(5) } } }.awaitAll() }; Unit
    }

    @Test fun cacheEvictsOldestAndSurvivesRestart() = runBlocking {
        val small = PageStore(FileSystem.SYSTEM, (dir.toOkioPath() / "lru"), Dispatchers.IO, 250)
        for (i in 1..3) small.write("a/$i", ByteArray(100))
        assertTrue(!small.contains("a/1") && small.contains("a/3"))
        val again = PageStore(FileSystem.SYSTEM, (dir.toOkioPath() / "lru"), Dispatchers.IO, 250)
        assertEquals(200, again.size()); assertEquals(100, again.read("a/2")!!.size)
    }

    /**
     * An 80 MB issue at 20 Mbps and 80 ms. Page one may take little longer than its own bytes do;
     * measured against a plain download, because the simulated link runs slower on a busy machine.
     */
    @Test fun firstPageOfABigIssue() = runBlocking {
        val (id, n) = upload(zip(32, size = 2_330_000)); drive.latencyMs = 80; drive.bytesPerSecond = 2_500_000; drive.resetStats()
        lateinit var l: PageLoader
        val t = measureTime {
            val s = client.source(id, n); l = PageLoader(scope, ComicArchive.open(s, Priority.VISIBLE), s, store, "big"); l.focus(0); l.bytes(0)
        }
        val served = drive.bytesServed.get(); scope.coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel() }; delay(300)
        val plain = measureTime { client.download(id, 0, 64 * 1024, Priority.VISIBLE) { _, _ -> }; client.download(id, 0, 2_330_000, Priority.VISIBLE) { _, _ -> } }
        println("MEASURED first page of ${n / 1_000_000} MB issue: $t, ${served / 1000} kB served; a plain download of as much takes $plain")
        assertTrue(t < plain * 1.15 && served < 3_000_000, "took $t against $plain, $served bytes")
    }

    /** The first look round the folder runs while pages are already being written. */
    @Test fun startingUpNeverLosesAPage() = runBlocking {
        val root = dir.toOkioPath() / "start"
        repeat(40) { n ->
            val s = PageStore(FileSystem.SYSTEM, root, Dispatchers.IO, 500_000_000); val old = root / "issue" / "left.1.tmp"
            FileSystem.SYSTEM.createDirectories(root / "issue"); FileSystem.SYSTEM.write(old) { writeUtf8("half a page") }
            coroutineScope { repeat(12) { p -> launch(Dispatchers.IO) { s.write("issue/$n-$p", ByteArray(60_000) { p.toByte() }) } } }
            repeat(12) { p -> assertEquals(60_000, s.read("issue/$n-$p")?.size) }
            assertTrue(!FileSystem.SYSTEM.exists(old)); assertEquals(60_000L * 12 * (n + 1), s.size())
        }
    }
}
