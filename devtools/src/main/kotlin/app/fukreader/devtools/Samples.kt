package app.fukreader.devtools

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.random.Random

/** Draws original placeholder comics in the style of the design canvas. */
object Samples {
    class Title(val name: String, val color: Color, val issues: Int, val pages: IntRange = 24..36)

    private val INK = Color(0x11, 0x11, 0x11)
    private val PAPER = Color(0xF4, 0xF1, 0xEA)
    private val PALETTE = listOf(0x3DDBFF, 0xFF4D2E, 0xB9A3FF, 0xB4FF39, 0xFF8AD8).map(::Color)
    private val LINES = listOf(
        "You came back for the halo?", "Nobody leaves the Saints.", "Not even you.", "The signal is getting closer.",
        "Don't look at the moon.", "It was never a weapon.", "Run. Now.", "Who turned the city off?", "That's not my shadow.",
        "Three minutes. Maybe two.", "You hear that?", "We buried this place.",
    )
    private val SFX = listOf("KRAK!", "THOOM", "ZZZT", "WHAM", "SKREE", "BLAM!", "FWIP")
    private val CAPTIONS = listOf("NEW HALCYON. 3:14 A.M.", "ELSEWHERE.", "SIX HOURS EARLIER.", "THE UNDERGRID.", "DAWN, FINALLY.")

    val LIBRARY = listOf(
        Title("Neon Saints", Color(0xB9A3FF), 24), Title("Ghost Circuit", Color(0xB4FF39), 31), Title("Iron Halo", Color(0xFF4D2E), 12),
        Title("Dead Signal", Color(0x3DDBFF), 9), Title("Red Meridian", Color(0xFF8AD8), 6), Title("Paper Tigers", PAPER, 18),
    )

    fun generate(root: File, fontFile: File, titles: List<Title> = LIBRARY) {
        val display = Font.createFont(Font.TRUETYPE_FONT, fontFile)
        val pool = Executors.newFixedThreadPool(4)
        titles.forEachIndexed { t, title ->
            val dir = File(root, title.name).apply { mkdirs() }
            for (n in 1..title.issues) pool.submit {
                runCatching {
                    val out = File(dir, "${title.name} ${"%03d".format(n)}.cbz")
                    // One issue per title is print-sized, so streaming is tested on realistic files.
                    val big = n == 8 || (title.issues < 8 && n == 2)
                    if (!out.exists()) issue(out, display, title, n, big, Random(t * 1000 + n))
                    out.setLastModified(System.currentTimeMillis() - (title.issues - n) * 9L * 86_400_000 - t * 3_600_000L)
                }.onFailure { it.printStackTrace() }
            }
        }
        pool.shutdown(); pool.awaitTermination(1, TimeUnit.HOURS)
    }

