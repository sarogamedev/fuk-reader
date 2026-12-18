package app.fukreader.ui

import app.fukreader.ui.reader.foldedShare
import app.fukreader.ui.reader.curlPose
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import app.fukreader.ui.app.Screen
import app.fukreader.ui.reader.ReaderState
import app.fukreader.ui.reader.TurnStyle
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pages must travel, never jump, however fast they are turned and however busy the device is. */
class Turns {
    private fun AppDriver.reader(): ReaderState {
        until("start") { model.screen != null }
        val c = drive.folder("Comics"); runBlocking { engine.driveSync.choose(c, "Comics", "My Drive › Comics", emptySet()) }
        on { engine.sync(); model.tab(Screen.Home()) }; until("library") { model.library.titles.size == 6 }
        val big = on { model.library.issues.first { it.fileName == "Neon Saints 008.cbz" } }
        on { model.read(big, "x") }; until("page") { model.reader?.let { it.spread.first in it.textures.ready } == true }; run(1500)
        return on { model.reader!! }
    }

    private val seen = HashMap<Int, Float>(); private var worst = 0f
    /** Notes how far every page in the air moved since the last look. One that is gone must have been lying flat. */
    private fun AppDriver.watch(s: ReaderState) = on {
        val now = s.turns.associate { it.front to it.held.x }
        for ((sheet, x) in now) seen[sheet]?.let { worst = maxOf(worst, abs(it - x)) }
        for ((sheet, x) in seen) if (sheet !in now) worst = maxOf(worst, 1f - abs(x))
        seen.clear(); seen += now
    }

    @Test fun fastTapsKeepEveryPageInTheAir() = AppDriver(390, 844, signedIn = true).use { d ->
        val s = d.reader(); var most = 0
        for (i in 1..9) { d.on { s.next() }; repeat(8) { d.run(16); d.watch(s); most = maxOf(most, d.on { s.turns.size }) }; if (i == 4) d.shot("z-riffle") }
        repeat(70) { d.run(16); d.watch(s) }
        assertEquals(9, s.page); assertFalse(s.turning); assertTrue(most >= 3, "only $most in the air"); assertTrue(worst < .22f, "a page jumped by $worst")
        // Forward, then back before it has landed: the same page turns round.
        d.on { s.next() }; repeat(14) { d.run(16); d.watch(s) }; d.on { s.previous() }; assertEquals(1, d.on { s.turns.size }); repeat(80) { d.run(16); d.watch(s) }
        assertEquals(9, s.page); assertFalse(s.turning); assertTrue(worst < .22f, "a page jumped by $worst")
    }

    @Test fun hardFlicksAreStillSeen() = AppDriver(390, 844, signedIn = true).use { d ->
        val s = d.reader()
        repeat(3) { n ->
            d.down(340f, 420f); d.drag(340f, 420f, 60f, 410f, 64); d.up(60f, 410f)
            var frames = 0; while (d.on { s.turning }) { d.run(16); d.watch(s); frames++ }
            assertEquals(n + 1, s.page); assertTrue(frames >= 18, "gone after $frames frames")
        }
        assertTrue(worst < .22f, "a page jumped by $worst")
        // One flick right after the other turns two pages.
        repeat(2) { d.down(340f, 420f); d.drag(340f, 420f, 60f, 410f, 64); d.up(60f, 410f) }; d.run(1500); assertEquals(5, s.page)
    }

    @Test fun aLateFrameSlowsThePageDown() = AppDriver(390, 844, signedIn = true).use { d ->
        val s = d.reader(); d.on { s.next() }
        repeat(60) { if (it % 7 == 3) d.stall(250) else d.run(16); d.watch(s) }
        assertTrue(worst < .3f, "a page jumped by $worst"); d.run(1500); assertFalse(s.turning); assertEquals(1, s.page)
    }

    @Test fun tappingWhileScrollingVertically() = AppDriver(390, 844, signedIn = true).use { d ->
        val s = d.reader(); d.on { d.model.turnStyle = TurnStyle.VERTICAL }; d.run(1200)
        repeat(3) { d.tap(195f, 420f); d.run(900) } // hides the bars, shows them, hides them
        d.pointer = androidx.compose.ui.input.pointer.PointerType.Touch; d.down(195f, 600f); d.drag(195f, 600f, 195f, 100f, 200); d.up(195f, 100f); d.run(1500)
        assertTrue(s.page >= 1); d.shot("z-vertical"); d.on { d.model.back() }; d.run(800)
        assertTrue(d.on { d.model.library.issue(d.model.library.issues.first { it.fileName == "Neon Saints 008.cbz" }.id)!!.position!!.page } >= 1)
    }

    @Test fun twoPagesOnTheMac() = AppDriver(1280, 800, 1.25f, signedIn = true).use { d ->
        val s = d.reader()
        for (i in 1..4) { d.on { s.next() }; repeat(9) { d.run(16); d.watch(s) } }; d.shot("z-spreads"); repeat(80) { d.run(16); d.watch(s) }
        assertEquals(4, s.index); for (i in 1..3) { d.on { s.previous() }; repeat(9) { d.run(16); d.watch(s) } }; d.shot("z-spreadsback"); repeat(80) { d.run(16); d.watch(s) }
        assertEquals(1, s.index); assertFalse(s.turning); assertTrue(worst < .22f, "a page jumped by $worst")
    }

    @Test fun theSpeedTestLeavesPositionsAlone() = AppDriver(390, 844, signedIn = true).use { d ->
        d.reader(); d.on { d.model.back() }; d.run(600); val before = d.on { d.model.library.issues.map { it.position } }
        d.on { d.model.testing = true }; d.until("report", 120_000) { d.model.report != null }
        val report = d.on { d.model.report!! }; println(report.lines().joinToString("\n") { "MEASURED $it" }); assertEquals(9, report.lines().size)
        d.run(400); assertEquals(before, d.on { d.model.library.issues.map { it.position } }); assertEquals(Screen.Settings, d.on { d.model.screen })
    }

    /** From the video of 18 December: a corner pulled up and to the left, let go, stayed folded and then snapped flat. */
    @Test fun aPageLetGoAtAnAngleLandsSmoothly() = AppDriver(390, 844, signedIn = true).use { d ->
        val s = d.reader(); val sheet = Rect(0f, 0f, 1000f, 1500f)
        fun folded() = d.on { s.turns.firstOrNull()?.let { t -> foldedShare(sheet, curlPose(sheet, Offset(1000f, 1500f * t.grabY), Offset(1000f * t.held.x, 1500f * t.held.y))) } ?: 0f }
        d.down(372f, 590f); d.drag(372f, 590f, 330f, 580f, 100); d.drag(330f, 580f, 150f, 260f, 800); d.drag(150f, 260f, 260f, 420f, 900); d.up(260f, 420f)
        // Whatever is still folded on the last frame vanishes all at once.
        var last = folded()
        while (d.on { s.turning }) { val now = folded(); if (d.on { s.turning }) last = now; d.run(16); d.watch(s) }
        assertTrue(last < .002f, "${last * 100}% of the page was still folded when it landed"); assertEquals(0, s.page); assertTrue(worst < .22f)
        // The same pull without letting go: the fold follows the finger closely.
        d.down(372f, 590f); d.drag(372f, 590f, 330f, 580f, 100); d.drag(330f, 580f, 150f, 260f, 800); assertTrue(folded() > .25f); d.up(150f, 260f); d.run(1500)
    }
}
