package app.fukreader.engine

import app.fukreader.devtools.FakeComics
import app.fukreader.devtools.FakeComics.Series
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.IssueName
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SeriesFacts
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.library.Title
import app.fukreader.engine.library.holdings
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.After

/** Whether a series is complete, as the Grand Comics Database has it, without wearing out its welcome. */
class FactsTest {
    private val site = FakeComics(); private val dir = Files.createTempDirectory("facts").toFile(); private val scopes = ArrayList<CoroutineScope>(); private var clock = 1_800_000_000_000
    @After fun close() { scopes.forEach { it.cancel() }; site.close(); dir.deleteRecursively() }
    private val DAY = 24 * 3_600_000L
    private fun facts(on: Boolean = true) = CoroutineScope(SupervisorJob() + Dispatchers.IO).let { s -> scopes += s; SeriesFacts(driveHttp(), FileSystem.SYSTEM, dir.toOkioPath() / "series.json", Dispatchers.IO, s, site.url) { clock }.also { it.enabled.value = on } }
    private fun shelf(vararg files: String): List<Title> {
        val names = IssueName.all(files.toList(), "Arc"); val t = Title("t", "Arc", "Arc", SourceKind.LOCAL, files.mapIndexed { i, f -> Issue(f, "t", "Arc", SourceKind.LOCAL, f, null, 1, f, 0, false, null, null, OfflineState.NONE, null, names[i]) })
        return Library(listOf(t), true).series
    }
    private fun run(name: String, year: Int, vararg n: Int) = n.map { "$name ${"%03d".format(it)} ($year).cbr" }.toTypedArray()
    private suspend fun SeriesFacts.all(shelf: List<Title>) = withTimeout(10_000) { want(shelf); facts.first { f -> shelf.all { it.factKey in f } } }.let { f -> shelf.associate { it.name to it.holdings(f[it.factKey])!! } }

    @Test fun findsTheRightSeriesHoweverItIsWritten() = runBlocking {
        site.series = listOf(
            Series(1, "Secret Wars", 2015, 2016, 9), Series(2, "Secret Wars", 1984, 1985, 12), Series(3, "Secret Wars: Agents of Atlas", 2015, 2015, 1), Series(4, "Amazing Spider-Man: Renew Your Vows", 2015, 2015, 5), Series(5, "Captain Marvel & the Carol Corps", 2015, 2015, 4),
            Series(6, "The Punisher", 2014, 2015, 20), Series(7, "The Punisher", 2016, 2017, 17), Series(8, "Spider-Woman", 2014, 2015, 10), Series(9, "Spider-Woman", 2015, 2017, 17), Series(10, "X-Men '92", 2015, 2015, 4), Series(11, "Saga", 2012, null, 12, "Image"), Series(12, "Saga", 2012, 2014, 30, "Other", "gb"),
            Series(13, "Thor", 2014, 2015, 5, numbers = listOf("1", "2", "3", "4", "4.1")),
        )
        val h = facts().all(shelf(*run("Secret Wars", 2015, 1, 2, 3, 4, 5, 6, 7), *run("Secret Wars", 2016, 8, 9), *run("Secret Wars - Agents of Atlas", 2015, 1), *run("Amazing Spider-Man - Renew Your Vows", 2015, 1, 2, 4, 5), *run("Captain Marvel and the Carol Corps", 2015, 1, 2, 3, 4),
            *run("The Punisher", 2015, 19, 20), *run("Spider-Woman", 2015, 10), *run("X-Men '92", 2015, 1, 2, 3, 4, 5, 6, 7, 8), *run("Saga", 2012, *IntArray(12) { it + 1 }), *run("Nobody Knows This", 2015, 1, 2), *run("Thor", 2014, 1, 2, 3, 4)))
        fun id(n: String) = h.getValue(n).fact?.id
        assertEquals(listOf(1, 3, 4, 5, 6, 8, 10, 11, null, 13), listOf("Secret Wars", "Secret Wars - Agents of Atlas", "Amazing Spider-Man - Renew Your Vows", "Captain Marvel and the Carol Corps", "The Punisher", "Spider-Woman", "X-Men '92", "Saga", "Nobody Knows This", "Thor").map(::id))
        assertTrue(h.getValue("Secret Wars").complete); assertEquals("#03", h.getValue("Amazing Spider-Man - Renew Your Vows").missingText); assertEquals("#01–#18", h.getValue("The Punisher").missingText); assertTrue(h.getValue("Saga").complete)
        assertTrue(h.getValue("X-Men '92").let { it.disagrees && !it.complete && it.missing.isEmpty() }); assertTrue(!h.getValue("Nobody Knows This").complete)
        assertTrue(h.getValue("Thor").complete, "#4.1 is an extra, not a fifth issue")
    }