    private fun issue(out: File, font: Font, title: Title, n: Int, big: Boolean, rnd: Random) {
        val pages = if (big) 32 else title.pages.random(rnd)
        val (w, h) = if (big) 1988 to 3056 else 1040 to 1600
        val tmp = File(out.path + ".tmp")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            for (p in 1..pages) {
                val wide = p == 12 && n % 4 == 0
                val image = BufferedImage(if (wide) w * 2 else w, h, BufferedImage.TYPE_INT_RGB)
                val g = image.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.scale(w / 1040.0, w / 1040.0)
                if (p == 1) cover(g, font, title, n, h * 1040.0 / w) else page(g, font, title, p, if (wide) 2080.0 else 1040.0, h * 1040.0 / w, rnd)
                g.dispose()
                if (big) grain(image, rnd)
                stored(zip, "%03d.jpg".format(p), jpeg(image, if (big) 0.93f else 0.8f))
            }
        }
        tmp.renameTo(out)
    }

    private fun cover(g: Graphics2D, font: Font, t: Title, n: Int, h: Double) {
        g.color = t.color; g.fill(Rectangle2D.Double(0.0, 0.0, 1040.0, h))
        dots(g, 0.0, 0.0, 1040.0, h, 34.0, 5.5)
        val r = Random(t.name.hashCode() * 31 + n)
        val accent = PALETTE.filter { it != t.color }.random(r)
        val cx = 520 + r.nextInt(-160, 160); val cy = 640 + r.nextInt(-90, 90); val rad = 250 + r.nextInt(120)
        g.color = accent; g.fill(Ellipse2D.Double((cx - rad).toDouble(), (cy - rad).toDouble(), rad * 2.0, rad * 2.0))
        g.color = INK; g.stroke = BasicStroke(14f); g.draw(Ellipse2D.Double((cx - rad).toDouble(), (cy - rad).toDouble(), rad * 2.0, rad * 2.0))
        figure(g, cx.toDouble(), h - 330, 460.0, h * 0.42)
        skyline(g, 0.0, h, 1040.0, 340.0, r)
        g.color = INK; g.font = font.deriveFont(60f); g.drawString("#%02d".format(n), 56f, 110f)
        g.font = font.deriveFont(168f); g.color = PAPER
        val words = t.name.uppercase().split(' ')
        words.forEachIndexed { i, s -> g.drawString(s, 50f, (h - 60 - (words.size - 1 - i) * 150).toFloat()) }
    }

    private fun page(g: Graphics2D, font: Font, t: Title, p: Int, w: Double, h: Double, r: Random) {
        g.color = PAPER; g.fill(Rectangle2D.Double(0.0, 0.0, w, h))
        val rows = r.nextInt(2, 4); val gap = 18.0; val m = 30.0
        val weights = List(rows) { r.nextDouble(0.8, 1.4) }
        var y = m
        for (row in 0 until rows) {
            val rh = (h - 2 * m - gap * (rows - 1)) * weights[row] / weights.sum()
            val cols = if (w > 1500) r.nextInt(2, 5) else r.nextInt(1, 3)
            var x = m
            val cw = List(cols) { r.nextDouble(0.8, 1.3) }
            for (c in 0 until cols) {
                val pw = (w - 2 * m - gap * (cols - 1)) * cw[c] / cw.sum()
                panel(g, font, x, y, pw, rh, if (row == 0 && c == 0) t.color else PALETTE.random(r), r, row == 0 && c == 0)
                x += pw + gap
            }
            y += rh + gap
        }
        g.color = INK; g.font = font.deriveFont(24f); g.drawString("$p", (w - 64).toFloat(), (h - 6).toFloat())
    }

    private fun panel(g: Graphics2D, font: Font, x: Double, y: Double, w: Double, h: Double, color: Color, r: Random, first: Boolean) {
        val clip = g.clip; val rect = Rectangle2D.Double(x, y, w, h)
        g.clip(rect); g.color = color; g.fill(rect); dots(g, x, y, w, h, 18.0, 3.2)
        when (r.nextInt(4)) {
            0 -> skyline(g, x, y + h, w, h * 0.55, r)
            1 -> figure(g, x + w * r.nextDouble(0.35, 0.7), y + h, minOf(w * 0.45, h * 0.6), h * 0.8)
            2 -> { // sound effect over speed lines
                g.color = Color(17, 17, 17, 60); g.stroke = BasicStroke(5f)
                for (a in 0 until 40) { val an = a / 40.0 * Math.PI * 2; g.draw(java.awt.geom.Line2D.Double(x + w / 2 + Math.cos(an) * h * .25, y + h / 2 + Math.sin(an) * h * .25, x + w / 2 + Math.cos(an) * (w + h), y + h / 2 + Math.sin(an) * (w + h))) }
                val s = SFX.random(r); val f = font.deriveFont(100f); val tw = g.getFontMetrics(f).stringWidth(s); val k = (w * .72 / tw).coerceAtMost(h / 190)
                val shape = f.createGlyphVector(g.fontRenderContext, s).outline; val b = shape.bounds2D
                val at = AffineTransform().apply { translate(x + w / 2, y + h / 2); rotate(-0.17); scale(k, k); translate(-b.centerX, -b.centerY) }
                val o = at.createTransformedShape(shape); g.color = INK; g.stroke = BasicStroke(16f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(o)
                g.color = if (color.rgb == PALETTE[1].rgb) PALETTE[3] else PALETTE[1]; g.fill(o)
            }
            else -> {
                val d = minOf(w, h) * .62; g.color = INK; g.stroke = BasicStroke((d * .09).toFloat())
                g.fill(Rectangle2D.Double(x, y + h * .8, w, h * .2)); g.draw(Ellipse2D.Double(x + w / 2 - d / 2, y + h * .45 - d / 2, d, d))
                figure(g, x + w / 2, y + h, d * .34, h * .5)
            }
        }
        if (first) caption(g, CAPTIONS.random(r), x + 18, y + 16) else if (w > 260) bubble(g, LINES.random(r), x + 20, y + 20, minOf(w - 60, 330.0))
        g.clip = clip; g.color = INK; g.stroke = BasicStroke(8f); g.draw(rect)
    }

    private fun figure(g: Graphics2D, cx: Double, base: Double, w: Double, h: Double) {
        g.color = INK
        g.fill(RoundRectangle2D.Double(cx - w / 2, base - h * .66, w, h, w * .9, w * .9))
        g.fill(Ellipse2D.Double(cx - w * .24, base - h, w * .48, h * .4))
    }

    private fun skyline(g: Graphics2D, x: Double, base: Double, w: Double, h: Double, r: Random) {
        g.color = INK; var px = x
        val path = Path2D.Double().apply { moveTo(x, base) }
        while (px < x + w) { val bw = r.nextDouble(w * .05, w * .14); val top = base - h * r.nextDouble(.3, 1.0); path.lineTo(px, top); px += bw; path.lineTo(px, top) }
        path.lineTo(x + w, base); path.closePath(); g.fill(path)
    }

    private fun dots(g: Graphics2D, x: Double, y: Double, w: Double, h: Double, step: Double, r: Double) {
        g.color = Color(0, 0, 0, 70)
        var yy = y; while (yy < y + h) { var xx = x; while (xx < x + w) { g.fill(Ellipse2D.Double(xx, yy, r * 2, r * 2)); xx += step }; yy += step }
    }

    private fun caption(g: Graphics2D, s: String, x: Double, y: Double) {
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 26); val w = g.fontMetrics.stringWidth(s) + 28
        g.color = PALETTE[2]; g.fillRect(x.toInt(), y.toInt(), w, 46); g.color = INK; g.stroke = BasicStroke(5f); g.drawRect(x.toInt(), y.toInt(), w, 46)
        g.drawString(s, (x + 14).toFloat(), (y + 33).toFloat())
    }

    private fun bubble(g: Graphics2D, s: String, x: Double, y: Double, max: Double) {
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 27); val fm = g.fontMetrics
        val lines = ArrayList<String>(); var cur = ""
        for (w in s.split(' ')) { val n = if (cur.isEmpty()) w else "$cur $w"; if (fm.stringWidth(n) > max - 44 && cur.isNotEmpty()) { lines += cur; cur = w } else cur = n }
        lines += cur
        val bw = lines.maxOf { fm.stringWidth(it) } + 44.0; val bh = lines.size * 34 + 30.0
        val b = RoundRectangle2D.Double(x, y, bw, bh, 46.0, 46.0)
        g.color = Color.WHITE; g.fill(b); g.color = INK; g.stroke = BasicStroke(5f); g.draw(b)
        lines.forEachIndexed { i, l -> g.drawString(l, (x + 22).toFloat(), (y + 42 + i * 34).toFloat()) }
    }

    /** Scanner-like grain, so big pages compress like real scans (about 2.5 MB each). */
    private fun grain(img: BufferedImage, r: Random) {
        val row = IntArray(img.width); val seed = java.util.SplittableRandom(r.nextLong())
        for (y in 0 until img.height) {
            img.getRGB(0, y, img.width, 1, row, 0, img.width)
            for (x in row.indices) { val d = seed.nextInt(-9, 10); val c = row[x]
                fun ch(s: Int) = (((c shr s) and 255) + d).coerceIn(0, 255) shl s
                row[x] = ch(16) or ch(8) or ch(0) }
            img.setRGB(0, y, img.width, 1, row, 0, img.width)
        }
    }

    private fun jpeg(img: BufferedImage, q: Float): ByteArray {
        val w = ImageIO.getImageWritersByFormatName("jpg").next(); val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { s ->
            w.output = s
            w.write(null, IIOImage(img, null, null), w.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = q })
        }
        w.dispose(); return out.toByteArray()
    }

    fun stored(zip: ZipOutputStream, name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name).apply { method = ZipEntry.STORED; size = data.size.toLong(); compressedSize = size; crc = CRC32().apply { update(data) }.value })
        zip.write(data); zip.closeEntry()
    }
}
