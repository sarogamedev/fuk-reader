package app.fukreader.engine

import app.fukreader.engine.library.holdings
import app.fukreader.engine.library.Issue
import app.fukreader.engine.library.IssueName
import app.fukreader.engine.library.Library
import app.fukreader.engine.library.OfflineState
import app.fukreader.engine.library.SourceKind
import app.fukreader.engine.library.Title
import java.io.File
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Issues collected by comic, whatever folders they lie in. */
class SeriesTest {
    private fun title(folder: String, vararg files: String, source: SourceKind = SourceKind.LOCAL): Title {
        val names = IssueName.all(files.toList(), folder)
        return Title("t-$folder$source", folder, folder, source, files.mapIndexed { i, f -> Issue("$folder/$f$source", "t-$folder$source", folder, source, f, null, 1, f, 0, false, null, null, OfflineState.NONE, null, names[i]) })
    }
    private fun series(vararg t: Title) = Library(t.toList(), true).series.associate { s -> s.name to s.issues.map { it.number } }

    @Test fun aReadingListComesApart() = assertEquals(
        mapOf("Old Man Logan" to listOf("#01", "#02"), "Secret Wars" to listOf("#00", "#01", "#08"), "Secret Wars 2099" to listOf("#01"), "Secret Wars Journal" to listOf("#01"), "Spider-Verse" to listOf("#01"), "X-Men '92" to listOf("#01"), "1872" to listOf("#01")),
        series(title(
            "Event", "001 Secret Wars 01 (of 09) (2015) (digital).cbr", "002 Old Man Logan 001 (2015).cbz", "003 Secret Wars 2099 01 (of 05) (2015).cbr", "004 Spider-Verse 001 (2015).cbr", "005 Secret Wars Journal 01 (of 05) (2015).cbr",
            "006 Old Man Logan 002 (2015).cbz", "007 Secret Wars 08 (of 09) (2016).cbr", "008 X-Men '92 001 (2015).cbr", "009 Secret Wars 000 - FCBD (2015).cbr", "010 1872 001 (2015).cbz",
        )),
    )

    @Test fun relaunchesAreSeparateButNewYearsAreNot() = assertEquals(
        mapOf("Amazing Spider-Man (2014)" to listOf("#01", "#17", "#18"), "Amazing Spider-Man (2015)" to listOf("#01", "#02", "#03"), "Infinity Gauntlet" to listOf("#04", "#05")),
        series(title(
            "Mix", "Amazing Spider-Man 001 (2014).cbz", "Amazing Spider-Man 017 (2015).cbz", "Amazing Spider-Man 018 (2015).cbz", "Amazing Spider-Man 001 (2015) (Digital).cbz", "Amazing Spider-Man 002 (2015).cbz", "Amazing Spider-Man 003 (2016).cbz",
            "Infinity Gauntlet 004 (2015).cbr", "Infinity Gauntlet 005 (2016).cbr",
        )),
    )

    @Test fun gapsInACollectionDoNotMixRuns() = assertEquals(
        mapOf("Thor (2014)" to listOf("#01", "#02", "#03", "#10", "#12"), "Thor (2015)" to listOf("#01", "#02", "#03", "#04"), "Daredevil (1964)" to listOf("#50", "#600"), "Daredevil (2016)" to listOf("#01", "#02")),
        series(title(
            "Mix", "Thor 001 (2014).cbz", "Thor 002 (2014).cbz", "Thor 003 (2014).cbz", "Thor 010 (2014).cbz", "Thor 012 (2015).cbz", "Thor 001 (2015).cbz", "Thor 002 (2015).cbz", "Thor 003 (2015).cbz", "Thor 004 (2016).cbz",
            "Daredevil 050 (1964).cbz", "Daredevil 001 (2016).cbz", "Daredevil 002 (2016).cbz", "Daredevil 600 (2018).cbz",
        )),
    )

