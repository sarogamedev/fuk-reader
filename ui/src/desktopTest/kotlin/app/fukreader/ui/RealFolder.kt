package app.fukreader.ui

import app.fukreader.engine.library.LocalRoot
import app.fukreader.ui.app.Ask
import app.fukreader.ui.app.Picking
import app.fukreader.ui.app.Screen
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The whole journey with a real folder: FUK_COMICS=/path ./gradlew :ui:desktopTest --tests '*RealFolder*' */
class RealFolder {
    private val dir = System.getenv("FUK_COMICS")?.let(::File)

    private fun journey(d: AppDriver, tag: String, wide: Boolean) {
        val total = dir!!.walkTopDown().count { it.extension in listOf("cbz", "cbr") && !it.name.startsWith(".") }
        d.until("start") { d.model.screen == Screen.Connect }; d.run(900)
        d.on { d.model.adding = true }; d.run(600); d.shot("$tag-1add")
        d.folders = listOf(LocalRoot(dir.path, dir.name)); val t = System.nanoTime(); d.on { d.model.addFolders() }
        d.until("import") { d.model.library.issues.size == total }; println("MEASURED imported $total issues in ${(System.nanoTime() - t) / 1_000_000} ms")
        d.run(700); d.shot("$tag-2added"); assertEquals(1, d.on { d.model.library.titles.size })
        d.folders = listOf(File(AppDriver.root, "samples/Comics/Dead Signal"), File(AppDriver.root, "samples/Comics/Iron Halo")).map { LocalRoot(it.path, it.name) }; d.on { d.model.addFolders() }; d.until("more") { d.model.library.titles.size == 3 }; d.run(500); d.shot("$tag-3more")
        d.on { d.model.adding = false }; d.run(3500); d.shot("$tag-4library")
        val arc = d.on { d.model.library.titles.maxBy { it.issues.size } }
        d.on { d.model.open(Screen.Series(arc.id)) }; d.run(4000); d.shot("$tag-5title")
        val cbr = arc.issues.first { it.fileName.startsWith("006") }; d.on { d.model.read(cbr, "issue-" + cbr.id) }; d.until("pages") { d.model.library.issue(cbr.id)!!.position != null }; d.run(4500); d.shot("$tag-6cbr")
        d.on { repeat(3) { @OptIn(androidx.compose.ui.InternalComposeUiApi::class) d.model.onReaderKey!!(androidx.compose.ui.input.key.KeyEvent(androidx.compose.ui.input.key.Key.DirectionRight, androidx.compose.ui.input.key.KeyEventType.KeyDown)) } }; d.run(300); d.shot("$tag-7turn"); d.run(1500); d.on { d.model.back() }; d.run(800)
        // Long press on a row, then two more
        if (wide) { d.on { d.model.pick(Picking.ISSUES, arc.issues[0].id) }; d.run(300); d.tap(600f, 400f) } else { d.down(200f, 480f); repeat(45) { d.run(16); Thread.sleep(12) }; d.up(200f, 480f); d.run(200); d.tap(200f, 560f); d.run(200); d.tap(200f, 640f) }
        d.run(500); d.shot("$tag-8pick"); val n = d.on { d.model.picked.size }; check(n >= 2) { "picked $n" }
        d.on { d.model.ask = Ask.Issues(d.model.pickedIssues) }; d.run(500); d.shot("$tag-9ask"); d.on { d.model.remove(d.model.ask!!) }
        d.until("removed") { d.model.library.title(arc.id)!!.issues.size == total - n }; d.run(500)
        d.on { d.model.tab(if (wide) Screen.Home() else Screen.Offline) }; d.run(900); d.on { d.model.pick(Picking.TITLES) }; d.run(200); d.on { d.model.pickAll(true) }; d.run(500); d.shot("$tag-10all")
        d.on { d.model.remove(Ask.Titles(d.model.pickedTitles)) }; d.until("empty") { d.model.library.titles.isEmpty() }; d.run(900); d.shot("$tag-11empty"); assertEquals(total, dir.walkTopDown().count { it.extension in listOf("cbz", "cbr") })
    }

    @Test fun phone() { assumeTrue(dir != null); AppDriver(390, 844).use { journey(it, "r", false) } }
    @Test fun mac() { assumeTrue(dir != null); AppDriver(1280, 800, 1.25f).use { journey(it, "w", true) } }
}
