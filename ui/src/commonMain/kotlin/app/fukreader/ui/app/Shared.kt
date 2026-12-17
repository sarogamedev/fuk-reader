package app.fukreader.ui.app

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.motion.Motion

@OptIn(ExperimentalSharedTransitionApi::class)
class Shared(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)
val LocalShared = staticCompositionLocalOf<Shared?> { null }

/** Marks a cover that flies to the same [key] on the next screen. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.hero(key: String, corner: Dp): Modifier {
    val shared = LocalShared.current
    if (shared == null || LocalReduceMotion.current) return this
    return with(shared.scope) {
        this@hero.sharedElement(
            rememberSharedContentState(key), shared.visibility, boundsTransform = BoundsTransform { _, _ -> Motion.hero },
            clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(corner)),
        )
    }
}

/** Minutes ago, hours ago … in the design's short form. */
fun ago(then: Long, now: Long): String {
    val m = (now - then) / 60_000
    return when { m < 1 -> "just now"; m < 60 -> "${m}m ago"; m < 48 * 60 -> "${m / 60}h ago"; else -> "${m / 1440}d ago" }
}
