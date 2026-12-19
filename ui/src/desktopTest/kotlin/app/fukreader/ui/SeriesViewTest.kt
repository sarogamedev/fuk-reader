package app.fukreader.ui

import app.fukreader.engine.library.LocalRoot
import app.fukreader.ui.app.Ask
import app.fukreader.ui.app.Picking
import app.fukreader.ui.app.Screen
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The same comics as folders and as series, on the shelf and inside a reading list. */
class SeriesViewTest {
    private val names = listOf(
        "001 Amazing Spider-Man 017 (2015).cbz", "002 Old Man Logan 001 (2015).cbz", "003 Amazing Spider-Man 018 (2015).cbz", "004 Ghost Racers 001 (2015).cbz", "005 Old Man Logan 002 (2015).cbz",
        "006 Amazing Spider-Man 001 (2016).cbz", "007 Ghost Racers 004 (of 05) (2015).cbz", "008 Old Man Logan 003 (2016).cbz", "009 Amazing Spider-Man 002 (2016).cbz", "010 Spider-Verse 001 (of 01) (2015).cbz",
    )
    private fun folder(): File = Files.createTempDirectory("arc").toFile().also { dir ->
        val real = File(AppDriver.root, "samples/Comics").walkTopDown().filter { it.extension == "cbz" }.sortedBy { it.path }.toList()
        names.forEachIndexed { i, n -> real[i * 7 % real.size].copyTo(File(dir, n)) }
    }

    private fun journey(d: AppDriver, tag: String) {
        val dir = folder()
        try {
            d.until("start") { d.model.screen != null }; d.folders = listOf(LocalRoot(dir.path, "Web of War")); d.on { d.model.addFolders() }; d.until("import") { d.model.library.issues.size == names.size }; d.run(2500); d.shot("$tag-1folders")
            assertEquals(1, d.on { d.model.shelf.size }); d.on { d.model.bySeries = true }; d.until("series") { d.model.shelf.size == 5 }; d.run(1800); d.shot("$tag-2series")
            val logan = d.on { d.model.shelf.single { it.name == "Old Man Logan" } }; d.on { d.model.open(Screen.Series(logan.id)) }; d.run(1600); d.shot("$tag-3one")
            // The next issue is the next of the series, not of the folder.
            d.on { d.model.read(logan.issues[0], "issue-" + logan.issues[0].id) }; assertEquals(logan.id, (d.on { d.model.screen } as Screen.Reader).within)
            d.until("page") { d.model.reader?.let { it.spread.first in it.textures.ready } == true }; d.run(800); d.on { d.model.reader!!.let { r -> r.go(r.count - 1) } }; d.run(1500); d.on { d.model.reader!!.next() }; d.run(900); d.shot("$tag-4next")
            val end = d.on { d.model.library.issue(logan.issues[0].id)!! }; assertTrue(end.isRead); d.on { d.model.back(); d.model.back() }; d.run(600)
            // What is missing, with the details open.
            val racers = d.on { d.model.shelf.single { it.name == "Ghost Racers" } }; assertEquals(listOf(2, 3, 5), d.on { d.model.holdings(racers)!!.missing }); d.on { d.model.open(Screen.Series(racers.id)) }; d.run(1400)
            if (tag == "g") d.tap(195f, 335f) else d.tap(500f, 300f); d.run(900); d.shot("$tag-4details"); d.on { d.model.back() }; d.run(500)
            // Inside the folder: reading order, then together.
            val arc = d.on { d.model.library.titles.single() }; d.on { d.model.open(Screen.Series(arc.id)) }; d.run(1400); d.shot("$tag-5order"); d.on { d.model.bySeriesInside = true }; d.run(1400); d.shot("$tag-6together")
            assertEquals(1, d.on { d.model.library.title(arc.id)!!.readCount }) // a position is shared by both views
            // Removing a series takes its issues off the folder too, and nothing else.
            d.on { d.model.back(); d.model.pick(Picking.TITLES, logan.id) }; assertEquals(3, d.on { d.model.pickedIssues.size }); d.on { d.model.remove(Ask.Titles(d.model.pickedTitles)) }; d.until("removed") { d.model.library.issues.size == 7 }
            assertEquals(4, d.on { d.model.shelf.size }); assertEquals(names.size, dir.list()!!.size)
            d.on { d.model.bySeries = false }; d.until("folders") { d.model.shelf.size == 1 }
        } finally { dir.deleteRecursively() }
    }

    /** Asking the Grand Comics Database, from the series page. */
    @Test fun lookedUpOnline() = AppDriver(390, 844).use { d ->
        d.comics.series = listOf(app.fukreader.devtools.FakeComics.Series(7, "Old Man Logan", 2015, 2015, 5), app.fukreader.devtools.FakeComics.Series(8, "Ghost Racers", 2015, 2015, 4), app.fukreader.devtools.FakeComics.Series(9, "Spider-Verse", 2015, null, 1, format = "ongoing series"))
        val dir = folder()
        try {
            d.until("start") { d.model.screen != null }; d.folders = listOf(LocalRoot(dir.path, "Web of War")); d.on { d.model.addFolders() }; d.until("import") { d.model.library.issues.size == names.size }; d.on { d.model.bySeries = true }; d.until("series") { d.model.shelf.size == 5 }; d.run(1500)
            val logan = d.on { d.model.shelf.single { it.name == "Old Man Logan" } }; d.on { d.model.open(Screen.Series(logan.id)) }; d.run(1400); d.shot("o-1off"); assertEquals(0, d.comics.asked.size)
            d.on { d.model.lookUp = true }; d.until("answer") { d.model.fact(logan) != null }; d.run(700); d.tap(195f, 335f); d.run(900); d.shot("o-2found"); assertEquals(listOf(4, 5), d.on { d.model.holdings(logan)!!.missing })
            d.until("all") { d.model.factsLeft == 0 }; d.on { d.model.back() }; d.run(900); d.shot("o-3shelf"); assertTrue(d.on { d.model.fact(d.model.shelf.first { it.name.startsWith("Amazing") })!!.found.not() })
            d.on { d.model.tab(Screen.Home(app.fukreader.ui.app.Filter.ONGOING)) }; d.run(1200); d.shot("o-4ongoing"); assertEquals(listOf("Spider-Verse"), d.on { d.model.shelf.filter(d.model::ongoing).map { it.name } })
        } finally { dir.deleteRecursively() }
    }

    @Test fun phone() = AppDriver(390, 844).use { journey(it, "g") }
    @Test fun mac() = AppDriver(1280, 800, 1.25f).use { journey(it, "gw") }
}
