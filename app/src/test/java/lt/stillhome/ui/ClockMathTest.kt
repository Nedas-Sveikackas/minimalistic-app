package lt.stillhome.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockMathTest {
    @Test fun outerRingIs12And1To11() {
        assertEquals(12, ClockMath.hourAt(0.0, inner = false))
        assertEquals(3, ClockMath.hourAt(90.0, inner = false))
        assertEquals(11, ClockMath.hourAt(330.0, inner = false))
        assertEquals(12, ClockMath.hourAt(359.0, inner = false))   // wraps back to the top
    }
    @Test fun innerRingIs00And13To23() {
        assertEquals(0, ClockMath.hourAt(0.0, inner = true))
        assertEquals(15, ClockMath.hourAt(90.0, inner = true))
        assertEquals(23, ClockMath.hourAt(330.0, inner = true))
        assertEquals(21, ClockMath.hourAt(275.0, inner = true))     // between slots rounds to nearest
    }
    @Test fun minutesAnyWhenDraggingSnapTo5OnTap() {
        assertEquals(0, ClockMath.minuteAt(0.0, snap5 = false))
        assertEquals(7, ClockMath.minuteAt(42.0, snap5 = false))
        assertEquals(5, ClockMath.minuteAt(42.0, snap5 = true))
        assertEquals(10, ClockMath.minuteAt(48.0, snap5 = true))
        assertEquals(0, ClockMath.minuteAt(358.0, snap5 = true))    // 59.7 min rounds to 0, not 60
        assertEquals(0, ClockMath.minuteAt(352.0, snap5 = true))    // 58.7 -> 59 -> snaps to 0
        assertEquals(59, ClockMath.minuteAt(354.0, snap5 = false))
    }
    @Test fun angleFromTouch() {
        assertEquals(0.0, ClockMath.angleOf(0f, -10f), 0.01)    // straight up
        assertEquals(90.0, ClockMath.angleOf(10f, 0f), 0.01)    // right
        assertEquals(180.0, ClockMath.angleOf(0f, 10f), 0.01)   // down
        assertEquals(270.0, ClockMath.angleOf(-10f, 0f), 0.01)  // left
    }
}