    @Test fun asksLittleAndNeverTwice() = runBlocking {
        site.series = (1..40).map { Series(it, "Hero $it X", 2015, 2015, 3) }; val shelf = shelf(*(1..40).flatMap { run("Hero $it X", 2015, 1, 2, 3).toList() }.toTypedArray())
        val h = facts().all(shelf); assertTrue(h.values.all { it.complete }); assertTrue(site.asked.size <= 4, "asked ${site.asked.size} times: ${site.asked}")
        val n = site.asked.size; val again = facts(); again.all(shelf); delay(200); assertEquals(n, site.asked.size); assertEquals(0, again.left.value)
        assertTrue(site.asked.none { "Arc" in it || ".cbr" in it }, "only series names and years may leave the device")
    }

    @Test fun looksAgainWhenMoreIsKnown() = runBlocking {
        site.series = listOf(Series(1, "1602: Witch Hunter", 2015, 2015, 4)) + (2..9).map { Series(it, "Hero $it X", 2015, 2015, 3) }
        val h = facts().also { f -> f.want(shelf(*run("1602 Witch Hunter", 2015, 1, 2, 3, 4))); withTimeout(10_000) { f.facts.first { it.size == 1 } } }.let { f -> val all = shelf(*run("1602 Witch Hunter", 2015, 1, 2, 3, 4), *(2..9).flatMap { run("Hero $it X", 2015, 1, 2, 3).toList() }.toTypedArray()); f.want(all); withTimeout(10_000) { f.facts.first { m -> all.all { m[it.factKey]?.found == true } } } }
        assertEquals(1, h.values.first { "1602" in it.name }.id)
    }

    @Test fun onlyOngoingSeriesAreAskedAboutAgain() = runBlocking {
        fun at(saga: Int, ended: Int?) = listOf(Series(1, "Old Man Logan", 2015, 2015, 5), Series(2, "Secret Wars", 2015, 2016, 9), Series(3, "Saga", 2012, ended, saga, "Image"), Series(4, "Hero", 2015, 2015, 2))
        site.series = at(3, null); val shelf = shelf(*run("Old Man Logan", 2015, 1, 2, 3, 4, 5), *run("Secret Wars", 2015, *IntArray(9) { it + 1 }), *run("Saga", 2012, 1, 2, 3), *run("Nobody Knows This", 2015, 1))
        val f = facts(); fun saga() = shelf.first { it.name == "Saga" }.let { it.holdings(f.facts.value[it.factKey])!! }
        f.all(shelf); assertTrue(saga().complete && saga().fact!!.ongoing); val n = site.asked.size
        clock += 20 * DAY; f.want(shelf); delay(400); assertEquals(n, site.asked.size, "asked again too soon")
        // A month on, #4 is out. One question, and only about this series.
        site.series = at(4, null); clock += 15 * DAY; f.want(shelf); withTimeout(10_000) { f.facts.first { m -> m.values.any { it.name == "Saga" && it.count == 4 } } }; delay(300)
        assertEquals("#04", saga().missingText); site.asked.drop(n).let { new -> assertTrue(new.size <= 2 && new.all { "/series/3/" in it || "series=3" in it }, "$new") }
        // It ends with #5. Years later nothing is asked any more, nor about the one nobody knows.
        site.series = at(5, 2012); clock += 40 * DAY; f.want(shelf); withTimeout(10_000) { f.facts.first { m -> m.values.any { it.name == "Saga" && it.ended != null } } }; delay(300); val last = site.asked.size
        clock += 2000 * DAY; f.want(shelf); delay(400); assertEquals(last, site.asked.size); assertEquals(0, f.left.value)
        facts().all(shelf); delay(200); assertEquals(last, site.asked.size)
    }

    @Test fun staysWithinTheHourAndOffUntilAskedFor() = runBlocking {
        site.series = (1..40).map { Series(it, "Hero ${'a' + it % 26}$it", 1960 + it, 1960 + it, 3, "House $it") }; val shelf = shelf(*(1..40).flatMap { run("Hero ${'a' + it % 26}$it", 1960 + it, 1, 2, 3).toList() }.toTypedArray())
        val f = facts(on = false); f.want(shelf); delay(300); assertEquals(0, site.asked.size)
        f.enabled.value = true; withTimeout(10_000) { while (site.asked.size < 28) delay(20) }; delay(500); assertEquals(28, site.asked.size); assertTrue(f.left.value > 0)
        clock += 3_700_000; f.want(shelf); withTimeout(10_000) { f.facts.first { it.size == 40 } }
        // Told to slow down: stops at once, and leaves what it knows alone.
        site.refuse = 429 to 120; val before = site.asked.size; f.want(shelf(*run("Someone New", 2015, 1))); delay(600); assertEquals(before + 1, site.asked.size); assertEquals(40, f.facts.value.size)
    }
}
