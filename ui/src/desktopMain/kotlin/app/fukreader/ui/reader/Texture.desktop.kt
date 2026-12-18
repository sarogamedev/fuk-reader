package app.fukreader.ui.reader

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntRect
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface

actual class Texture(internal val image: Image) {
    actual val width get() = image.width
    actual val height get() = image.height
    internal val shader: Shader by lazy { image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null) }
}

actual class PageDecoder actual constructor(bytes: ByteArray) {
    private val image = Image.makeFromEncoded(bytes)
    actual val width get() = image.width
    actual val height get() = image.height

    actual fun decode(source: IntRect, outWidth: Int, outHeight: Int): Texture {
        val surface = Surface.makeRasterN32Premul(outWidth, outHeight)
        val sampling = if (source.width > outWidth * 1.4f) FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR) else CubicResampler(1 / 3f, 1 / 3f)
        surface.canvas.drawImageRect(
            image, org.jetbrains.skia.Rect.makeLTRB(source.left.toFloat(), source.top.toFloat(), source.right.toFloat(), source.bottom.toFloat()),
            org.jetbrains.skia.Rect.makeWH(outWidth.toFloat(), outHeight.toFloat()), sampling, null, true,
        )
        return Texture(surface.makeImageSnapshot()).also { surface.close() }
    }
}

actual fun ImageBitmap.toTexture() = Texture(Image.makeFromBitmap(asSkiaBitmap()))

actual fun DrawScope.drawTexture(texture: Texture, dst: Rect, alpha: Float) = drawIntoCanvas {
    val paint = Paint().apply { this.alpha = (alpha * 255).toInt().coerceIn(0, 255) }
    it.nativeCanvas.drawImageRect(
        texture.image, org.jetbrains.skia.Rect.makeWH(texture.width.toFloat(), texture.height.toFloat()),
        org.jetbrains.skia.Rect.makeLTRB(dst.left, dst.top, dst.right, dst.bottom), SamplingMode.LINEAR, paint, true,
    )
}

actual val curlSupported = true

actual class CurlProgram {
    private val effect = RuntimeEffect.makeForShader(CURL_SOURCE)
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private val empty = Shader.makeColor(0)

    actual fun draw(scope: DrawScope, frame: CurlFrame) {
        bind("curA", frame.current.a); bind("curB", frame.current.b); bind("nxtA", frame.next.a); bind("nxtB", frame.next.b)
        val s = frame.sheet
        builder.uniform("sheet", s.left, s.top, s.right, s.bottom)
        builder.uniform("axis", frame.pose.axis.x, frame.pose.axis.y); builder.uniform("dir", frame.pose.dir.x, frame.pose.dir.y)
        builder.uniform("radius", frame.pose.radius); builder.uniform("twoSided", if (frame.twoSided) 1f else 0f)
        builder.uniform("mirrored", if (frame.mirrored) 1f else 0f); builder.uniform("spine", if (frame.spine) 1f else 0f)
        builder.uniform("width", scope.size.width)
        builder.uniform("base", if (frame.left) 1f else 0f, if (frame.right) 1f else 0f)
        val shader = builder.makeShader()
        paint.shader = shader
        scope.drawIntoCanvas { it.nativeCanvas.drawRect(org.jetbrains.skia.Rect.makeWH(scope.size.width, scope.size.height), paint) }
        shader.close()
    }

    private fun bind(name: String, p: Placed?) {
        builder.child(name, p?.texture?.shader ?: empty)
        val r = p?.rect ?: Rect.Zero
        builder.uniform("r_$name", r.left, r.top, r.right, r.bottom)
        builder.uniform("s_$name", p?.texture?.width?.toFloat() ?: 0f, p?.texture?.height?.toFloat() ?: 0f)
    }
}
