package `in`.gauthama.galvanizer.bar

import android.graphics.Rect
import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalView

/**
 * Compose: marks this composable as something the collapsed Galvanizer button must not cover.
 * Bounds follow every re-position (move, resize, rotation, scroll); the obstacle is dropped when the node leaves the
 * composition, and ignored while it is scrolled fully off screen. Compose is compileOnly: Views-only hosts never load this.
 */
fun Modifier.galvanizerAvoid(): Modifier = this then AvoidElement

private object AvoidElement : ModifierNodeElement<AvoidNode>() {
    override fun create() = AvoidNode()
    override fun update(node: AvoidNode) = Unit
    override fun equals(other: Any?) = other === this
    override fun hashCode() = 0x6a1
}

private class AvoidNode : Modifier.Node(), GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var view: View? = null
    private var rect: Rect? = null
    private val entry = Obstacles.Entry(root = { view?.rootView }, rect = { rect })

    override fun onAttach() { view = currentValueOf(LocalView); Obstacles.add(entry) }
    override fun onDetach() { Obstacles.remove(entry); rect = null; view = null }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val b = coordinates.boundsInWindow() // clipped to the window: empty when off screen
        val r = if (coordinates.isAttached && b.width > 0f && b.height > 0f) Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()) else null
        if (r != rect) { rect = r; Obstacles.changed() }
    }
}
