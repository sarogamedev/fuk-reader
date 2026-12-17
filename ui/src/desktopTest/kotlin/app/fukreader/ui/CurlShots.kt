package app.fukreader.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import app.fukreader.ui.reader.*
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test

class CurlShots {
    private val root = File(System.getProperty("user.dir")).let { if (it.name == "ui") it.parentFile else it }
    private val out = File(root, "ui/build/shots").apply { mkdirs() }

    private fun page(issue: String, n: Int, w: Int, h: Int): Texture {
        val bytes = ZipFile(File(root, "samples/Comics/$issue.cbz")).use { z -> z.getInputStream(z.getEntry("%03d.jpg".format(n))).readBytes() }
        return PageDecoder(bytes).let { it.decode(IntRect(0, 0, it.width, it.height), w, h) }
    }

    private fun shot(name: String, w: Int, h: Int, frame: CurlFrame) {
        val scene = ImageComposeScene(w, h) { val p = remember { CurlProgram() }; Canvas(Modifier.fillMaxSize()) { drawRect(androidx.compose.ui.graphics.Color(0xFF050506)); p.draw(this, frame) } }
        File(out, "$name.png").writeBytes(scene.render().encodeToData()!!.bytes); scene.close()
    }

    @Test fun poses() {
        val w = 390; val h = 600; val full = Rect(0f, 0f, 390f, 600f)
        val a = page("Neon Saints/Neon Saints 008", 14, w, h); val b = page("Neon Saints/Neon Saints 008", 15, w, h)
        listOf(.12f, .35f, .62f, .85f).forEachIndexed { i, t ->
            val grab = Offset(390f, 520f); val f = Offset(390f - 780f * t, 520f - 170f * kotlin.math.sin(t * Math.PI).toFloat())
            shot("single$i", w, h, CurlFrame(Scene(Placed(a, full), null), Scene(Placed(b, full), null), full, curlPose(full, grab, f), false, false, false))
        }
        val grab = Offset(390f, 90f); shot("topcorner", w, h, CurlFrame(Scene(Placed(a, full), null), Scene(Placed(b, full), null), full, curlPose(full, grab, Offset(150f, 260f)), false, false, false))
        shot("rtl", w, h, CurlFrame(Scene(Placed(a, full), null), Scene(Placed(b, full), null), full, curlPose(full, Offset(390f, 520f), Offset(120f, 380f)), false, true, false))
        // spread
        val sw = 390f; val m = 30f; val c = 410f
        val l = Rect(c - sw, m, c, m + 600); val r = Rect(c, m, c + sw, m + 600)
        val p = (13..16).map { page("Dead Signal/Dead Signal 008", it, w, h) }
        listOf(.0f, .3f, .55f, .8f).forEachIndexed { i, t ->
            val g = Offset(r.right, 560f); val f = Offset(g.x - 2 * sw * t, g.y - 150f * kotlin.math.sin(t * Math.PI).toFloat())
            shot("spread$i", 820, 660, CurlFrame(Scene(Placed(p[0], l), Placed(p[1], r)), Scene(Placed(p[2], l), Placed(p[3], r)), r, curlPose(r, g, f), true, false, true))
        }
    }
}
