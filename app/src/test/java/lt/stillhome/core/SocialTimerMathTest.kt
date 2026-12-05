package lt.stillhome.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SocialTimerMathTest {
    private val cd = SocialTimer.COOLDOWN_MS

    @Test fun cooldownIsThreeMinutes() = assertEquals(3 * 60_000L, cd)
    @Test fun startsFromTimerEndNotNow() = assertEquals(1_000L + cd, SocialTimer.cooldownAfter(1_000L, 0L, 50_000L))
    @Test fun unknownEndUsesNow() = assertEquals(50_000L + cd, SocialTimer.cooldownAfter(0L, 0L, 50_000L))
    @Test fun negativeEndUsesNow() = assertEquals(50_000L + cd, SocialTimer.cooldownAfter(-5L, 0L, 50_000L))
    @Test fun earlierExpiryNeverShortens() = assertEquals(900_000L, SocialTimer.cooldownAfter(1_000L, 900_000L, 2_000L))
    @Test fun laterExpiryExtends() = assertEquals(800_000L + cd, SocialTimer.cooldownAfter(800_000L, 900_000L, 800_000L))
    @Test fun equalKeepsSame() = assertEquals(1_000L + cd, SocialTimer.cooldownAfter(1_000L, 1_000L + cd, 1_000L))
}
