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
        val l = withTimeout(3.seconds) { e.comics.open(e.issue("A 1.cbz"), e.scope) }; l.focus(7)
        assertContentEquals(Random(108).nextBytes(900_000), withTimeout(3.seconds) { l.bytes(7) })
        e.downloads.remove(listOf(e.issue("A 1.cbz"))); assertEquals(0, e.downloads.usedBytes()); assertEquals(OfflineState.NONE, e.issue("A 1.cbz").offline)
    }

    @Test fun coversAreFetchedOnce() = runBlocking {
        val f = server.folder("Comics"); server.file("A 1.cbz", f, bytes = comic(1)); val e = device("c"); e.driveSync.choose(f, "Comics", "Comics", emptySet()); e.ok()
        val i = e.issue("A 1.cbz"); assertContentEquals(Random(101).nextBytes(20_000), e.comics.cover(i)); assertEquals(6, e.issue("A 1.cbz").pageCount)
        server.resetStats(); e.comics.cover(i); assertEquals(0, server.requests.get())
    }
}
