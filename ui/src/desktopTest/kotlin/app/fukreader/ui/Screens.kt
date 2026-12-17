package app.fukreader.ui

import app.fukreader.ui.app.Screen
import app.fukreader.ui.reader.TurnStyle
import kotlin.test.Test

class Screens {
    @Test fun phone() = AppDriver(390, 844).use { d ->
        d.until("first screen") { d.model.screen != null }; d.run(1200); d.shot("p1-connect")
        d.tap(195f, 670f); d.until("folders") { d.model.screen == Screen.Folders }; d.run(900); d.shot("p2a-root")
        d.tap(120f, 297f); d.run(1500); d.shot("p2-folders")
        d.tap(195f, 805f); d.until("library") { d.model.library.titles.size == 6 }; d.run(2500)
        val ns = d.on { d.model.library.titles.first { it.name == "Neon Saints" } }
        d.on { for (i in ns.issues.take(7)) d.model.markRead(listOf(i), true); d.engine.reading(ns.issues[7].id, 13, 32) }
        d.run(1500); d.shot("p3-library")
        d.on { d.model.open(Screen.Series(ns.id)) }; d.run(130); d.shot("p4a-flight"); d.run(2000); d.shot("p4-series")
        d.on { d.model.read(d.model.library.issue(ns.issues[7].id)!!, "issue-" + ns.issues[7].id) }; d.run(160); d.shot("p5a-flight"); d.run(4000); d.shot("p5-reader")
        d.down(330f, 520f); d.drag(330f, 520f, 120f, 380f, 300); d.shot("p5b-held"); d.up(120f, 380f); d.run(120); d.shot("p5c-released"); d.run(900)
        d.tap(195f, 400f); d.run(900); d.shot("p5d-clean")
        d.on { d.model.back() }; d.run(140); d.shot("p5e-closing"); d.run(600)
        d.on { d.model.tab(Screen.Settings) }; d.run(600); d.shot("p6-settings"); d.on { d.model.tab(Screen.Offline) }; d.run(500); d.shot("p7-offline")
    }

    @Test fun mac() = AppDriver(1280, 800, signedIn = true).use { d ->
        d.until("first screen") { d.model.screen != null }; d.run(1200); d.shot("m1-connect")
        d.on { d.model.open(Screen.Folders) }; d.run(1500); d.shot("m2-folders")
        val comics = d.drive.folder("Comics")
        kotlinx.coroutines.runBlocking { d.engine.driveSync.choose(comics, "Comics", "My Drive › Comics", emptySet()) }
        d.on { d.engine.sync(); d.model.tab(Screen.Home()) }; d.until("library") { d.model.library.titles.size == 6 }; d.run(2500)
        val ns = d.on { d.model.library.titles.first { it.name == "Neon Saints" } }
        d.on { for (i in ns.issues.take(7)) d.model.markRead(listOf(i), true); d.engine.reading(ns.issues[7].id, 13, 32) }
        d.run(1500); d.move(470f, 420f); d.run(500); d.shot("m3-library")
        d.on { d.model.open(Screen.Series(ns.id)) }; d.run(2500); d.shot("m4-series")
        d.on { d.model.read(d.model.library.issue(ns.issues[7].id)!!, "issue-" + ns.issues[7].id) }; d.run(4500); d.shot("m5-reader")
        d.tap(1240f, 400f); d.run(230); d.shot("m5b-turning"); d.run(1200); d.shot("m5c-after")
        d.on { d.model.turnStyle = TurnStyle.SLIDE }; d.run(200); d.tap(1240f, 400f); d.run(230); d.shot("m5d-slide"); d.run(900)
        d.on { d.model.back(); d.model.tab(Screen.Settings) }; d.run(700); d.shot("m6-settings")
    }
}
