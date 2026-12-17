package app.fukreader.devtools

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** The canvas's tilted "F#" mark, as a Mac icon and Android launcher layers. */
object Icons {
    private val INK = Color(0x0D, 0x0D, 0x0F); private val ACCENT = Color(0xB9, 0xA3, 0xFF)

    fun write(project: File, fontFile: File) {
        val font = Font.createFont(Font.TRUETYPE_FONT, fontFile)
        val set = File(project, "desktopApp/build/icon.iconset").apply { mkdirs() }
        for (s in listOf(16, 32, 128, 256, 512)) { ImageIO.write(mac(s, font), "png", File(set, "icon_${s}x$s.png")); ImageIO.write(mac(s * 2, font), "png", File(set, "icon_${s}x$s@2x.png")) }
        check(ProcessBuilder("iconutil", "-c", "icns", set.path, "-o", File(project, "desktopApp/icon.icns").path).inheritIO().start().waitFor() == 0)
        val res = File(project, "androidApp/src/main/res")
        ImageIO.write(mark(432, font, .40), "png", File(res, "drawable-xxxhdpi").apply { mkdirs() }.resolve("ic_mark.png"))
    }

    private fun canvas(s: Int, draw: (java.awt.Graphics2D) -> Unit) = BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB).also { i ->
        i.createGraphics().apply { setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE); draw(this); dispose() }
    }

    private fun mac(s: Int, font: Font) = canvas(s) { g ->
        val m = s * .098; g.color = INK; g.fill(RoundRectangle2D.Double(m, m, s - 2 * m, s - 2 * m, s * .36, s * .36)); tile(g, s.toDouble(), font, .50)
    }

    private fun mark(s: Int, font: Font, k: Double) = canvas(s) { g -> tile(g, s.toDouble(), font, k) }

    private fun tile(g: java.awt.Graphics2D, s: Double, font: Font, k: Double) {
        val w = s * k; g.rotate(Math.toRadians(-6.0), s / 2, s / 2); val tile = RoundRectangle2D.Double((s - w) / 2, (s - w) / 2, w, w, w * .44, w * .44)
        g.color = ACCENT; g.fill(tile); g.clip(tile); g.color = Color(0, 0, 0, 60)
        val step = w / 9; for (y in 0..9) for (x in 0..9) g.fill(Ellipse2D.Double((s - w) / 2 + x * step, (s - w) / 2 + y * step, step * .3, step * .3)); g.clip = null
        val shape = font.deriveFont((w * .5).toFloat()).createGlyphVector(g.fontRenderContext, "F#").outline; val b = shape.bounds2D
        g.translate(s / 2 - b.centerX, s / 2 - b.centerY); g.color = INK; g.fill(shape)
    }
}
