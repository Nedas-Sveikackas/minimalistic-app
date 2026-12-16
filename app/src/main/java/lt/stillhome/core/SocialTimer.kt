package lt.stillhome.core

import lt.stillhome.data.Store

/**
 * Social media timer: its own switch, separate from the app blocker. When on, opening any Social app
 * first asks how many minutes; when they run out the app is closed, every Social app is locked for
 * [COOLDOWN_MS] (owner, 2026-12-05), then the next open asks again.
 */
object SocialTimer {
    private const val ON = "socialTimer"
    private const val PREFIX = "st."
    private const val COOLDOWN = "stCooldown"
    const val COOLDOWN_MS = 10 * 60_000L

    fun on() = Store.bool(ON, false)
    fun setOn(on: Boolean) = Store.set(ON, if (on) "1" else "0")

    /** TikTok is always timed, even with the switch off. */
    fun applies(pkg: String) = (on() || isTikTok(pkg)) && Cats.of(pkg) == Cats.SOCIAL

    // ---------- TikTok: 10 min at most, then 1 hour locked ----------
    const val TIKTOK_MAX_MIN = 10
    const val TIKTOK_COOLDOWN_MS = 60 * 60_000L
    private const val TT_COOLDOWN = "stCooldown.tiktok"
    fun isTikTok(pkg: String) = pkg in Strict.tiktok
    /** Minutes to pick from for [pkg]. */
    fun options(pkg: String) = if (isTikTok(pkg)) (1..TIKTOK_MAX_MIN).toList() else options
    /**
     * Cooldown that holds for [pkg]: the shared 10 min one, plus TikTok's own hour. The hour is booked
     * when TikTok starts (see [start]), so it holds however the session ends; it waits while TikTok's time runs.
     */
    fun cooldown(pkg: String, now: Long = Clock.now()): Long? =
        maxOf(cooldownUntil(), if (isTikTok(pkg) && !running(pkg, now)) Store.long(TT_COOLDOWN, 0) else 0L).takeIf { it > now }

    /** Lock titles. Their screens don't show how long is left (owner, 2026-12-16). */
    const val TIKTOK_WHY = "TikTok: 1 hour break"
    const val COOLDOWN_WHY = "Social media cooldown"
    fun why(pkg: String) = if (isTikTok(pkg)) TIKTOK_WHY else COOLDOWN_WHY
    fun hidesTimeLeft(why: String) = why == TIKTOK_WHY || why == COOLDOWN_WHY

    // ---------- mornings: social media shut till 8:00 on weekdays, till 12:00 on weekends ----------
    const val WEEKDAY_OPEN_MIN = 8 * 60
    const val WEEKEND_OPEN_MIN = 12 * 60
    /** Pure: when social media opens again, or null when it's open. [dow] 1 = Monday .. 7 = Sunday. */
    fun morningUntil(dow: Int, minuteOfDay: Int, now: Long): Long? {
        val open = if (dow >= 6) WEEKEND_OPEN_MIN else WEEKDAY_OPEN_MIN
        if (minuteOfDay >= open) return null
        return now - now % 60_000L + (open - minuteOfDay) * 60_000L
    }
    fun morning(pkg: String, now: Long = Clock.now()): Long? =
        if (Cats.of(pkg) != Cats.SOCIAL) null else morningUntil(Clock.dayOfWeek(now).value, Clock.minuteOfDay(now), now)
    fun endsAt(pkg: String) = Store.long("$PREFIX$pkg", 0)
    fun running(pkg: String, now: Long = Clock.now()) = endsAt(pkg) > now
    /** No new timer during the cooldown (a picker left open can't sneak one in). */
    fun start(pkg: String, minutes: Int, now: Long = Clock.now()) {
        if (cooldown(pkg, now) != null || morning(pkg, now) != null) return
        val m = if (isTikTok(pkg)) minutes.coerceIn(1, TIKTOK_MAX_MIN) else minutes
        val end = now + m * 60_000L
        // TikTok: book the hour now, so it holds even if something else ends the session early
        Store.setAll(mapOf("$PREFIX$pkg" to end.toString()) +
            (if (isTikTok(pkg)) mapOf(TT_COOLDOWN to ttCooldownAfter(end, Store.long(TT_COOLDOWN, 0)).toString()) else emptyMap()))
    }

    fun clear(pkg: String) = Store.set("$PREFIX$pkg", "0")

    /** Apps whose picked time is over but not handled yet (closed + cooldown started). */
    fun due(now: Long = Clock.now()): List<String> =
        Store.keys(PREFIX).map { it.removePrefix(PREFIX) }
            .filter { it.contains('.') && endsAt(it) in 1..now }   // package names only (ScreenTime keeps "st.catchUp" here too)

    /** Time ran out for [pkg]: forget its timer and lock every Social app for 10 min from the moment it ran out. */
    fun expire(pkg: String, now: Long = Clock.now()) {
        // every other running timer ends too: the cooldown covers all Social apps
        val others = Store.keys(PREFIX).filter { it.removePrefix(PREFIX).contains('.') && Store.long(it, 0) > 0 }
        // TikTok's hour, also when it is cut short because another app's time ran out
        val tt = (others.map { it.removePrefix(PREFIX) } + pkg).firstOrNull { isTikTok(it) && endsAt(it) > 0 }?.let { t ->
            mapOf(TT_COOLDOWN to ttCooldownAfter(minOf(endsAt(t), now), Store.long(TT_COOLDOWN, 0)).toString()) } ?: emptyMap()
        Store.setAll(others.associateWith { "0" } + tt + mapOf("$PREFIX$pkg" to "0",
            COOLDOWN to cooldownAfter(endsAt(pkg), cooldownUntil(), now).toString()))
    }

    /** Pure: cooldown end after a timer ending at [endsAt] (0 = unknown, use [now]); never shortens [existing]. */
    fun cooldownAfter(endsAt: Long, existing: Long, now: Long): Long =
        maxOf(existing, (endsAt.takeIf { it > 0 } ?: now) + COOLDOWN_MS)

    /** Pure: TikTok's hour after a session ending at [end]; never shortens [existing]. */
    fun ttCooldownAfter(end: Long, existing: Long): Long = maxOf(existing, end + TIKTOK_COOLDOWN_MS)

    fun cooldownUntil() = Store.long(COOLDOWN, 0)
    /** End of the 10 min Social cooldown, or null when there is none right now. */
    fun cooldown(now: Long = Clock.now()): Long? = cooldownUntil().takeIf { it > now }

    /** Minutes to pick from. */
    val options = (1..60).toList()
}
