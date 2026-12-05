package lt.stillhome.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockGuardTest {
    private val seen = 1_000_000_000L

    @Test fun autoOnTakesWallForward() = assertEquals(seen + 9_999_999, Clock.rebootBase(seen + 9_999_999, seen, 5_000, true))
    @Test fun autoOnNeverBelowSeen() = assertEquals(seen, Clock.rebootBase(seen - 50_000, seen, 5_000, true))
    @Test fun autoOffCapsForwardJumpAtUptime() = assertEquals(seen + 5_000, Clock.rebootBase(seen + 9_999_999, seen, 5_000, false))
    @Test fun autoOffSmallForwardKept() = assertEquals(seen + 3_000, Clock.rebootBase(seen + 3_000, seen, 5_000, false))
    @Test fun autoOffNeverBelowSeen() = assertEquals(seen, Clock.rebootBase(seen - 50_000, seen, 5_000, false))
    @Test fun autoOffNegativeUptimeTreatedAsZero() = assertEquals(seen, Clock.rebootBase(seen + 9_999, seen, -1, false))
    @Test fun firstRunUsesWall() {
        assertEquals(42L, Clock.rebootBase(42L, 0L, 5_000, false))
        assertEquals(42L, Clock.rebootBase(42L, 0L, 5_000, true))
    }
}
