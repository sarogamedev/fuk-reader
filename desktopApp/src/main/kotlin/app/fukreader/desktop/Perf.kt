package app.fukreader.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Screen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlin.system.exitProcess

/** Measures frame times in the real window: 200 page turns, then trips between shelf and title. */
@Composable
fun Perf(model: AppModel) = LaunchedEffect(Unit) {
    while (model.screen == null) delay(100)
    if (model.library.titles.isEmpty()) {
        val e = model.engine; e.auth.signIn(); val comics = e.drive.children(listOf("root")).first { it.isFolder }
        e.driveSync.choose(comics.id, comics.name, "My Drive › ${comics.name}", emptySet()); e.sync(); model.tab(Screen.Home())
    }
    while (model.library.titles.isEmpty()) delay(100)
    delay(3500)
    val frames = ArrayList<Long>(); var recording = false
    // What was happening in each late frame: step number, ms since it began, frame length.
    var step = 0; var began = 0L; val late = ArrayList<String>()
    val turns = System.getProperty("fukreader.perf").toIntOrNull() ?: 200
    // Samples this thread, to name the code behind each late frame.
    val main = Thread.currentThread(); val samples = java.util.concurrent.ConcurrentLinkedDeque<Pair<Long, Array<StackTraceElement>>>(); val blame = HashMap<String, Int>()
    if (System.getProperty("fukreader.profile") != null) kotlin.concurrent.thread(isDaemon = true) { while (true) { samples += System.nanoTime() to main.stackTrace; while (samples.size > 400) samples.poll(); Thread.sleep(2) } }
    coroutineScope {
        val meter = launch { var last = 0L; while (true) withFrameNanos { _ -> val t = System.nanoTime(); if (recording && last != 0L) {
            frames += t - last; if (t - last > 25_000_000) for ((at, stack) in samples) if (at > last) { val f = stack.filter { it.className.startsWith("app.fukreader.ui") || it.className.startsWith("androidx.compose") || it.className.startsWith("org.jetbrains.skia") }; (f.filter { it.className.startsWith("app.fukreader.ui") }.take(3).ifEmpty { f.take(2) }).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }.let { blame[it] = (blame[it] ?: 0) + 1 } }
            if (t - last > 25_000_000) late += "#$step+${(t - began) / 1_000_000}:${(t - last) / 1_000_000}ms" }; last = t } }
        fun report(name: String) {
            val ms = frames.map { it / 1e6 }.sorted(); val base = ms[ms.size / 2]
            println("PERF %-22s frames=%d median=%.2fms p99=%.2fms max=%.2fms late=%d".format(name, ms.size, base, ms[(ms.size * .99).toInt()], ms.last(), ms.count { it > base * 1.5 })); frames.clear()
            println("PERF   late: " + late.joinToString(" ")); late.clear(); step = 0
            blame.entries.sortedByDescending { it.value }.take(14).forEach { println("PERF   ${it.value}x ${it.key}") }; blame.clear()
        }
        val issue = model.library.issues.filter { it.fileName.contains("008") }.maxBy { it.size }
        model.read(issue, "perf"); delay(6000)
        val key = { k: androidx.compose.ui.input.key.Key -> @OptIn(androidx.compose.ui.InternalComposeUiApi::class) model.onReaderKey?.invoke(androidx.compose.ui.input.key.KeyEvent(k, androidx.compose.ui.input.key.KeyEventType.KeyDown)) }
        val right = androidx.compose.ui.input.key.Key.DirectionRight; val left = androidx.compose.ui.input.key.Key.DirectionLeft
        key(androidx.compose.ui.input.key.Key.MoveHome); delay(2500)
        // Read it through once so every page is on disk, then measure.
        repeat(16) { key(right); delay(1100) }; repeat(16) { key(left); delay(300) }; delay(1500)
        recording = true
        repeat(turns) { i -> step = i; began = System.nanoTime(); key(if ((i / 15) % 2 == 0) right else left); delay(760) }
        recording = false; report("$turns page turns")
        model.back(); delay(1200); recording = true
        repeat(20) { i -> step = i * 2; began = System.nanoTime(); model.open(Screen.Series(issue.titleId)); delay(700); step++; began = System.nanoTime(); model.back(); delay(700) }
        recording = false; report("shelf <-> title x20"); meter.cancel()
    }
    exitProcess(0)
}
