package lt.stillhome.core

import lt.stillhome.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** TikTok: 10 min at most, then 1 hour locked, however the session ends. */
class TikTokHourTest {
    private val tt = "com.zhiliaoapp.musically"
    private val ig = "com.instagram.android"
    private val min = 60_000L
    private val hour = 60 * min
    private val t0 = 1_000_000_000L

    @Before fun reset() {
        Store.setAll(Store.map.value.keys.filter { it.startsWith("st") }.associateWith { null })
    }

    private fun run(pkg: String, end: Long) = Store.set("st.$pkg", "$end")

    @Test fun ownTimeRunningOutLocksAnHour() {
        run(tt, t0 + 10 * min)
        SocialTimer.expire(tt, t0 + 10 * min + 500)
        assertEquals(t0 + 10 * min + hour, SocialTimer.cooldown(tt, t0 + 11 * min))
    }

    @Test fun otherAppsGetOnlyTenMinutes() {
        run(tt, t0 + 10 * min)
        SocialTimer.expire(tt, t0 + 10 * min)
        assertEquals(t0 + 20 * min, SocialTimer.cooldown(ig, t0 + 11 * min))
        assertNull(SocialTimer.cooldown(ig, t0 + 20 * min))
    }

    @Test fun cutShortByAnotherAppStillLocksAnHour() {
        // TikTok picked 10 min, Instagram's reels time runs out after 4: TikTok is closed too
        run(tt, t0 + 10 * min); run(ig, t0 + 4 * min)
        SocialTimer.expire(ig, t0 + 4 * min)
        assertFalse(SocialTimer.running(tt, t0 + 5 * min))
        val until = SocialTimer.cooldown(tt, t0 + 15 * min)
        assertTrue("TikTok must stay locked about an hour, got $until", until != null && until >= t0 + 4 * min + hour)
    }

    @Test fun bookedHourWaitsWhileTikTokRuns() {
        Store.set("stCooldown.tiktok", "${t0 + 10 * min + hour}")   // what start() books
        run(tt, t0 + 10 * min)
        assertNull(SocialTimer.cooldown(tt, t0 + 5 * min))           // its own time still runs: no lock
        SocialTimer.clear(tt)
        assertEquals(t0 + 10 * min + hour, SocialTimer.cooldown(tt, t0 + 5 * min))   // ended by anything: the hour holds
    }

    @Test fun hourNeverShrinks() {
        assertEquals(t0 + 2 * hour, SocialTimer.ttCooldownAfter(t0, t0 + 2 * hour))
        assertEquals(t0 + hour, SocialTimer.ttCooldownAfter(t0, 0))
    }

    @Test fun expireTwiceKeepsTheHour() {
        run(tt, t0 + 10 * min)
        SocialTimer.expire(tt, t0 + 10 * min)
        SocialTimer.expire(tt, t0 + 30 * min)   // no timer left: must not move or drop it
        assertEquals(t0 + 10 * min + hour, SocialTimer.cooldown(tt, t0 + 31 * min))
    }

    @Test fun overAfterTheHour() {
        run(tt, t0 + 10 * min)
        SocialTimer.expire(tt, t0 + 10 * min)
        assertNull(SocialTimer.cooldown(tt, t0 + 10 * min + hour))
    }

    @Test fun cooldownScreensHideTimeLeft() {
        assertTrue(SocialTimer.hidesTimeLeft(SocialTimer.why(tt)))
        assertTrue(SocialTimer.hidesTimeLeft(SocialTimer.why(ig)))
        assertFalse(SocialTimer.hidesTimeLeft("Discord: 10 min break"))
        assertFalse(SocialTimer.hidesTimeLeft("Social media opens at 8:00"))
        assertFalse(SocialTimer.hidesTimeLeft(""))
    }
}
