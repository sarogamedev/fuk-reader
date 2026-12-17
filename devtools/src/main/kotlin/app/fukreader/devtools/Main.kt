package app.fukreader.devtools

import java.io.File

/**
 * Usage:
 *   samples <dir> <ArchivoBlack.ttf>          draw a 100-issue sample library
 *   icon <project dir> <ArchivoBlack.ttf>     draw the app icons
 *   serve <dir> [port] [latencyMs] [kbit/s]   serve it as a simulated Google Drive
 */
fun main(args: Array<String>) {
    when (args.getOrNull(0)) {
        "samples" -> { Samples.generate(File(args[1], "Comics"), File(args[2])); println("done") }
        "serve" -> {
            val drive = FakeDrive(args.getOrNull(2)?.toInt() ?: 8099)
            drive.latencyMs = args.getOrNull(3)?.toLong() ?: 80
            drive.bytesPerSecond = (args.getOrNull(4)?.toLong() ?: 20_000) * 1000 / 8
            drive.mirror(File(args[1]))
            println("Simulated Drive at ${drive.url}, ${drive.latencyMs} ms, ${drive.bytesPerSecond / 1000} kB/s")
            Thread.currentThread().join()
        }
        "icon" -> Icons.write(File(args[1]), File(args[2]))
        else -> println("samples <dir> <font> | serve <dir> [port] [latencyMs] [kbit/s]")
    }
}
