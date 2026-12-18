package app.fukreader.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntRect

/** A decoded page, held in the form the GPU wants. */
expect class Texture { val width: Int; val height: Int }

/** Decodes all or part of an encoded page at a chosen size. Call off the main thread. */
expect class PageDecoder(bytes: ByteArray) {
    val width: Int
    val height: Int
    fun decode(source: IntRect, outWidth: Int, outHeight: Int): Texture
}

expect fun ImageBitmap.toTexture(): Texture
expect fun DrawScope.drawTexture(texture: Texture, dst: Rect, alpha: Float = 1f)

/** One page picture and where it lies on the stage, in pixels. */
class Placed(val texture: Texture, val rect: Rect)

/** Up to two pages side by side. */
class Scene(val a: Placed?, val b: Placed?)

/** Everything the curl shader needs for one frame. */
class CurlFrame(
    /** The spread the turning sheet belongs to, and the one it uncovers. */
    val current: Scene, val next: Scene,
    /** The turning sheet. Its left edge is the spine. Coordinates are mirrored for right-to-left books. */
    val sheet: Rect,
    val pose: CurlPose, val twoSided: Boolean, val mirrored: Boolean, val spine: Boolean,
    /** With several sheets in the air, only one of them draws the page lying on the left, and one the page uncovered on the right. */
    val left: Boolean = true, val right: Boolean = true,
)

/** A fold line through [axis], perpendicular to [dir], with the paper rolled around [radius]. */
class CurlPose(val axis: Offset, val dir: Offset, val radius: Float)

/** The compiled shader. One per stage. */
expect class CurlProgram() {
    fun draw(scope: DrawScope, frame: CurlFrame)
}

/** False on Android 12 and older, which can't run custom shaders. */
expect val curlSupported: Boolean
