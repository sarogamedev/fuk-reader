package app.fukreader.ui

import androidx.compose.ui.geometry.Offset
import app.fukreader.engine.SyncStatus
import app.fukreader.ui.app.Filter
import app.fukreader.ui.app.Screen
import app.fukreader.ui.reader.Fit
import app.fukreader.ui.reader.TurnStyle
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class States {
    private fun AppDriver.library() { val c = drive.folder("Comics"); runBlocking { engine.driveSync.choose(c, "Comics", "My Drive › Comics", emptySet()) }; on { engine.sync(); model.tab(Screen.Home()) }; until("library") { model.library.titles.size == 6 }; run(1200) }
    private fun AppDriver.issue(name: String) = on { model.library.issues.first { it.fileName == name } }
    private fun AppDriver.key(k: androidx.compose.ui.input.key.Key) = on { @OptIn(androidx.compose.ui.InternalComposeUiApi::class) model.onReaderKey!!(androidx.compose.ui.input.key.KeyEvent(k, androidx.compose.ui.input.key.KeyEventType.KeyDown)) }

    @Test fun mac() = AppDriver(1280, 800, 1.25f, signedIn = true).use { d ->
        d.until("start") { d.model.screen != null }; d.library()
        val big = d.issue("Neon Saints 008.cbz")
        d.on { d.model.open(Screen.Series(big.titleId)) }; for (i in 1..3) { d.run(80); d.shot("x-flight$i") }; d.run(800)
        d.on { d.model.read(big, "issue-" + big.id) }; for (i in 1..3) { d.run(90); d.shot("x-open$i") }; d.run(3000); d.shot("x-cover")
        d.key(androidx.compose.ui.input.key.Key.DirectionRight); d.run(260); d.shot("x-coverturn"); d.run(900)
        repeat(5) { d.key(androidx.compose.ui.input.key.Key.DirectionRight); d.run(900) }; d.run(800); d.shot("x-wide")
        d.key(androidx.compose.ui.input.key.Key.DirectionLeft); d.run(250); d.shot("x-wideback"); d.run(900)
        d.on { d.model.rtl = true }; d.run(500); d.shot("x-rtl"); d.tap(40f, 360f); d.run(250); d.shot("x-rtlturn"); d.run(900); d.on { d.model.rtl = false }
        d.key(androidx.compose.ui.input.key.Key.Equals); d.key(androidx.compose.ui.input.key.Key.Equals); d.key(androidx.compose.ui.input.key.Key.Equals); d.run(1200); d.shot("x-zoom"); d.key(androidx.compose.ui.input.key.Key.Zero); d.run(500)
        d.key(androidx.compose.ui.input.key.Key.MoveEnd); d.run(1500); d.key(androidx.compose.ui.input.key.Key.DirectionRight); d.run(700); d.shot("x-end")
        d.key(androidx.compose.ui.input.key.Key.DirectionRight); d.run(2500); assertEquals("Neon Saints 009.cbz", d.on { d.model.library.issue((d.model.screen as Screen.Reader).issueId)!!.fileName }); d.shot("x-next")
        assertTrue(d.issue("Neon Saints 008.cbz").isRead)
        d.on { d.model.twoPages = false; d.model.fit = Fit.WIDTH }; d.run(900); d.shot("x-fitwidth")
        d.on { d.model.turnStyle = TurnStyle.VERTICAL }; d.run(1500); d.shot("x-vertical"); d.on { d.model.back(); d.model.tab(Screen.Home()); d.model.query = "saints 01" }; d.run(1500); d.shot("x-search")
        d.on { d.model.query = ""; d.model.tab(Screen.Home(Filter.FINISHED)) }; d.run(700); d.shot("x-finished"); d.on { d.model.tab(Screen.Local) }; d.run(600); d.shot("x-local")
    }

    @Test fun phoneSlowAndOffline() = AppDriver(390, 844, 1.5f, signedIn = true, mbps = 6, latency = 120).use { d ->
        d.until("start") { d.model.screen != null }; d.library(); d.shot("y-slowlibrary")
        val big = d.issue("Iron Halo 008.cbz"); d.on { d.model.read(big, "x") }; d.run(3200); d.shot("y-loading"); d.run(9000)
        // New comics while the app is open
        d.on { d.model.back() }; val iron = d.drive.folder("Iron Halo", d.drive.folder("Comics")); for (i in 13..14) d.drive.file("Iron Halo 0$i.cbz", iron, java.io.File(AppDriver.root, "samples/Comics/Iron Halo/Iron Halo 00${i - 9}.cbz"))
        d.on { d.engine.sync() }; d.until("new issues") { d.model.library.fresh.size == 2 }; d.run(500); d.shot("y-stamp"); d.run(700); d.shot("y-new")
        d.drive.bytesPerSecond = 0; d.drive.latencyMs = 0
        val small = d.on { d.model.library.titles.first { it.name == "Red Meridian" }.issues.take(3) }
        d.drive.bytesPerSecond = 3_000_000; d.on { d.model.download(small); d.model.open(Screen.Series(small[0].titleId)) }; d.run(1200); d.shot("y-downloading"); d.drive.bytesPerSecond = 0
        d.until("downloads") { d.model.library.offline.count { it.offline == app.fukreader.engine.library.OfflineState.READY } == 3 }; d.on { d.model.tab(Screen.Offline) }; d.run(800); d.shot("y-offline")
        // The network goes away.
        d.drive.close(); d.on { d.model.read(d.model.library.issue(small[2].id)!!, "off-" + small[2].id) }; d.run(2500); d.shot("y-offlineread"); d.on { d.model.back(); d.model.tab(Screen.Home()); d.engine.sync() }
        d.until("sync failure", 40000) { d.model.sync is SyncStatus.Failed }; d.run(300); d.shot("y-failed")
        val never = d.issue("Ghost Circuit 020.cbz"); d.on { d.model.read(never, "x") }; d.run(500); repeat(400) { if (d.on { true }) d.run(16); Thread.sleep(20) }; d.run(300); d.shot("y-noconnection")
    }
}
