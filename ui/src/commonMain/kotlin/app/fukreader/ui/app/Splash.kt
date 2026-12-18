package app.fukreader.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.fukreader.ui.connect.Brand
import app.fukreader.ui.connect.Fan
import app.fukreader.ui.design.Ink
import app.fukreader.ui.motion.LocalReduceMotion
import app.fukreader.ui.platform.deviceTilt
import kotlinx.coroutines.delay

/** Opens the app with three covers from the shelf, picked at random each time. A touch cuts it short. */
@Composable
fun Splash(model: AppModel, wide: Boolean) {
    val picks = model.splash ?: return
    val still = LocalReduceMotion.current; val tilt = deviceTilt()
    val gone = remember { Animatable(0f) }; var skip by remember { mutableStateOf(false) }
    LaunchedEffect(picks.isNotEmpty(), skip) {
        if (picks.isEmpty() && !skip) return@LaunchedEffect
        if (!skip) delay(if (still) 500L else 1450L) // long enough for the covers to fan out and settle
        gone.animateTo(1f, tween(if (skip) 160 else 340)); model.endSplash()
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - gone.value }.background(Ink.Background).pointerInput(Unit) {
            awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); if (e.type == PointerEventType.Press) skip = true; e.changes.forEach { it.consume() } } }
        },
        Alignment.Center,
    ) {
        if (picks.isNotEmpty()) {
            val scale = if (wide) 1.45f else 1f
            Column(Modifier.graphicsLayer { val k = 1f + .05f * gone.value; scaleX = k; scaleY = k }, Arrangement.spacedBy(36.dp), Alignment.CenterHorizontally) {
                Fan({ tilt?.value ?: androidx.compose.ui.geometry.Offset.Zero }, scale, Modifier.width(342.dp * scale), model.covers, picks)
                Brand()
            }
        }
    }
}
