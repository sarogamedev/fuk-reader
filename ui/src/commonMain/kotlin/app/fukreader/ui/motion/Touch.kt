package app.fukreader.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.fukreader.ui.design.Ink
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Press, hover and focus feedback. Nothing runs, or even exists, until the first touch:
 * a shelf of a hundred covers costs the same as none.
 */
data class PressFeedback(private val lift: Float, private val shape: Shape) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, lift, shape)

    private class Node(private val source: InteractionSource, private val lift: Float, private val shape: Shape) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val size = Animatable(1f); private var focused = false

        override fun onAttach() {
            coroutineScope.launch {
                var pressed = 0; var hovered = 0; var focus = 0; var run: Job? = null
                source.interactions.collect { i ->
                    when (i) {
                        is PressInteraction.Press -> pressed++; is PressInteraction.Release, is PressInteraction.Cancel -> pressed--
                        is HoverInteraction.Enter -> hovered++; is HoverInteraction.Exit -> hovered--
                        is FocusInteraction.Focus -> focus++; is FocusInteraction.Unfocus -> focus--
                    }
                    if (focused != focus > 0) { focused = focus > 0; invalidateDraw() }
                    if (!currentValueOf(LocalReduceMotion)) { run?.cancel(); run = launch { size.animateTo(if (pressed > 0) .955f else if (hovered > 0) lift else 1f, Motion.snappy()) } }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            val k = this@Node.size.value
            if (k == 1f) drawContent() else scale(k) { this@draw.drawContent() }
            if (focused) drawOutline(shape.createOutline(size, layoutDirection, this), Ink.Accent, style = Stroke(2.dp.toPx()))
        }
    }
}

/** Covers lean towards the pointer and catch the light. */
data class LeanElement(private val corner: Dp) : ModifierNodeElement<LeanNode>() {
    override fun create() = LeanNode(corner)
    override fun update(node: LeanNode) { node.corner = corner }
    override fun InspectorInfo.inspectableProperties() { name = "lean" }
}

class LeanNode(var corner: Dp) : Modifier.Node(), PointerInputModifierNode, LayoutModifierNode, DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var x: Animatable<Float, *>? = null
    private var y: Animatable<Float, *>? = null
    private var on: Animatable<Float, *>? = null

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Initial || currentValueOf(LocalReduceMotion)) return
        when (pointerEvent.type) {
            PointerEventType.Enter, PointerEventType.Move -> pointerEvent.changes.first().position.let { go(it.x / bounds.width * 2 - 1, it.y / bounds.height * 2 - 1, 1f) }
            PointerEventType.Exit -> if (x != null) go(0f, 0f, 0f)
            else -> Unit
        }
    }
    override fun onCancelPointerInput() { if (x != null) go(0f, 0f, 0f) }

    private fun go(tx: Float, ty: Float, t: Float) {
        val first = x == null
        val ax = x ?: Animatable(0f).also { x = it }; val ay = y ?: Animatable(0f).also { y = it }; val a = on ?: Animatable(0f).also { on = it }
        if (first) invalidatePlacement()
        @Suppress("UNCHECKED_CAST") fun Animatable<Float, *>.to(v: Float) { val self = this as Animatable<Float, androidx.compose.animation.core.AnimationVector1D>; if (self.targetValue != v) coroutineScope.launch { self.animateTo(v, if (t > 0) Motion.smooth() else Motion.drift()) } }
        ax.to(tx); ay.to(ty); a.to(t)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints) = measurable.measure(constraints).let { p ->
        layout(p.width, p.height) {
            if (x == null) p.place(0, 0) else p.placeWithLayer(0, 0) {
                rotationY = (x!!.value as Float) * 11f; rotationX = -(y!!.value as Float) * 8f; cameraDistance = 10f; val k = 1f + .045f * (on!!.value as Float); scaleX = k; scaleY = k
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val light = on?.value as Float? ?: return; if (light < .01f) return
        val c = Offset(((x!!.value as Float) + 1) / 2 * size.width, ((y!!.value as Float) + 1) / 2 * size.height)
        drawRoundRect(Brush.radialGradient(listOf(Color.White.copy(alpha = (.30f * light).coerceIn(0f, 1f)), Color.Transparent), c, size.maxDimension * .62f), cornerRadius = CornerRadius(corner.toPx()), blendMode = BlendMode.Plus)
    }
}
