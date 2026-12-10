package de.mrxmrq.remotecontrol.feature.touchpad

import de.mrxmrq.remotecontrol.core.network.input.ButtonAction
import de.mrxmrq.remotecontrol.core.network.input.PointerButton
import de.mrxmrq.remotecontrol.core.network.input.PointerInput
import kotlin.math.hypot

/** Limits that tell a tap from a movement. Distances in dp, times in ms. */
data class GestureConfig(
    val tapTimeoutMs: Long = 200,
    val tapSlopDp: Float = 8f,
    val dragWindowMs: Long = 300,
    val dragSlopDp: Float = 3f,
    val scrollSlopDp: Float = 6f
)

/**
 * Turns raw touches into pointer input, like a laptop touchpad:
 *
 * - One finger moves the pointer.
 * - Tap: left click. Two finger tap: right click. Three finger tap: middle click.
 * - Tap, then touch again and move: drag with the left button held.
 * - Two finger move: scroll.
 *
 * Feed every pointer event as [down], [move] and [up] calls, then [endFrame]. Positions are in
 * dp. Motion of one event goes out as one packet. Not thread safe: UI thread only.
 */
class TouchpadGestures(
    private val pointer: PointerInput,
    private val config: GestureConfig = GestureConfig()
) {
    private class Finger(var x: Float, var y: Float) {
        val startX = x
        val startY = y
        var dx = 0f
        var dy = 0f

        fun distanceFromStart() = hypot(x - startX, y - startY)
    }

    private enum class Mode { Pointer, DragArmed, Dragging, Multi }

    private val fingers = HashMap<Long, Finger>(4)
    private var mode = Mode.Pointer
    private var startMs = 0L
    private var primaryId = 0L
    private var dragged = false
    private var maxFingers = 0
    private var movedBeyondTap = false
    private var lastTapMs = NO_TAP

    // Motion of the current frame, and motion held back until a drag or scroll starts.
    private var moveX = 0f
    private var moveY = 0f
    private var scrollX = 0f
    private var scrollY = 0f
    private var heldX = 0f
    private var heldY = 0f
    private var scrolling = false

    fun down(id: Long, x: Float, y: Float, timeMs: Long) {
        if (fingers.isEmpty()) {
            startMs = timeMs
            maxFingers = 0
            movedBeyondTap = false
            dragged = false
            scrolling = false
            primaryId = id
            heldX = 0f
            heldY = 0f
            val armed = lastTapMs != NO_TAP && timeMs - lastTapMs <= config.dragWindowMs
            mode = if (armed) Mode.DragArmed else Mode.Pointer
        }
        fingers[id] = Finger(x, y)
        maxFingers = maxOf(maxFingers, fingers.size)
        if (fingers.size > 1 && mode != Mode.Dragging) {
            mode = Mode.Multi
            heldX = 0f
            heldY = 0f
        }
    }

    fun move(id: Long, x: Float, y: Float) {
        val finger = fingers[id] ?: return
        finger.dx += x - finger.x
        finger.dy += y - finger.y
        finger.x = x
        finger.y = y
        if (finger.distanceFromStart() > config.tapSlopDp) movedBeyondTap = true
    }

    fun up(id: Long, timeMs: Long) {
        if (id !in fingers) return
        collect()
        flush(timeMs)
        fingers.remove(id)
        if (mode == Mode.Dragging && id == primaryId) {
            pointer.button(PointerButton.Left, ButtonAction.Up)
            // Other fingers still down do nothing until all are lifted.
            mode = Mode.Multi
        }
        if (fingers.isEmpty()) endSequence(timeMs)
    }

    /** Sends the motion of this pointer event. */
    fun endFrame(timeMs: Long) {
        collect()
        flush(timeMs)
    }

    /** Touches were taken away, e.g. by the system. Releases a held button, sends no click. */
    fun cancel() {
        if (mode == Mode.Dragging) pointer.button(PointerButton.Left, ButtonAction.Up)
        fingers.clear()
        mode = Mode.Pointer
        moveX = 0f
        moveY = 0f
        scrollX = 0f
        scrollY = 0f
        lastTapMs = NO_TAP
    }

    /** Moves finger deltas into pointer or scroll motion, depending on the mode. */
    private fun collect() {
        when (mode) {
            // Only the first finger moves the pointer. Pointer mode has one finger; while
            // dragging, more fingers are ignored.
            Mode.Pointer, Mode.Dragging -> fingers[primaryId]?.let {
                moveX += it.dx
                moveY += it.dy
            }

            Mode.DragArmed -> fingers[primaryId]?.let {
                heldX += it.dx
                heldY += it.dy
                if (hypot(heldX, heldY) > config.dragSlopDp) {
                    mode = Mode.Dragging
                    dragged = true
                    pointer.button(PointerButton.Left, ButtonAction.Down)
                    moveX += heldX
                    moveY += heldY
                }
            }

            Mode.Multi -> if (fingers.size == 2) {
                var sumX = 0f
                var sumY = 0f
                fingers.values.forEach {
                    sumX += it.dx
                    sumY += it.dy
                }
                if (scrolling) {
                    scrollX += sumX / 2
                    scrollY += sumY / 2
                } else {
                    heldX += sumX / 2
                    heldY += sumY / 2
                    if (hypot(heldX, heldY) > config.scrollSlopDp) {
                        scrolling = true
                        scrollX += heldX
                        scrollY += heldY
                    }
                }
            }
        }
        fingers.values.forEach {
            it.dx = 0f
            it.dy = 0f
        }
    }

    private fun flush(timeMs: Long) {
        if (moveX == 0f && moveY == 0f && scrollX == 0f && scrollY == 0f) return
        pointer.motion(moveX, moveY, scrollX, scrollY, timeMs * 1000)
        moveX = 0f
        moveY = 0f
        scrollX = 0f
        scrollY = 0f
    }

    private fun endSequence(timeMs: Long) {
        val tap = timeMs - startMs <= config.tapTimeoutMs &&
            !movedBeyondTap &&
            !scrolling &&
            !dragged
        val wasArmed = mode == Mode.DragArmed
        lastTapMs = NO_TAP
        if (tap) {
            val button = when (maxFingers) {
                1 -> PointerButton.Left
                2 -> PointerButton.Right
                3 -> PointerButton.Middle
                else -> null
            }
            if (button != null) {
                pointer.button(button, ButtonAction.Click)
                // A tap after a tap is a double click and does not arm another drag.
                if (button == PointerButton.Left && !wasArmed) lastTapMs = timeMs
            }
        }
        mode = Mode.Pointer
    }

    private companion object {
        const val NO_TAP = -1L
    }
}
