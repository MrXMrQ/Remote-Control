package de.mrxmrq.remotecontrol.feature.touchpad

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.network.input.PointerButton

/**
 * A mouse made of separate parts: left and right button, wheel and palm, with a small gap
 * between them. The part for [button] is filled, the others are outlined.
 */
@Composable
internal fun MouseButtonIcon(button: PointerButton, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 24.dp, height = 34.dp)) {
        val stroke = 1.6.dp.toPx()
        val gap = 2.dp.toPx()
        // Outlines are drawn on the path's center, so keep them inside the canvas.
        val bounds = Rect(0f, 0f, size.width, size.height).deflate(stroke / 2)
        val body = roundRect(bounds, bounds.width / 2)
        val split = bounds.top + bounds.height * 0.44f
        val middle = bounds.center.x

        val wheelWidth = 6.dp.toPx()
        val wheel = roundRect(
            Rect(
                left = middle - wheelWidth / 2,
                top = bounds.top + bounds.height * 0.13f,
                right = middle + wheelWidth / 2,
                bottom = bounds.top + bounds.height * 0.13f + 10.dp.toPx()
            ),
            wheelWidth / 2
        )
        val wheelHole = roundRect(wheel.getBounds().inflate(gap), wheelWidth / 2 + gap)

        val left = part(body, Rect(bounds.left, bounds.top, middle - gap / 2, split - gap / 2))
            .without(wheelHole)
        val right = part(body, Rect(middle + gap / 2, bounds.top, bounds.right, split - gap / 2))
            .without(wheelHole)
        val palm = part(body, Rect(bounds.left, split + gap / 2, bounds.right, bounds.bottom))

        val outline = Stroke(width = stroke, join = StrokeJoin.Round)
        val muted = color.copy(alpha = color.alpha * 0.55f)
        drawPart(left, button == PointerButton.Left, color, muted, outline)
        drawPart(right, button == PointerButton.Right, color, muted, outline)
        drawPart(wheel, button == PointerButton.Middle, color, muted, outline)
        drawPart(palm, false, color, muted, outline)
    }
}

private fun roundRect(rect: Rect, radius: Float) = Path().apply {
    addRoundRect(RoundRect(rect, CornerRadius(radius)))
}

/** The part of [body] inside [area]. */
private fun part(body: Path, area: Rect): Path =
    Path().apply { op(body, Path().apply { addRect(area) }, PathOperation.Intersect) }

private fun Path.without(other: Path): Path =
    Path().apply { op(this@without, other, PathOperation.Difference) }

private fun DrawScope.drawPart(
    path: Path,
    active: Boolean,
    color: Color,
    muted: Color,
    outline: Stroke
) {
    if (active) {
        drawPath(path, color)
        drawPath(path, color, style = outline)
    } else {
        drawPath(path, muted, style = outline)
    }
}
