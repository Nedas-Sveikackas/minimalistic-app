package lt.stillhome.core

import lt.stillhome.data.Store

/**
 * Social media timer: its own switch, separate from the app blocker. When on, opening any Social app
 * first asks how many minutes; when they run out the app is closed and the next open asks again.
 */
object SocialTimer {
    private const val ON = "socialTimer"
    fun on() = Store.bool(ON, false)
    fun setOn(on: Boolean) = Store.set(ON, if (on) "1" else "0")

    fun applies(pkg: String) = on() && Cats.of(pkg) == Cats.SOCIAL
    fun endsAt(pkg: String) = Store.long("st.$pkg", 0)
    fun running(pkg: String, now: Long = Clock.now()) = endsAt(pkg) > now
    fun start(pkg: String, minutes: Int, now: Long = Clock.now()) = Store.set("st.$pkg", (now + minutes * 60_000L).toString())

    fun clear(pkg: String) = Store.set("st.$pkg", "0")

    /** Minutes to pick from. */
    val options = (1..60).toList()
}
