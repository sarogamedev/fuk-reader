package app.fukreader.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.fukreader.devtools.FakeDrive
import app.fukreader.engine.Engine
import app.fukreader.engine.desktopPlatform
import app.fukreader.engine.drive.SimulatedAuth
import app.fukreader.engine.library.LocalFile
import app.fukreader.ui.app.App
import app.fukreader.ui.app.AppModel
import app.fukreader.ui.app.Host
import app.fukreader.ui.platform.shrinkImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Runs the real app off-screen against a simulated Drive, with fingers. Sizes are in dp. */
class AppDriver(val w: Int, val h: Int, private val density: Float = 1.5f, signedIn: Boolean = false, mbps: Int = 0, latency: Long = 0) : AutoCloseable {
    companion object {
        val root: File = File(System.getProperty("user.dir")).let { if (it.name == "ui") it.parentFile else it }
        val shots = File(root, "ui/build/shots").apply { mkdirs() }
    }
    /** Stands in for comics.org: the real one answers few questions, and tests must not use them up. */
    val comics = app.fukreader.devtools.FakeComics()
    val drive = FakeDrive().apply { mirror(File(root, "samples")); bytesPerSecond = mbps * 125_000L; latencyMs = latency }
    private val dir = Files.createTempDirectory("app").toFile()
    private val thread = Executors.newSingleThreadExecutor(); private val main = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    val engine = Engine(desktopPlatform(File(dir, "data"), File(dir, "cache"), SimulatedAuth(signedIn), { b, n -> shrinkImage(b, n) }, drive.url, comics.url))
    lateinit var model: AppModel
    var folders = emptyList<app.fukreader.engine.library.LocalRoot>()
    /** Lists only follow a finger, not a mouse. */
    var pointer = androidx.compose.ui.input.pointer.PointerType.Mouse
    private lateinit var scene: ImageComposeScene
    private var t = 0L

    init { start() }

    /** Starts the app again on the same data, as reopening it would. */
    fun relaunch() { on { scene.close() }; start() }

    private fun start() {
        on {
            model = AppModel(engine, object : Host { override val deviceName = "this Mac"; override suspend fun pickComics() = emptyList<LocalFile>(); override suspend fun pickFolders() = folders }, scope)
            scene = ImageComposeScene((w * density).toInt(), (h * density).toInt(), Density(density), coroutineContext = main) { App(model) }
        }
    }

    fun <T> on(block: () -> T): T = thread.submit(Callable { block() }).get()

    /** Advances [ms] of app time, giving background work real time to finish alongside. */
    fun run(ms: Int) { repeat((ms / 16).coerceAtLeast(1)) { t += 16_666_667; on { scene.render(t).close() }; Thread.sleep(4) } }
    /** One frame that comes [ms] late, as on a busy phone. */
    fun stall(ms: Int) { t += ms * 1_000_000L; on { scene.render(t).close() } }
    fun until(what: String, ms: Int = 15000, test: () -> Boolean) { repeat(ms / 16) { if (on(test)) return; run(16); Thread.sleep(6) }; error("Timed out waiting for $what") }
    fun shot(name: String) = on { File(shots, "$name.png").writeBytes(scene.render(t).encodeToData()!!.bytes) }
    private fun event(type: PointerEventType, x: Float, y: Float) = on { scene.sendPointerEvent(type, Offset(x * density, y * density), timeMillis = t / 1_000_000, type = pointer) }
    fun move(x: Float, y: Float) = event(PointerEventType.Move, x, y)
    fun down(x: Float, y: Float) { move(x, y); event(PointerEventType.Press, x, y) }
    fun up(x: Float, y: Float) = event(PointerEventType.Release, x, y)
    fun tap(x: Float, y: Float) { down(x, y); run(32); up(x, y); run(16) }
    fun drag(x0: Float, y0: Float, x1: Float, y1: Float, ms: Int) { val n = (ms / 16).coerceAtLeast(2); for (i in 1..n) { run(16); move(x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n) } }

    override fun close() { on { scene.close() }; scope.cancel(); engine.scope.cancel(); drive.close(); comics.close(); thread.shutdown(); dir.deleteRecursively() }
}
