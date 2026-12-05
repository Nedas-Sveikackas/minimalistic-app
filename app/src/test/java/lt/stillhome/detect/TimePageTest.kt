package lt.stillhome.detect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimePageTest {
    private val s = "com.android.settings"

    @Test fun classNamesMatch() {
        for (c in listOf("com.android.settings.DateTimeSettings", "com.android.settings.Settings\$DateTimeSettingsActivity",
            "com.android.settings.ZonePicker", "x.TimeZoneSettings"))
            assertTrue(c, Lockdown.timePageOf(s, c, null))
    }
    @Test fun titlesMatchTrimmedInEnAndLt() {
        for (t in listOf("Date & time", "Date and time", " Data ir laikas ", "Time zone", "Laiko juosta"))
            assertTrue(t, Lockdown.timePageOf(s, null, t))
    }
    @Test fun otherPagesFalse() {
        assertFalse(Lockdown.timePageOf(s, "com.android.settings.SubSettings", "Display"))
        assertFalse(Lockdown.timePageOf(s, null, null))
        assertFalse(Lockdown.timePageOf(s, "", ""))
        assertFalse(Lockdown.timePageOf(s, null, "date & time"))   // case sensitive, as shipped
    }
    @Test fun securityCenterCounts() = assertTrue(Lockdown.timePageOf("com.miui.securitycenter", null, "Time zone"))
    @Test fun nonSettingsPackagesFalse() {
        assertFalse(Lockdown.timePageOf("com.android.deskclock", "com.android.settings.DateTimeSettings", "Date & time"))
        assertFalse(Lockdown.timePageOf("", null, "Time zone"))
    }
}
