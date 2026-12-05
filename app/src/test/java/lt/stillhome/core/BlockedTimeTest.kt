package lt.stillhome.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** Blocked.blockedUntil across DST, and BlockHours "looser" for a running period. Europe/Vilnius. */
class BlockedTimeTest {
    private val vln = ZoneId.of("Europe/Vilnius")
    private var old: TimeZone? = null
    @Before fun tz() { old = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone(vln)) }
    @After fun back() { TimeZone.setDefault(old) }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, vln).toInstant().toEpochMilli()
    private val sunNight = Window(setOf(7), 60, 300)   // Sun 01:00-05:00

    // ---- DST ----
    @Test fun springForwardEndsAtLocalFive() {
        val now = at(2026, 3, 29, 2)                       // +02:00, clocks jump 03:00 -> 04:00
        val end = Blocked.blockedUntil(listOf(sunNight), now)
        assertEquals(at(2026, 3, 29, 5), end)
        assertEquals(2 * 3600_000L, end!! - now)           // only 2 real hours
    }
    @Test fun fallBackEndsAtLocalFive() {
        val now = at(2026, 10, 25, 2)                      // +03:00, clocks fall 04:00 -> 03:00
        val end = Blocked.blockedUntil(listOf(sunNight), now)
        assertEquals(at(2026, 10, 25, 5), end)
        assertEquals(4 * 3600_000L, end!! - now)           // 4 real hours
    }
    @Test fun normalDayEndsAtLocalFive() =
        assertEquals(at(2026, 12, 6, 5), Blocked.blockedUntil(listOf(sunNight), at(2026, 12, 6, 1, 30)))
    @Test fun outsideWindowIsNull() {
        assertNull(Blocked.blockedUntil(listOf(sunNight), at(2026, 3, 29, 5)))     // end minute is free
        assertNull(Blocked.blockedUntil(listOf(sunNight), at(2026, 3, 28, 2)))     // Saturday
        assertNull(Blocked.blockedUntil(emptyList(), at(2026, 3, 29, 2)))
    }
    @Test fun crossMidnightSpansDstNight() {
        val w = Window((1..7).toSet(), 22 * 60, 8 * 60)
        assertEquals(at(2026, 3, 29, 8), Blocked.blockedUntil(listOf(w), at(2026, 3, 28, 23)))
        assertEquals(at(2026, 10, 25, 8), Blocked.blockedUntil(listOf(w), at(2026, 10, 24, 23)))
    }

    // ---- overlap hour (25 Oct 2026, 03:00-03:59 happens twice) and gap hour (29 Mar 2026, 03:00-03:59 skipped) ----
    private fun atLater(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, vln).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
    private val toQuarterTo4 = Window(setOf(7), 60, 225)   // Sun 01:00-03:45

    @Test fun overlapSecondPassEndsInFuture() {
        val now = atLater(2026, 10, 25, 3, 30)             // second 03:30 (+02:00): used to return 45 min in the past
        val end = Blocked.blockedUntil(listOf(toQuarterTo4), now)!!
        assertEquals(atLater(2026, 10, 25, 3, 45), end)
        assertEquals(15 * 60_000L, end - now)
    }
    @Test fun overlapFirstPassEndsAtFirstQuarterTo4() {
        val now = at(2026, 10, 25, 3, 30)                  // first 03:30 (+03:00)
        assertEquals(15 * 60_000L, Blocked.blockedUntil(listOf(toQuarterTo4), now)!! - now)
    }
    @Test fun overlapCrossMidnightEndsAtEight() =
        assertEquals(at(2026, 10, 25, 8), Blocked.blockedUntil(listOf(Window((1..7).toSet(), 22 * 60, 8 * 60)), atLater(2026, 10, 25, 3, 30)))
    @Test fun gapEndEndsAtTheJump() {
        val now = at(2026, 3, 29, 2, 30)                   // window Sun 02:00-03:30, 03:30 never exists
        val end = Blocked.blockedUntil(listOf(Window(setOf(7), 120, 210)), now)!!
        assertEquals(at(2026, 3, 29, 4), end)              // 04:00 local = the moment 03:00 jumps
        assertEquals(30 * 60_000L, end - now)
    }
    @Test fun gapStartEndsAtTheJump() =
        assertEquals(at(2026, 3, 29, 4), Blocked.blockedUntil(listOf(Window(setOf(7), 120, 180)), at(2026, 3, 29, 2, 30)))
    @Test fun normalNightCrossMidnight() =
        assertEquals(at(2026, 12, 6, 8), Blocked.blockedUntil(listOf(Window((1..7).toSet(), 22 * 60, 8 * 60)), at(2026, 12, 5, 23, 15)))

    // ---- looser than the running block ----
    private val night = Window((1..7).toSet(), 22 * 60, 8 * 60)
    private val now = at(2026, 12, 5, 23)                  // Saturday 23:00, inside 22:00-08:00
    private val cur get() = Blocked.blockedUntil(listOf(night), now)!!
    private fun looser(hours: String?, off: String? = null) = BlockHours.looserThan(cur, hours, off, now)

    @Test fun sameIsNotLooser() = assertFalse(looser(night.encode()))
    @Test fun deleteIsLooser() { assertTrue(looser(null)); assertTrue(looser("")) }
    @Test fun switchOffIsLooser() = assertTrue(looser(night.encode(), night.encode()))
    @Test fun switchOffOtherIsNot() = assertFalse(looser(night.encode(), Window(setOf(1), 60, 120).encode()))
    @Test fun shorterEndIsLooser() = assertTrue(looser(Window((1..7).toSet(), 22 * 60, 7 * 60).encode()))
    @Test fun longerEndIsNot() = assertFalse(looser(Window((1..7).toSet(), 22 * 60, 9 * 60).encode()))
    @Test fun laterStartIsLooser() = assertTrue(looser(Window((1..7).toSet(), 23 * 60 + 30, 8 * 60).encode()))
    @Test fun earlierStartIsNot() = assertFalse(looser(Window((1..7).toSet(), 21 * 60, 8 * 60).encode()))
    @Test fun addingAPeriodIsNot() = assertFalse(looser(night.encode() + "\n\n" + Window(setOf(3), 600, 700).encode()))
    @Test fun garbageLinesCountAsNoPeriods() = assertTrue(looser("abc\nx|y"))
}
