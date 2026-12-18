package app.fukreader.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/** Whether the OS has Reduce Motion (or "remove animations") turned on. */
@Composable expect fun systemReducesMotion(): Boolean

/** Handles the system back gesture. Does nothing on the Mac, where Escape is used. */
@Composable expect fun SystemBack(enabled: Boolean, onBack: () -> Unit)

/** Device tilt in -1..1 on both axes, or null if there is no sensor. */
@Composable expect fun deviceTilt(): androidx.compose.runtime.State<androidx.compose.ui.geometry.Offset>?

/** True on computers: pointer hover, keyboard hints, "this Mac". */
expect val isDesktop: Boolean

/** Decodes a picture, no wider than [width] if given. Ask for [pixels] to be able to read its colours. Call off the main thread. */
expect fun decodeBitmap(bytes: ByteArray, width: Int = 0, pixels: Boolean = false): ImageBitmap
/** Encodes as JPEG, at most [width] px wide. */
expect fun shrinkImage(bytes: ByteArray, width: Int): ByteArray
