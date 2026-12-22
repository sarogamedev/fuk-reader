package app.fukreader.desktop

import app.fukreader.engine.Windows
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Windows starts the app again for every comic that is double-clicked. The first run holds a lock and listens on 127.0.0.1;
 * later ones hand it their files and end. The port and a password are in a file only this user can read.
 */
class OnlyRun(private val dir: File) {
    private var lock: FileLock? = null

    /** True if this is the first run: [receive] then gets the files of later ones. False if another run now has [files]. */
    fun claim(files: List<File>, receive: (List<File>) -> Unit): Boolean {
        dir.mkdirs(); lock = RandomAccessFile(File(dir, "app.lock"), "rw").channel.tryLock()
        val note = File(dir, "app.port")
        if (lock == null) { hand(note, files); return false }
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress()); val password = UUID.randomUUID().toString()
        note.writeText("${server.localPort} $password")
        thread(isDaemon = true, name = "OnlyRun") {
            while (true) runCatching {
                server.accept().use { s -> s.soTimeout = 2000; val lines = s.getInputStream().readBytes().decodeToString().split('\n') /* readLines would close the socket */; if (lines.firstOrNull() == password) { s.getOutputStream().write(1); receive(lines.drop(1).map(::File)) } }
            }
        }
        return true
    }

    /** The first run may still be starting, so this tries for a while. */
    private fun hand(note: File, files: List<File>) {
        Windows.letOthersComeForward()
        repeat(50) {
            val done = runCatching {
                val (port, password) = note.readText().split(' ')
                Socket().use { s ->
                    s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port.toInt()), 1000); s.soTimeout = 2000
                    s.getOutputStream().write((listOf(password) + files.map { it.absolutePath }).joinToString("\n").encodeToByteArray()); s.shutdownOutput(); s.getInputStream().read() == 1
                }
            }.getOrDefault(false)
            if (done) return
            Thread.sleep(100)
        }
    }
}
