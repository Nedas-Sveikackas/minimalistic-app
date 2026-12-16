package lt.stillhome.core

import android.os.SystemClock
import lt.stillhome.data.Store
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Tamper-resistant clock. If the system time jumps backwards (to get a fresh budget or end a
 * cooldown), keep counting from the latest time we have seen, using the monotonic clock.
 */
object Clock {
    private var baseWall = 0L      // wall time at last rebase
    private var baseElapsed = 0L   // elapsedRealtime at last rebase
    private var lastPersist = 0L

    @Synchronized fun now(): Long {
        val wall = System.currentTimeMillis()
        val el = SystemClock.elapsedRealtime()
        if (baseWall == 0L) {
            // First call in this process. Same boot (saved uptime not ahead of now): carry on from the saved
            // point, so killing the app doesn't accept a changed clock. After a reboot: never below the saved time.
            val seen = Store.long("clock.lastSeen", 0L); val seenEl = Store.long("clock.lastEl", -1L)
            if (seen > 0 && seenEl in 0..el) { baseWall = seen; baseElapsed = seenEl }
            else { baseWall = rebootBase(wall, seen, el, autoTime()); baseElapsed = el }
        }
        val expected = baseWall + (el - baseElapsed)
        // >1 min backwards = tampering. >1 min forward with automatic time off = tampering too (skipping a cooldown).
        val t = if (wall < expected - 60_000 || (wall > expected + 60_000 && !autoTime())) expected else wall
        baseWall = t; baseElapsed = el
        if (t - lastPersist > 60_000) { lastPersist = t; Store.setAll(mapOf("clock.lastSeen" to "$t", "clock.lastEl" to "$el")) }
        return t
    }

    /**
     * Start point after a reboot (or first run). Never below [seen]. With automatic time off, a jump
     * forward is only taken as far as uptime explains (owner, 2026-12-05: keeps Downtime from being
     * skipped while the phone was off); the clock may run behind until automatic time is back on.
     */
    fun rebootBase(wall: Long, seen: Long, el: Long, auto: Boolean): Long =
        if (auto || seen <= 0) maxOf(wall, seen) else maxOf(seen, minOf(wall, seen + el.coerceAtLeast(0)))

    /** Our clock runs behind the phone's (auto time off, guarded after a reboot): auto time must stay reachable. */
    fun behind(): Boolean = !autoTime() && System.currentTimeMillis() - now() > 60_000

    private fun autoTime() = try {
        android.provider.Settings.Global.getInt(lt.stillhome.App.app.contentResolver, android.provider.Settings.Global.AUTO_TIME, 1) == 1
    } catch (_: Exception) { true }

    private val zone get() = ZoneId.systemDefault()
    fun dateTime(t: Long = now()): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(t), zone)
    fun date(t: Long = now()): LocalDate = dateTime(t).toLocalDate()
    fun day(t: Long = now()): String = date(t).toString()          // "2026-10-30"
    fun startOfDay(d: LocalDate = date()): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun minuteOfDay(t: Long = now()): Int = dateTime(t).let { it.hour * 60 + it.minute }
    fun dayOfWeek(t: Long = now()): DayOfWeek = dateTime(t).dayOfWeek
    fun daysAgo(n: Long): String = date().minusDays(n).toString()
}

fun fmtDur(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 60) (if (m % 60 == 0L) "${m / 60}h" else "${m / 60}h ${m % 60}m") else "${m}m"
}

fun fmtMmSs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

fun fmtHm(minOfDay: Int) = "%02d:%02d".format(minOfDay / 60 % 24, minOfDay % 60)