    @Test fun foldersAreJoinedAndNamelessFilesUseTheirFolder() {
        val all = arrayOf(title("Saga", "001.cbz", "002.cbz", "Chapter 03.cbz"), title("More", "Saga 004 (2012).cbz", "The Punisher 001 (2004).cbz"), title("Again", "Punisher 002 (2004).cbz"))
        assertEquals(listOf("#01", "#02", "#03", "#04"), series(*all)["Saga"]); assertEquals(listOf("#01", "#02"), series(*all).entries.single { "Punisher" in it.key }.value)
        // Two stories with the same numbers in the same year stay in one series; Drive and this device stay apart.
        assertEquals(4, series(title("SI", "Spider-Island 01 (2015) - A story.cbr", "Spider-Island 02 (2015) - A story.cbr", "Spider-Island 01 (2015) - B story.cbr", "Spider-Island 02 (2015) - B story.cbr"))["Spider-Island"]!!.size)
        assertEquals(2, Library(listOf(title("A", "Saga 001.cbz"), title("A", "Saga 001.cbz", source = SourceKind.DRIVE)), true).series.size)
    }

    @Test fun saysWhatIsMissing() {
        fun of(vararg files: String) = Library(listOf(title("F", *files)), true).series.single().holdings(null)
        of("Korvac 01 (of 04) (2015).cbr", "Korvac 03 (of 04) (2015).cbr")!!.let { assertEquals(listOf(2, 4), it.missing); assertEquals("#02, #04", it.missingText); assertEquals(false, it.complete) }
        of("Korvac 02 (of 02).cbr", "Korvac 01 (of 02).cbr", "Korvac 00.cbr")!!.let { assertEquals(true, it.complete); assertEquals(2, it.here) }
        of("Punisher 019 (2015).cbr", "Punisher 020 (2015).cbr", "Punisher 025 (2015).cbr")!!.let { assertEquals("#21–#24", it.missingText); assertEquals(19, it.first); assertEquals(null, it.total) }
        of("Saga 001.cbz", "Saga 002.cbz")!!.let { assertEquals(emptyList(), it.missing); assertEquals(false, it.complete) } // more may exist
        assertEquals(null, of("Annual.cbz")); assertEquals(null, title("F", "Saga 001.cbz").holdings(null))
    }

    @Test fun untidyNamesStayTogether() {
        val all = title("The Immortal Hulk", "Immortal Hulk (2018) (webrip).cbr", "Immortal Hulk 000 (2020) (Digital).cbr", "Immortal Hulk 002 (2018).cbr", "Immortal Hulk 003 (2018).cbr", "Immortal Hulk 033(2020)(DCP).cbr", "Immortal Hulk 035 (2020).cbr", "ImmortalHulk034(2020)(DCP).cbr")
        assertEquals(mapOf("Immortal Hulk" to listOf("#00", "#01", "#02", "#03", "#33", "#34", "#35")), series(all)); assertEquals("Issue #01", all.issues[0].label)
        // But nothing is made up: a special isn't a first issue, and volumes keep their numbers.
        assertEquals(listOf("#01", "#02", "#03", null), series(title("S", "Saga 001.cbz", "Saga 002.cbz", "Saga 003.cbz", "Saga (2012).cbz"))["Saga"]); assertEquals(listOf("#01", "#02"), series(title("One Piece", "One Piece v01.cbz", "One Piece v02.cbz"))["One Piece"])
    }

    @Test fun everyIssueIsThereOnce() {
        val file = System.getenv("FUK_NAMES"); assumeTrue(file != null)
        val titles = File(file!!).readLines().map { it.split("\t") }.groupBy({ it[0] }, { it[1] }).map { (t, n) -> title(t, *n.toTypedArray()) }; val found = Library(titles, true).series
        assertEquals(titles.flatMap { t -> t.issues.map { it.id } }.sorted(), found.flatMap { s -> s.issues.map { it.id } }.sorted())
        println("MEASURED ${found.size} series"); found.forEach { s -> println("MEASURED ${s.name} [${s.path.substringBefore(" · ")}] ${s.issues.joinToString(" ") { it.number ?: "?" }}") }
    }
}
