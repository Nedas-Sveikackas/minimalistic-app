package lt.stillhome.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SocialTimerMathTest {
    private val cd = SocialTimer.COOLDOWN_MS

    @Test fun cooldownIsTenMinutes() = assertEquals(10 * 60_000L, cd)
    @Test fun startsFromTimerEndNotNow() = assertEquals(1_000L + cd, SocialTimer.cooldownAfter(1_000L, 0L, 50_000L))
    @Test fun unknownEndUsesNow() = assertEquals(50_000L + cd, SocialTimer.cooldownAfter(0L, 0L, 50_000L))
    @Test fun negativeEndUsesNow() = assertEquals(50_000L + cd, SocialTimer.cooldownAfter(-5L, 0L, 50_000L))
    @Test fun earlierExpiryNeverShortens() = assertEquals(900_000L, SocialTimer.cooldownAfter(1_000L, 900_000L, 2_000L))
    @Test fun laterExpiryExtends() = assertEquals(800_000L + cd, SocialTimer.cooldownAfter(800_000L, 900_000L, 800_000L))
    @Test fun equalKeepsSame() = assertEquals(1_000L + cd, SocialTimer.cooldownAfter(1_000L, 1_000L + cd, 1_000L))

    // mornings: weekdays shut till 8:00, weekends till 12:00
    private val t0 = 1_800_000_000_000L - 1_800_000_000_000L % 60_000L
    @Test fun weekdayEarlyIsShut() = assertEquals(t0 + 60 * 60_000L, SocialTimer.morningUntil(1, 7 * 60, t0))
    @Test fun weekdayAtEightIsOpen() = assertEquals(null, SocialTimer.morningUntil(5, 8 * 60, t0))
    @Test fun saturdayTenIsShut() = assertEquals(t0 + 120 * 60_000L, SocialTimer.morningUntil(6, 10 * 60, t0))
    @Test fun sundayNoonIsOpen() = assertEquals(null, SocialTimer.morningUntil(7, 12 * 60, t0))
    @Test fun midnightCounts() = assertEquals(t0 + 8 * 60 * 60_000L, SocialTimer.morningUntil(3, 0, t0))
    @Test fun secondsInsideTheMinuteDontStretchIt() = assertEquals(t0 + 60_000L, SocialTimer.morningUntil(2, 8 * 60 - 1, t0 + 30_000L))
    @Test fun tiktokHourIsLong() = assertEquals(60 * 60_000L, SocialTimer.TIKTOK_COOLDOWN_MS)
    @Test fun tiktokMaxTen() = assertEquals(10, SocialTimer.TIKTOK_MAX_MIN)
}
