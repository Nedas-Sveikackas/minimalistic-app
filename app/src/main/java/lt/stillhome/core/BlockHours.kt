package lt.stillhome.core

import android.content.Context
import lt.stillhome.data.Store

/**
 * Blocked hours (owner, 2026-11-07): time periods when the whole phone is locked except the
 * essential apps picked in Settings. Calls, keyboards, system screens and launchers always work.
 * Every change is instant (no 1 h wait) and it holds even with the app blocker switched off,
 * like cooldowns. Keys: "hours" (windows, one per line), "hours.allow" (allowed packages).
 */
object BlockHours {
    const val KEY = "hours"
    const val ALLOW = "hours.allow"

    private val system = setOf("com.android.systemui", "android", "com.android.phone", "com.android.server.telecom",
        "com.android.incallui", "com.google.android.dialer", "com.android.contacts", "com.google.android.contacts",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.emergency",
        "com.android.settings", "com.miui.securitycenter", "com.miui.home",
        // messages + clock / alarms: same as focus mode allows
        "com.android.mms", "com.google.android.apps.messaging", "com.android.deskclock", "com.google.android.deskclock")

    fun windows(): List<Window> = Store.list(KEY).mapNotNull { Window.decode(it) }
    fun add(w: Window) { if (w.days.isNotEmpty() && w.start != w.end && w !in windows()) save(windows() + w) }
    fun remove(w: Window) { save(windows() - w); setOn(w, true) }

    /** Periods switched off (alarm style): kept in the list, never block. */
    const val OFF = "hours.off"
    fun isOn(w: Window) = w.encode() !in Store.list(OFF)
    fun setOn(w: Window, on: Boolean) { dropWaiting(); val l = Store.list(OFF) - w.encode(); Store.setList(OFF, if (on) l else l + w.encode()) }
    /** Edit in place (keeps its spot in the list). Same as another period = just drop the old one. */
    fun replace(old: Window, new: Window) {
        if (new.days.isEmpty() || new.start == new.end) return
        val ws = windows()
        val wasOn = if (new != old && new in ws) isOn(new) else isOn(old)   // merging into an existing one keeps its on/off
        save(if (new in ws) ws - old + (if (old == new) listOf(new) else emptyList()) else ws.map { if (it == old) new else it })
        setOn(old, true); setOn(new, wasOn)
    }
    private fun save(ws: List<Window>) { dropWaiting(); Store.set(KEY, enc(ws)) }
    /** A waiting change holds a whole old list; a direct edit after it would be wiped when it applies. */
    private fun dropWaiting() = lt.stillhome.App.db.dao().pending().filter { it.key == KEY || it.key == OFF }
        .forEach { lt.stillhome.service.Pending.drop(lt.stillhome.App.app, it.id) }
    fun enc(ws: List<Window>) = ws.joinToString("\n") { it.encode() }.ifEmpty { null }

    /** Would setting [key] ("hours" / "hours.off") to [v] end or shorten the block running now? */
    fun looser(key: String, v: String?, now: Long = Clock.now()): Boolean {
        val cur = until(now) ?: return false
        return looserThan(cur, if (key == KEY) v else Store.get(KEY), if (key == OFF) v else Store.get(OFF), now)
    }

    /** Pure: do periods [hours] minus switched-off [off] end the block running until [cur] earlier (or not at all)? */
    fun looserThan(cur: Long, hours: String?, off: String?, now: Long): Boolean {
        fun l(s: String?) = s?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        val offs = l(off)
        val ws = l(hours).mapNotNull { Window.decode(it) }.filter { it.encode() !in offs }
        val nu = if (ws.isEmpty()) null else Blocked.blockedUntil(ws, now)
        return nu == null || nu < cur
    }
    const val WAIT = 15 * 60_000L   // loosening a running block waits 15 min

    fun allowed(): List<String> = Store.list(ALLOW)
    fun toggle(pkg: String) = Store.setList(ALLOW, if (pkg in allowed()) allowed() - pkg else allowed() + pkg)

    /** If a blocked period is running now: when it ends. */
    /** Not blocked now: ms until the next switched-on period starts (null = none on). */
    fun startsIn(now: Long = Clock.now()): Long? {
        val ws = windows().filter { isOn(it) }.takeIf { it.isNotEmpty() } ?: return null
        val bits = Blocked.coverage(ws)
        val mow = (Clock.dayOfWeek(now).value - 1) * 1440 + Clock.minuteOfDay(now)
        for (i in 1..7 * 1440) if (bits[(mow + i) % (7 * 1440)]) return i * 60_000L - ((now / 1000) % 60) * 1000
        return null
    }

    fun until(now: Long = Clock.now()): Long? {
        // called on every watcher event and every second: reuse the answer until the settings or the minute change
        val snap = Store.map.value; val min = now / 60_000L
        cache?.let { (s, m, v) -> if (s === snap && m == min) return v }
        val v = windows().filter { isOn(it) }.takeIf { it.isNotEmpty() }?.let { Blocked.blockedUntil(it, now) }
        cache = Triple(snap, min, v)
        return v
    }
    @Volatile private var cache: Triple<Map<String, String>, Long, Long?>? = null

    fun exempt(ctx: Context, pkg: String) = pkg == ctx.packageName || pkg in system || pkg in allowed() ||
        pkg.contains("inputmethod") || pkg.contains("dialer") || pkg.contains("launcher")

    /** (why, until) if [pkg] is blocked by blocked hours right now. */
    fun blockedNow(ctx: Context, pkg: String, now: Long = Clock.now()): Pair<String, Long>? {
        if (exempt(ctx, pkg)) return null
        return until(now)?.let { "Blocked hours" to it }
    }
}
