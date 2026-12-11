package de.mrxmrq.remotecontrol.feature.touchpad

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel

/**
 * Glowing trail behind the fingers on the touchpad. Only draws and animates while a trail is
 * visible; idle it costs nothing. Positions in px, times from [SystemClock.uptimeMillis].
 */
class TouchTrail {
    private class Point(val id: Long, val x: Float, val y: Float, val timeMs: Long)

    private val points = ArrayDeque<Point>(MAX_POINTS)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Changes every animation frame; reading it in the draw phase redraws without recomposing. */
    internal var frame by mutableLongStateOf(0L)
        private set

    fun add(id: Long, x: Float, y: Float, timeMs: Long) {
        if (points.size == MAX_POINTS) points.removeFirst()
        points.addLast(Point(id, x, y, timeMs))
        wake.trySend(Unit)
    }

    internal suspend fun animate() {
        while (true) {
            if (points.isEmpty()) wake.receive()
            withFrameMillis { frameMs ->
                val now = SystemClock.uptimeMillis()
                while (points.isNotEmpty() && now - points.first().timeMs > LIFE_MS) {
                    points.removeFirst()
                }
                frame = frameMs
            }
        }
    }

    /**
     * Draws each finger's points as one smooth curve (quadratic segments through the midpoints),
     * thinning and fading into [background] towards the tail, with a soft glow underneath.
     * Colors are opaque mixes instead of transparency, so overlapping segment ends stay invisible.
     */
    internal fun draw(scope: DrawScope, color: Color, background: Color) {
        // Reading frame subscribes the draw phase to new frames.
        if (frame == 0L || points.size < 2) return
        val now = SystemClock.uptimeMillis()
        val width = with(scope) { WIDTH.toPx() }
        // Several fingers' points are interleaved; each finger gets its own curve.
        val fingers = points.groupBy { it.id }.values
        for (finger in fingers) {
            drawCurve(scope, finger, now, width * GLOW_SCALE, color, background, GLOW_STRENGTH)
        }
        for (finger in fingers) {
            drawCurve(scope, finger, now, width, color, background, 1f)
        }
    }

    private fun drawCurve(
        scope: DrawScope,
        finger: List<Point>,
        now: Long,
        width: Float,
        color: Color,
        background: Color,
        strength: Float
    ) {
        val path = Path()
        for (i in 1 until finger.size) {
            val previous = finger[i - 1]
            val current = finger[i]
            val life = (1f - (now - current.timeMs).toFloat() / LIFE_MS).coerceIn(0f, 1f)
            if (life == 0f) continue
            // From the middle of the previous segment, bent through the previous point,
            // to the middle of this segment. The newest segment ends at the finger.
            val before = if (i >= 2) finger[i - 2] else previous
            val last = i == finger.size - 1
            path.reset()
            path.moveTo((before.x + previous.x) / 2, (before.y + previous.y) / 2)
            path.quadraticTo(
                previous.x,
                previous.y,
                if (last) current.x else (previous.x + current.x) / 2,
                if (last) current.y else (previous.y + current.y) / 2
            )
            scope.drawPath(
                path = path,
                color = lerp(background, color, strength * life * life),
                style = Stroke(width = width * (0.3f + 0.7f * life), cap = StrokeCap.Round)
            )
        }
    }

    private companion object {
        const val MAX_POINTS = 96
        const val LIFE_MS = 400L
        const val GLOW_SCALE = 2.6f
        const val GLOW_STRENGTH = 0.22f
        val WIDTH = 7.dp
    }
}

@Composable
fun rememberTouchTrail(): TouchTrail {
    val trail = remember { TouchTrail() }
    LaunchedEffect(trail) { trail.animate() }
    return trail
}

/** Draws [trail] in [color] on top of [background], behind the content of this element. */
fun Modifier.touchTrail(trail: TouchTrail, color: Color, background: Color): Modifier =
    drawBehind { trail.draw(this, color, background) }
