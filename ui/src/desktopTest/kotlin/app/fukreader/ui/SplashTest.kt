package app.fukreader.ui

import app.fukreader.ui.app.Screen
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SplashTest {
    @Test fun opensWithThreeCoversFromTheShelf() = AppDriver(390, 844, signedIn = true).use { d ->
        d.until("start") { d.model.screen != null }
        assertNull(d.on { d.model.splash }, "an empty library has no splash")
        val c = d.drive.folder("Comics"); runBlocking { d.engine.driveSync.choose(c, "Comics", "My Drive › Comics", emptySet()) }
        d.on { d.engine.sync(); d.model.tab(Screen.Home()) }; d.until("library") { d.model.library.titles.size == 6 }; d.run(3000)
        val seen = HashSet<List<String>>()
        repeat(3) { n ->
            d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }
            val picks = d.on { d.model.splash!! }; seen += picks.map { it.id }
            assertEquals(3, picks.map { it.id }.distinct().size, "three different covers")
            assertTrue(d.on { picks.all { d.model.covers.peek(it) != null } }, "a cover without its picture")
            if (n == 0) listOf(60, 300, 500, 700).forEach { d.run(it); d.shot("s-splash${it}") } else d.run(1560)
            d.until("gone", 4000) { d.model.splash == null }; d.run(300); if (n == 0) d.shot("s-after"); assertTrue(d.on { d.model.screen is Screen.Home })
        }
        assertTrue(seen.size > 1, "the same covers every time")
        // A touch cuts it short.
        d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }; d.run(200); d.tap(195f, 420f); d.run(400); assertNull(d.on { d.model.splash })
    }

    /** One folder on a slow Drive, opened again before any cover has arrived, and once three have. */
    @Test fun neverShowsPlainCards() = AppDriver(390, 844, signedIn = true, latency = 4000).use { d ->
        d.drive.latencyMs = 0; d.until("start") { d.model.screen != null }; val dead = d.drive.folder("Dead Signal", d.drive.folder("Comics"))
        d.drive.latencyMs = 0; runBlocking { d.engine.driveSync.choose(dead, "Dead Signal", "My Drive › Dead Signal", emptySet()); d.drive.latencyMs = 4000; d.engine.driveSync.sync() }
        d.until("library", 60_000) { d.model.library.issues.isNotEmpty() }; d.relaunch(); d.until("decided") { d.model.screen != null && d.model.splash?.isEmpty() != true }; assertNull(d.on { d.model.splash })
        d.drive.latencyMs = 0; val some = d.on { d.model.library.issues.take(4) }; runBlocking { some.forEach { d.engine.comics.cover(it) } }
        d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }; d.run(900); d.shot("s-onefolder"); assertTrue(d.on { d.model.splash!!.size == 3 })
    }

    @Test fun onTheMac() = AppDriver(1280, 800, 1.25f, signedIn = true).use { d ->
        d.until("start") { d.model.screen != null }
        val c = d.drive.folder("Comics"); runBlocking { d.engine.driveSync.choose(c, "Comics", "My Drive › Comics", emptySet()) }
        d.on { d.engine.sync(); d.model.tab(Screen.Home()) }; d.until("library") { d.model.library.titles.size == 6 }; d.run(3000)
        d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }; d.run(1100); d.shot("s-mac")
    }
}
