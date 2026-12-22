package app.fukreader.engine

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.fukreader.db.ComicDb
import app.fukreader.devtools.FakeDrive
import app.fukreader.devtools.Samples
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.IssueName
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.OfflineState
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LibraryTest {
    private val server = FakeDrive()
    private val dir = Files.createTempDirectory("lib").toFile()
    private val engines = ArrayList<Engine>()

    private class TestAuth : DriveAuth {
        override val configured = true
        override val signedIn = MutableStateFlow(true)
        override suspend fun signIn() = Unit
        override suspend fun signOut() = Unit
        override suspend fun token(stale: String?) = "t"
    }

    private fun device(name: String): Engine {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { ComicDb.Schema.create(it) }
        val base = dir.toOkioPath() / name
        return Engine(Platform(driver, FileSystem.SYSTEM, base / "data", base / "cache", HttpClient(OkHttp), TestAuth(),
            { b, _ -> b }, { error("none") }, Dispatchers.IO, server.url)).also { engines += it }
    }

    @After fun close() { engines.forEach { it.scope.cancel() }; server.close(); dir.deleteRecursively() }

    private fun comic(seed: Int, pages: Int = 6, size: Int = 20_000) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> for (i in 1..pages) Samples.stored(z, "$i.jpg", Random(seed * 100 + i).nextBytes(size)) }
    }.toByteArray()

    private suspend fun Engine.ok(): Library { sync().join(); assertIs<SyncStatus.Idle>(status.value, status.value.toString()); return store.library.first() }
    private suspend fun Engine.issue(name: String): Issue = store.library.first().issues.first { it.fileName == name }

    @Test fun names() {
        fun n(file: String, title: String = "X") = IssueName.parse(file, title).number
        assertEquals("#08", n("Neon Saints 008.cbz", "Neon Saints")); assertEquals("#12", n("Saga 012 (2013) (digital) (Son of Ultron).cbz"))
        assertEquals("#10.5", n("One Piece v02 ch. 10.5.cbz")); assertEquals("#03", n("Spider-Man 2099 #3.CBZ")); assertEquals("#04", n("Title 2099 004.cbz", "Title 2099"))
        assertEquals("#02", n("Akira vol 2.cbz")); assertEquals(null, n("Watchmen (1987).cbz")); assertEquals("#100", n("batman_100.cbz"))
        assertEquals("Saga", IssueName.series("Saga 012 (2013) (digital).cbz")); assertEquals("One Piece", IssueName.series("One_Piece - v02 ch. 10.5.cbz")); assertEquals("Watchmen", IssueName.series("Watchmen (1987).cbz"))
        assertEquals("Watchmen (1987)", IssueName.parse("Watchmen (1987).cbz", "X").stem)
    }

    @Test fun scanThenFollowChanges() = runBlocking {
        val comics = server.folder("Comics"); val a = server.folder("Alpha", comics); val b = server.folder("Beta", comics); val skip = server.folder("Skip", comics)
        val a1 = server.file("Alpha 001.cbz", a, bytes = comic(1)); server.file("Alpha 002.cbz", a, bytes = comic(2)); server.file("notes.txt", a, bytes = ByteArray(5))
        server.file("Beta 010.cbz", server.folder("Season 1", b), bytes = comic(3)); server.file("no.cbz", skip, bytes = comic(4)); server.file("loose.cbz", comics, bytes = comic(5))
        val e = device("one")
        e.driveSync.choose(comics, "Comics", "My Drive › Comics", setOf(skip))
        var lib = e.ok()
        assertEquals(setOf("Alpha" to 2, "Beta" to 1, "Loose issues" to 1), lib.titles.map { it.name to it.issues.size }.toSet())
        assertEquals(0, lib.fresh.size); assertEquals("My Drive › Comics › Alpha", lib.titles.first { it.name == "Alpha" }.path)

        // New file, new folder, deletion, replacement, a file elsewhere in Drive.
        server.file("Alpha 003.cbz", a, bytes = comic(6)); val g = server.folder("Gamma", comics); server.file("Gamma 1.cbz", g, bytes = comic(7))
        server.remove(a1); server.file("other.cbz", server.folder("Elsewhere"), bytes = comic(8)); server.file("no2.cbz", skip, bytes = comic(9))
        val before = e.issue("Alpha 002.cbz").version; server.replace(e.issue("Alpha 002.cbz").id, comic(20)); server.resetStats()
        lib = e.ok()
        assertEquals(setOf("Alpha" to 2, "Beta" to 1, "Gamma" to 1, "Loose issues" to 1), lib.titles.map { it.name to it.issues.size }.toSet())
        assertEquals(setOf("Alpha 003.cbz", "Gamma 1.cbz"), lib.fresh.map { it.fileName }.toSet())
        assertTrue(before != e.issue("Alpha 002.cbz").version)
        server.remove(b); lib = e.ok(); assertEquals(setOf("Alpha", "Gamma", "Loose issues"), lib.titles.map { it.name }.toSet())
    }

    @Test fun positionsTravelBetweenDevices() = runBlocking {
        val f = server.folder("Comics"); server.file("A 1.cbz", f, bytes = comic(1)); server.file("A 2.cbz", f, bytes = comic(2))
        val phone = device("phone"); val mac = device("mac")
        for (e in listOf(phone, mac)) { e.driveSync.choose(f, "Comics", "Comics", emptySet()); e.ok() }
        assertEquals("Comics", mac.store.library.first().titles.single().name)
        val one = phone.issue("A 1.cbz").id; val two = phone.issue("A 2.cbz").id
        phone.store.savePosition(one, 3, 6); phone.store.setBookmark(one, 2, true); phone.ok(); mac.ok()
        assertEquals(3, mac.issue("A 1.cbz").position!!.page); assertEquals(listOf(2), mac.store.bookmarks(one).first())
        // Both read at once, different issues; then the Mac goes further in the first.
        delay(5); mac.store.savePosition(one, 5, 6); phone.store.savePosition(two, 1, 6); phone.ok(); mac.ok(); phone.ok()
        for (e in listOf(phone, mac)) { assertTrue(e.issue("A 1.cbz").isRead); assertEquals(1, e.issue("A 2.cbz").position!!.page) }
        // Removing a bookmark travels too, and an older position never wins.
        mac.store.setBookmark(one, 2, false); mac.ok(); phone.ok(); assertEquals(emptyList(), phone.store.bookmarks(one).first())
    }

    @Test fun offlineCopyReadsWithoutNetwork() = runBlocking {
        val f = server.folder("Comics"); val bytes = comic(1, pages = 8, size = 900_000); server.file("A 1.cbz", f, bytes = bytes)
        val e = device("d"); e.driveSync.choose(f, "Comics", "Comics", emptySet()); e.ok()
        server.dropNext.set(1)
        e.downloads.add(listOf(e.issue("A 1.cbz")))
        withTimeout(10.seconds) { e.store.library.first { l -> l.issues.single().offline == OfflineState.READY } }
        server.close()
        val reader = CoroutineScope(e.scope.coroutineContext + Job())
        val l = withTimeout(3.seconds) { e.comics.open(e.issue("A 1.cbz"), reader) }; l.focus(7)
        assertContentEquals(Random(108).nextBytes(900_000), withTimeout(3.seconds) { l.bytes(7) })
        reader.cancel() // as leaving the reader does; Windows can't delete the file before it is closed
        e.downloads.remove(listOf(e.issue("A 1.cbz"))); assertEquals(0, e.downloads.usedBytes()); assertEquals(OfflineState.NONE, e.issue("A 1.cbz").offline)
    }

    @Test fun readingListNames() {
        val n = IssueName.all(listOf("036 Old Man Logan 001 (2015) (5 covers) (digital).cbz", "118 Armor Wars 0.5 (Toys 'R' Us Giveaway) (2015) GetComics.INFO.cbz", "184 Spider-Island 02 (of 05) A story (2015).cbz",
            "142 1872 003 (2015) (digital).cbz", "131 1602 Witch Hunter Angela 004 (2015).cbz", "086 X-Men '92 001 (2015) (F).cbr", "081 Where Monsters Dwell Vol 2 001(2015)(Digital).cbr", "080 Secret Wars 2099 05 (of 05) (2015).cbr"), "Secret Wars (Story Arc)").map { it.full }
        assertEquals(listOf("Old Man Logan #01", "Armor Wars #0.5", "Spider-Island #02 A story", "1872 #03", "1602 Witch Hunter Angela #04", "X-Men '92 #01", "Where Monsters Dwell #01", "Secret Wars 2099 #05"), n)
        assertEquals(listOf(null, "#02"), IssueName.all(listOf("Saga 001.cbz", "Saga 002.cbz"), "Saga").map { it.full ?: it.number }.let { listOf(null, it[1]) })
        assertEquals(listOf("#01", "#02", "#03"), IssueName.all(listOf("01 Saga 001.cbz", "02 Saga 002.cbz", "03 Saga 003.cbz"), "Saga").map { it.number })
    }

    @Test fun foldersOnThisDevice() = runBlocking {
        val e = device("local"); val root = dir.resolve("Arc"); val inner = root.resolve("Arc (2015)").apply { mkdirs() }
        fun put(d: java.io.File, name: String, seed: Int) = d.resolve(name).also { d.mkdirs(); it.writeBytes(comic(seed)) }
        for (i in 1..5) put(inner, "00$i Series $i 001.cbz", i)
        val one = put(inner, "006 Series 1 002.cbr", 6)
        // The old way: picked as single files, and partly read.
        e.store.addFiles(listOf(one).map { app.fukreader.engine.library.LocalFile(it.name, it.path, null, it.length(), it.lastModified()) })
        e.store.savePosition(e.store.library.first().issues.single().id, 3, 6)
        suspend fun add(f: java.io.File) = listFolder(f.path)!!.let { e.store.putFolder(app.fukreader.engine.library.LocalRoot(f.path, f.name), it, true) }
        suspend fun titles() = e.store.library.first().titles
        add(root)
        val t = titles().single(); assertEquals("Arc (2015)", t.name); assertEquals((1..5).map { "Series $it #01" } + "Series 1 #02", t.issues.map { it.label }); assertEquals(3, t.issues.last().position!!.page)
        // A second folder, with two titles in it.
        val more = dir.resolve("More"); put(more.resolve("Saga"), "Saga 001.cbz", 20); put(more.resolve("Saga/Extras"), "Saga 002.cbz", 21); put(more.resolve("Paper Girls"), "Paper Girls 01.cbz", 22); add(more)
        assertEquals(setOf("Arc (2015)" to 6, "Saga" to 2, "Paper Girls" to 1), titles().map { it.name to it.issues.size }.toSet())
        // Removing hides for good, also after looking through the folder again; adding it again brings it back.
        e.store.remove(listOf(t.issues[0]), titles().filter { it.name == "Saga" })
        suspend fun again() { for (r in e.store.folders.first()) e.store.putFolder(r, listFolder(r.location)!!, false) }
        again(); assertEquals(setOf("Arc (2015)" to 5, "Paper Girls" to 1), titles().map { it.name to it.issues.size }.toSet())
        put(inner, "007 Series 9 001.cbz", 30); again(); assertEquals(listOf("Series 9 #01"), e.store.library.first().fresh.map { it.label })
        e.store.remove(emptyList(), titles().filter { it.name == "Paper Girls" }); assertEquals(1, e.store.folders.first().size); add(more); assertEquals(3, titles().size)
        e.store.remove(emptyList(), titles()); assertEquals(0, titles().size); assertEquals(0, e.store.folders.first().size); assertTrue(one.exists())
        add(root); assertEquals(7, titles().single().issues.size)
    }

    @Test fun removedDriveTitlesStayAway() = runBlocking {
        val c = server.folder("Comics"); val a = server.folder("Alpha", c); server.file("Alpha 1.cbz", a, bytes = comic(1)); server.file("Beta 1.cbz", server.folder("Beta", c), bytes = comic(2))
        val e = device("r"); e.driveSync.choose(c, "Comics", "Comics", emptySet()); var lib = e.ok(); e.store.remove(emptyList(), lib.titles.filter { it.name == "Alpha" })
        server.file("Alpha 2.cbz", a, bytes = comic(3)); lib = e.ok(); assertEquals(listOf("Beta"), lib.titles.map { it.name }); assertEquals(1, e.store.hiddenCount.first())
        e.store.restoreHidden(); assertEquals(2, e.store.library.first().titles.size)
    }

    @Test fun coversAreFetchedOnce() = runBlocking {
        val f = server.folder("Comics"); server.file("A 1.cbz", f, bytes = comic(1)); val e = device("c"); e.driveSync.choose(f, "Comics", "Comics", emptySet()); e.ok()
        val i = e.issue("A 1.cbz"); assertContentEquals(Random(101).nextBytes(20_000), e.comics.cover(i)); withTimeout(10.seconds) { e.store.library.first { l -> l.issues.single().pageCount == 6 } }
        server.resetStats(); e.comics.cover(i); assertEquals(0, server.requests.get())
    }
}
