package app.fukreader.ui.motion

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect

/** True when the system asks for less movement: everything becomes a short fade. */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** How many rows of a list to show: a few at first, the rest over the next frames, so arriving never costs one long frame. */
@androidx.compose.runtime.Composable
fun rampUp(total: Int, start: Int = 4, step: Int = 3): Int {
    var n by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(start) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (n < 24) androidx.compose.runtime.withFrameNanos { n += step }; n = Int.MAX_VALUE }
    return minOf(n, total)
}

/** The one set of motion curves used across the app. */
object Motion {
    /** Chips, buttons, badges: quick with a little life. */
    fun <T> snappy(): FiniteAnimationSpec<T> = spring(dampingRatio = .78f, stiffness = 520f)
    /** Panels and bars. */
    fun <T> smooth(): FiniteAnimationSpec<T> = spring(dampingRatio = .92f, stiffness = 320f)
    /** Covers flying between screens. */
    val hero: FiniteAnimationSpec<Rect> = spring(dampingRatio = .84f, stiffness = 260f, visibilityThreshold = Rect.VisibilityThreshold)
    /** NEW badges landing. */
    fun <T> stamp(): FiniteAnimationSpec<T> = spring(dampingRatio = .48f, stiffness = 620f)
    /** Covers fanning in. */
    fun <T> drift(): FiniteAnimationSpec<T> = spring(dampingRatio = .62f, stiffness = Spring.StiffnessLow)
    fun <T> fade(ms: Int = 180): FiniteAnimationSpec<T> = tween(ms)

    /** A page falling over: slow to lift, quick through the middle, soft landing. */
    val page = CubicBezierEasing(.42f, .02f, .18f, 1f)
}
