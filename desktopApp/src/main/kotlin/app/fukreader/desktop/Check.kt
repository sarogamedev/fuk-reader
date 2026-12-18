package app.fukreader.desktop

import okio.Path.Companion.toOkioPath
import app.fukreader.engine.Engine
import app.fukreader.engine.GoogleDesktopAuth
import app.fukreader.engine.Keychain
import app.fukreader.engine.desktopPlatform
import app.fukreader.engine.driveHttp
import app.fukreader.engine.archive.read
import app.fukreader.engine.drive.Priority
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.library.holdings
import app.fukreader.ui.platform.shrinkImage
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * "./gradlew :desktopApp:run -Pmeasure=/some/folder" times covers and opening with your own Google Drive, and writes the covers
 * to that folder to look at. Works on a copy of the library with an empty cache, and saves no reading positions.
 */
fun check(out: File) = runBlocking {
    val home = File(System.getProperty("user.home")); val dir = Files.createTempDirectory("check").toFile()
    val data = File(dir, "data").apply { mkdirs() }; File(home, "Library/Application Support/app.fukreader").listFiles()!!.filter { it.name.startsWith("library.db") }.forEach { it.copyTo(File(data, it.name)) }
    val ids = Properties().apply { object {}.javaClass.getResourceAsStream("/oauth.properties")?.use { load(it) } }
    val auth = GoogleDesktopAuth(ids.getProperty("clientId", ""), ids.getProperty("clientSecret", ""), driveHttp(), Keychain("app.fukreader"), { error("not signed in") })
    val e = Engine(desktopPlatform(data, File(dir, "cache"), auth, { b, w -> shrinkImage(b, w) }))
    fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000
    try {
        check(auth.signedIn.value) { "Sign in to Google Drive in the app first" }
        val lib = e.store.library.first { it.loaded }; val series = lib.series.filter { it.source == SourceKind.DRIVE }; println("CHECK ${lib.issues.size} issues, ${series.size} series")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        suspend fun open(i: Issue): String { val t = System.nanoTime(); val l = e.comics.open(i, scope); val list = ms(t); l.focus(0); val b = l.bytes(0); return "${ms(t)} ms (page list $list ms, ${l.count} pages, first page ${b.size / 1024} kB)" }
        System.getProperty("fukreader.measure.only")?.let { q -> // "-Ponly=Surfer": just the covers of issues with that in their name
            out.mkdirs(); for (i in lib.issues.filter { q in it.fileName }) { val t = System.nanoTime(); File(out, i.fileName + ".jpg").writeBytes(e.comics.cover(i)); println("CHECK cover after ${ms(t)} ms: ${i.fileName}") }; return@runBlocking
        }
        System.getProperty("fukreader.measure.series")?.let { // "-Pseries=/a/file.json": looks up every series at comics.org, keeping the answers in that file
            val f = app.fukreader.engine.library.SeriesFacts(driveHttp(), okio.FileSystem.SYSTEM, File(it).toOkioPath(), Dispatchers.IO, e.scope); f.want(lib.series); f.enabled.value = true; val t = System.nanoTime(); var last = -1; var still = 0
            while (still < 60) { kotlinx.coroutines.delay(500); val n = f.facts.value.size; if (n == last) still++ else { still = 0; last = n }; if (n > 0 && f.left.value == 0) break }
            println("CHECK ${f.facts.value.size} of ${lib.series.size} series known after ${ms(t) / 1000} s")
            for (s in lib.series) { val h = s.holdings(f.facts.value[s.factKey]); println("CHECK ${s.name} | here ${h?.first}-${h?.last} | " + (h?.fact?.let { x -> "${x.name}, ${x.publisher} ${x.began}-${x.ended ?: ""}, ${x.count} issues, ${x.format} | " + if (h.disagrees) "DISAGREES" else if (h.complete) "complete" else "missing ${h.missingText}" } ?: if (s.factKey in f.facts.value) "not found" else "not asked yet")) }
            return@runBlocking
        }
        run { // what the connection can do
            val s = lib.issues.filter { it.source == SourceKind.DRIVE }.shuffled(); suspend fun get(i: Issue, at: Long, n: Long) = e.drive.source(i.id, i.size).read(at, n, Priority.OPEN)
            get(s[0], 0, 1024); println("CHECK 1 kB, one after another, same file: ${(1..6).map { k -> val t = System.nanoTime(); get(s[0], k * 2_000_000L, 1024); ms(t) }} ms, different files: ${(1..5).map { k -> val t = System.nanoTime(); get(s[k], 5_000_000, 1024); ms(t) }} ms")
            for (n in listOf(8, 24)) { val t = System.nanoTime(); val each = (0 until n).map { k -> async { val t1 = System.nanoTime(); get(s[k % 4 + 6], 1_000_000L * (k + 1), 1024); ms(t1) } }.awaitAll(); println("CHECK 1 kB, $n at once: all after ${ms(t)} ms, each ${each.sorted()}") }
            for (n in listOf(1, 3, 6, 12)) { val t = System.nanoTime(); (0 until n).map { k -> async { get(s[k + 20 + n], 0, 1_600_000) } }.awaitAll(); println("CHECK 1.6 MB, $n at once: ${ms(t)} ms, ${1600L * n * 8 / ms(t)} Mbit/s") }
        }
        if (System.getProperty("fukreader.measure.line") != null) return@runBlocking
        val cold = listOf(".cbr", ".cbz").mapNotNull { x -> lib.issues.filter { it.source == SourceKind.DRIVE && it.fileName.endsWith(x) }.shuffled().firstOrNull() }
        for (i in cold) println("CHECK opened without its cover: ${open(i)} ${i.fileName}")
        out.mkdirs()
        for ((n, screen) in series.map { it.cover }.chunked(12).withIndex()) {
            val t = System.nanoTime(); val times = screen.mapIndexed { k, i -> async { runCatching { e.comics.cover(i) }.onSuccess { File(out, "%02d.jpg".format(n * 12 + k)).writeBytes(it) }.fold({ ms(t) }, { println("CHECK FAILED ${i.fileName}: $it"); -1L }) } }.awaitAll()
            println("CHECK screen ${n + 1}: ${times.sorted().joinToString(" ")} ms")
        }
        run { val t = System.nanoTime(); e.makeCovers(lib); while (lib.issues.any { !e.comics.hasIndex(it) } && ms(t) < 400_000) kotlinx.coroutines.delay(250); println("CHECK page lists of the whole library: ${lib.issues.count { e.comics.hasIndex(it) }} of ${lib.issues.size} after ${ms(t) / 1000} s") }
        for (i in lib.issues.filter { i -> series.none { it.cover.id == i.id } }.shuffled().take(4)) println("CHECK opened with only its page list ready: ${open(i)} ${i.fileName}")
        for (i in series.map { it.cover }.shuffled().take(4)) println("CHECK opened after its cover: ${open(i)} ${i.fileName}")
        series.forEachIndexed { k, s -> println("CHECK %02d %s | %s".format(k, s.name, s.holdings(null)?.let { if (it.complete) "complete, ${it.total}" else "missing [${it.missingText}] of ${it.total}, ${it.first}-${it.last}" })) }
        scope.cancel()
    } finally { e.scope.cancel(); dir.deleteRecursively() }
}
