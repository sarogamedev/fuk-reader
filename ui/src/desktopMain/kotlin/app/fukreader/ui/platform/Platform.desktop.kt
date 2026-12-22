package app.fukreader.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.fukreader.engine.Windows
import app.fukreader.engine.onWindows
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

private val reduceMotion by lazy {
    if (onWindows) Windows.reducesMotion() else runCatching {
        ProcessBuilder("defaults", "read", "com.apple.universalaccess", "reduceMotion").start().inputStream.bufferedReader().readText().trim() == "1"
    }.getOrDefault(false)
}

@Composable actual fun systemReducesMotion(): Boolean = reduceMotion
@Composable actual fun SystemBack(enabled: Boolean, onBack: () -> Unit) = Unit
@Composable actual fun deviceTilt(): State<Offset>? = null
actual val isDesktop = true

actual fun decodeBitmap(bytes: ByteArray, width: Int, pixels: Boolean): ImageBitmap {
    val image = Image.makeFromEncoded(bytes)
    if (width <= 0 || image.width <= width) return image.toComposeImageBitmap()
    val h = (image.height.toLong() * width / image.width).toInt().coerceAtLeast(1); val surface = Surface.makeRasterN32Premul(width, h)
    surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(width.toFloat(), h.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
    return surface.makeImageSnapshot().toComposeImageBitmap()
}

actual fun shrinkImage(bytes: ByteArray, width: Int): ByteArray {
    val image = Image.makeFromEncoded(bytes)
    val w = minOf(width, image.width); val h = (image.height.toLong() * w / image.width).toInt().coerceAtLeast(1)
    val surface = Surface.makeRasterN32Premul(w, h)
    surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
    return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 86)!!.bytes
}
