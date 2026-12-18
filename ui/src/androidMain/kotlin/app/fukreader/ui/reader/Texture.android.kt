package app.fukreader.ui.reader

import android.graphics.ColorSpace
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.BitmapShader
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntRect
import java.nio.ByteBuffer

actual class Texture(internal val bitmap: Bitmap) {
    actual val width get() = bitmap.width
    actual val height get() = bitmap.height
    internal val shader by lazy { BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR } }
}

/** Every picture ends up in the same kind of GPU memory, so the curl shader is compiled once and not again in the middle of a turn. */
private fun Bitmap.onGpu(): Bitmap = if (Build.VERSION.SDK_INT >= 28) copy(Bitmap.Config.HARDWARE, false)?.also { recycle() } ?: this else this

actual class PageDecoder actual constructor(private val bytes: ByteArray) {
    private val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    init { require(bounds.outWidth > 0) { "This page is not a readable image" } }
    actual val width get() = bounds.outWidth
    actual val height get() = bounds.outHeight

    actual fun decode(source: IntRect, outWidth: Int, outHeight: Int): Texture {
        val whole = source.width == width && source.height == height
        if (whole && Build.VERSION.SDK_INT >= 28) runCatching {
            // Decodes, scales and uploads to the GPU in one step, on this background thread.
            return Texture(ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, _, _ ->
                d.setTargetSize(outWidth, outHeight); d.allocator = ImageDecoder.ALLOCATOR_HARDWARE; d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            })
        }
        var sample = 1
        while (source.width / (sample * 2) >= outWidth) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val part = if (whole) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) else {
            @Suppress("DEPRECATION") val region = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)!!
            try { region.decodeRegion(android.graphics.Rect(source.left, source.top, source.right, source.bottom), options) } finally { region.recycle() }
        }
        return Texture((if (part.width == outWidth && part.height == outHeight) part else Bitmap.createScaledBitmap(part, outWidth, outHeight, true)).onGpu())
    }
}

actual fun ImageBitmap.toTexture() = Texture(asAndroidBitmap().onGpu())

private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

actual fun DrawScope.drawTexture(texture: Texture, dst: Rect, alpha: Float) = drawIntoCanvas {
    bitmapPaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
    it.nativeCanvas.drawBitmap(texture.bitmap, null, RectF(dst.left, dst.top, dst.right, dst.bottom), bitmapPaint)
}

actual val curlSupported = Build.VERSION.SDK_INT >= 33

actual class CurlProgram {
    private val impl = if (Build.VERSION.SDK_INT >= 33) Impl() else null
    actual fun draw(scope: DrawScope, frame: CurlFrame) { if (Build.VERSION.SDK_INT >= 33) impl!!.draw(scope, frame) }

    @RequiresApi(33)
    private class Impl {
        private val program = RuntimeShader(CURL_SOURCE)
        private val paint = Paint()
        private val empty = BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).onGpu(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        fun draw(scope: DrawScope, frame: CurlFrame) {
            bind("curA", frame.current.a); bind("curB", frame.current.b); bind("nxtA", frame.next.a); bind("nxtB", frame.next.b)
            val s = frame.sheet
            program.setFloatUniform("sheet", s.left, s.top, s.right, s.bottom)
            program.setFloatUniform("axis", frame.pose.axis.x, frame.pose.axis.y); program.setFloatUniform("dir", frame.pose.dir.x, frame.pose.dir.y)
            program.setFloatUniform("radius", frame.pose.radius); program.setFloatUniform("twoSided", if (frame.twoSided) 1f else 0f)
            program.setFloatUniform("mirrored", if (frame.mirrored) 1f else 0f); program.setFloatUniform("spine", if (frame.spine) 1f else 0f)
            program.setFloatUniform("width", scope.size.width)
            program.setFloatUniform("base", if (frame.left) 1f else 0f, if (frame.right) 1f else 0f)
            paint.shader = program
            scope.drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, scope.size.width, scope.size.height, paint) }
        }

        private fun bind(name: String, p: Placed?) {
            program.setInputShader(name, p?.texture?.shader ?: empty)
            val r = p?.rect ?: Rect.Zero
            program.setFloatUniform("r_$name", r.left, r.top, r.right, r.bottom)
            program.setFloatUniform("s_$name", p?.texture?.width?.toFloat() ?: 0f, p?.texture?.height?.toFloat() ?: 0f)
        }
    }
}
