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
            assertEquals(3, picks.size); assertEquals(3, picks.map { it.titleId }.distinct().size, "three different titles")
            if (n == 0) listOf(60, 300, 500, 700).forEach { d.run(it); d.shot("s-splash${it}") } else d.run(1560)
            d.until("gone", 4000) { d.model.splash == null }; d.run(300); if (n == 0) d.shot("s-after"); assertTrue(d.on { d.model.screen is Screen.Home })
        }
        assertTrue(seen.size > 1, "the same covers every time")
        // A touch cuts it short.
        d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }; d.run(200); d.tap(195f, 420f); d.run(400); assertNull(d.on { d.model.splash })
    }

    @Test fun onTheMac() = AppDriver(1280, 800, 1.25f, signedIn = true).use { d ->
        d.until("start") { d.model.screen != null }
        val c = d.drive.folder("Comics"); runBlocking { d.engine.driveSync.choose(c, "Comics", "My Drive › Comics", emptySet()) }
        d.on { d.engine.sync(); d.model.tab(Screen.Home()) }; d.until("library") { d.model.library.titles.size == 6 }; d.run(3000)
        d.relaunch(); d.until("covers chosen") { d.model.splash?.isNotEmpty() == true }; d.run(1100); d.shot("s-mac")
    }
}
