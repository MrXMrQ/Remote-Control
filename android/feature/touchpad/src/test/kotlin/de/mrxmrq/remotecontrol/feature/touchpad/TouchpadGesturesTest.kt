package de.mrxmrq.remotecontrol.feature.touchpad

import de.mrxmrq.remotecontrol.core.network.input.ButtonAction
import de.mrxmrq.remotecontrol.core.network.input.PointerButton
import de.mrxmrq.remotecontrol.core.network.input.PointerInput
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchpadGesturesTest {
    private val events = mutableListOf<String>()
    private val gestures = TouchpadGestures(
        object : PointerInput {
            override fun motion(
                dx: Float,
                dy: Float,
                scrollX: Float,
                scrollY: Float,
                timeUs: Long
            ) {
                events += if (scrollX != 0f || scrollY != 0f) {
                    "scroll ${scrollX.toInt()} ${scrollY.toInt()}"
                } else {
                    "move ${dx.toInt()} ${dy.toInt()}"
                }
            }

            override fun button(button: PointerButton, action: ButtonAction) {
                events += "${button.wire} ${action.wire}"
            }
        }
    )

    private fun frame(timeMs: Long, block: TouchpadGestures.() -> Unit) {
        gestures.block()
        gestures.endFrame(timeMs)
    }

    @Test
    fun oneFingerMovesThePointer() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(10) { move(1, 10f, 5f) }
        frame(20) { move(1, 30f, 5f) }
        frame(300) { up(1, 300) }
        assertEquals(listOf("move 10 5", "move 20 0"), events)
    }

    @Test
    fun tapClicksLeft() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(80) { up(1, 80) }
        assertEquals(listOf("left click"), events)
    }

    @Test
    fun slowOrMovingTouchDoesNotClick() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(500) { up(1, 500) }
        frame(1000) { down(2, 0f, 0f, 1000) }
        frame(1010) { move(2, 20f, 0f) }
        frame(1050) { up(2, 1050) }
        assertEquals(listOf("move 20 0"), events)
    }

    @Test
    fun twoFingerTapClicksRight() {
        frame(0) {
            down(1, 0f, 0f, 0)
            down(2, 50f, 0f, 0)
        }
        frame(90) {
            up(1, 90)
            up(2, 90)
        }
        assertEquals(listOf("right click"), events)
    }

    @Test
    fun threeFingerTapClicksMiddle() {
        frame(0) {
            down(1, 0f, 0f, 0)
            down(2, 30f, 0f, 0)
            down(3, 60f, 0f, 0)
        }
        frame(100) {
            up(1, 100)
            up(2, 100)
            up(3, 100)
        }
        assertEquals(listOf("middle click"), events)
    }

    @Test
    fun twoFingersScrollAfterSlop() {
        frame(0) {
            down(1, 0f, 0f, 0)
            down(2, 50f, 0f, 0)
        }
        frame(10) {
            move(1, 0f, 4f)
            move(2, 50f, 4f)
        }
        frame(20) {
            move(1, 0f, 10f)
            move(2, 50f, 10f)
        }
        frame(30) {
            move(1, 0f, 30f)
            move(2, 50f, 30f)
        }
        // One finger lifts: the other one must not move the pointer.
        frame(40) { up(1, 40) }
        frame(50) { move(2, 80f, 60f) }
        frame(60) { up(2, 60) }
        assertEquals(listOf("scroll 0 10", "scroll 0 20"), events)
    }

    @Test
    fun tapThenMoveDrags() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(50) { up(1, 50) }
        frame(150) { down(2, 0f, 0f, 150) }
        frame(160) { move(2, 2f, 0f) }
        frame(170) { move(2, 10f, 0f) }
        frame(180) { move(2, 40f, 0f) }
        frame(400) { up(2, 400) }
        assertEquals(
            listOf("left click", "left down", "move 10 0", "move 30 0", "left up"),
            events
        )
    }

    @Test
    fun doubleTapIsDoubleClickWithoutDrag() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(50) { up(1, 50) }
        frame(150) { down(2, 0f, 0f, 150) }
        frame(200) { up(2, 200) }
        // A third tap right after is a plain click again, not a drag.
        frame(260) { down(3, 0f, 0f, 260) }
        frame(270) { move(3, 6f, 0f) }
        frame(300) { up(3, 300) }
        assertEquals(listOf("left click", "left click", "move 6 0", "left click"), events)
    }

    @Test
    fun secondFingerAfterTapScrollsInsteadOfDragging() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(50) { up(1, 50) }
        frame(150) {
            down(2, 0f, 0f, 150)
            down(3, 50f, 0f, 150)
        }
        frame(170) {
            move(2, 0f, 20f)
            move(3, 50f, 20f)
        }
        frame(400) {
            up(2, 400)
            up(3, 400)
        }
        assertEquals(listOf("left click", "scroll 0 20"), events)
    }

    @Test
    fun cancelReleasesDrag() {
        frame(0) { down(1, 0f, 0f, 0) }
        frame(50) { up(1, 50) }
        frame(150) { down(2, 0f, 0f, 150) }
        frame(160) { move(2, 10f, 0f) }
        gestures.cancel()
        assertEquals(listOf("left click", "left down", "move 10 0", "left up"), events)
    }

    @Test
    fun motionIsSentBeforeTheClickOfTheSameEvent() {
        frame(0) { down(1, 0f, 0f, 0) }
        gestures.move(1, 3f, 0f)
        gestures.up(1, 60)
        gestures.endFrame(60)
        assertEquals(listOf("move 3 0", "left click"), events)
    }
}
