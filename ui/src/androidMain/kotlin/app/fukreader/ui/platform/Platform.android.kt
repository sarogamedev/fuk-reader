package app.fukreader.ui.platform

import java.nio.ByteBuffer
import android.os.Build
import android.graphics.ImageDecoder
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream

@Composable actual fun systemReducesMotion(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

@Composable actual fun SystemBack(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)

@Composable actual fun deviceTilt(): State<Offset>? {
    val context = LocalContext.current
    val tilt = remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(Unit) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val listener = object : SensorEventListener {
            private var rest: Offset? = null
            override fun onSensorChanged(e: SensorEvent) {
                val now = Offset(-e.values[0] / 6f, e.values[1] / 6f)
                // However the phone is held when the screen opens counts as level.
                val r = rest ?: now.also { rest = it }
                val d = now - r
                tilt.value = tilt.value * .88f + Offset(d.x.coerceIn(-1f, 1f), d.y.coerceIn(-1f, 1f)) * .12f
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onDispose { sensors.unregisterListener(listener) }
    }
    return tilt
}

actual val isDesktop = false

actual fun decodeBitmap(bytes: ByteArray, width: Int, pixels: Boolean): ImageBitmap {
    if (Build.VERSION.SDK_INT >= 28) runCatching {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            val w = info.size.width; val h = info.size.height
            if (width in 1 until w) d.setTargetSize(width, (h.toLong() * width / w).toInt().coerceAtLeast(1))
            // Large pictures go to the GPU from here, not while a frame is being drawn.
            d.allocator = if (pixels || width in 1..256) ImageDecoder.ALLOCATOR_SOFTWARE else ImageDecoder.ALLOCATOR_HARDWARE
        }.also { if (!pixels) it.prepareToDraw() }.asImageBitmap()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
    var sample = 1; if (width > 0) while (bounds.outWidth / (sample * 2) >= width) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }).asImageBitmap()
}

actual fun shrinkImage(bytes: ByteArray, width: Int): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    require(bounds.outWidth > 0) { "This page is not a readable image" }
    val w = minOf(width, bounds.outWidth); val h = (bounds.outHeight.toLong() * w / bounds.outWidth).toInt().coerceAtLeast(1)
    var sample = 1; while (bounds.outWidth / (sample * 2) >= w) sample *= 2
    val part = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    return ByteArrayOutputStream().also { Bitmap.createScaledBitmap(part, w, h, true).compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray()
}
