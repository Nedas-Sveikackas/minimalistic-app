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

    fun applies(pkg: String) = on() && Cats.of(pkg) == Cats.SOCIAL
    fun endsAt(pkg: String) = Store.long("$PREFIX$pkg", 0)
    fun running(pkg: String, now: Long = Clock.now()) = endsAt(pkg) > now
    /** No new timer during the cooldown (a picker left open can't sneak one in). */
    fun start(pkg: String, minutes: Int, now: Long = Clock.now()) {
        if (cooldown(now) == null) Store.set("$PREFIX$pkg", (now + minutes * 60_000L).toString())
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
        Store.setAll(others.associateWith { "0" } + mapOf("$PREFIX$pkg" to "0",
            COOLDOWN to cooldownAfter(endsAt(pkg), cooldownUntil(), now).toString()))
    }

    /** Pure: cooldown end after a timer ending at [endsAt] (0 = unknown, use [now]); never shortens [existing]. */
    fun cooldownAfter(endsAt: Long, existing: Long, now: Long): Long =
        maxOf(existing, (endsAt.takeIf { it > 0 } ?: now) + COOLDOWN_MS)

    fun cooldownUntil() = Store.long(COOLDOWN, 0)
    /** End of the 10 min Social cooldown, or null when there is none right now. */
    fun cooldown(now: Long = Clock.now()): Long? = cooldownUntil().takeIf { it > now }

    /** Minutes to pick from. */
    val options = (1..60).toList()
}
