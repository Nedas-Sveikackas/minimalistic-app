package lt.stillhome.core

import android.content.Context
import android.provider.Settings
import android.util.Log
import lt.stillhome.data.Store

/**
 * Hard rules. No setting turns them off and they hold with the app blocker switched off too, like cooldowns:
 *  - Every browser except Chrome is always locked (TikTok's app is timed: see SocialTimer; its website stays locked).
 *  - Content filter: sites, searches and chat words from assets/filter.txt.
 *  - Chrome incognito is closed (see [lt.stillhome.notif.NotifService] and the accessibility service).
 *  - Discord: 5 min at a time, then 10 min locked. A call is never cut.
 *  - Filter DNS: the phone's Private DNS stays on a filtering DNS, put back when it changes.
 */
object Strict {
    // ---------- always locked apps ----------
    val tiktok = setOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.aweme")
    /** Browsers we know by name, on top of whatever [Cats.browsers] finds (Mi Browser may not answer http links). */
    private val knownBrowsers = setOf(
        "com.mi.globalbrowser", "com.mi.globalbrowser.mini", "com.android.browser", "org.mozilla.firefox", "org.mozilla.firefox_beta",
        "org.mozilla.focus", "com.opera.browser", "com.opera.mini.native", "com.opera.gx", "com.brave.browser",
        "com.microsoft.emmx", "com.sec.android.app.sbrowser", "com.duckduckgo.mobile.android", "com.kiwibrowser.browser",
        "com.vivaldi.browser", "com.UCMobile.intl", "com.yandex.browser", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
    )

    /** Why [pkg] is always locked, or null. */
    fun blockedApp(ctx: Context, pkg: String): String? = when {
        pkg in knownBrowsers || (pkg != Cats.CHROME && pkg != ctx.packageName && Cats.isBrowser(ctx, pkg)) -> "Only Chrome is allowed as a browser"
        else -> null
    }

    // ---------- content filter ----------
    /** The word lists live in assets/filter.txt, kept off GitHub. No file = the filter finds nothing (DNS still filters). */
    class Lists(val words: Set<String>, val soft: Set<String>, val hosts: List<String>, val strong: Set<String>, val search: Set<String>,
                val with: Set<String> = emptySet(), val dns: String? = null)
    @Volatile private var lists: Lists? = null

    /** Reads the filter file: "[section]" lines, then words split by spaces. "#" starts a comment. */
    fun parse(text: String): Lists {
        val m = HashMap<String, MutableList<String>>()
        var cur = ""
        text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
            if (line.startsWith("[") && line.endsWith("]")) cur = line.trim('[', ']')
            else m.getOrPut(cur) { ArrayList() } += line.split(Regex("\\s+")).map { it.lowercase() }
        }
        fun get(k: String) = m[k].orEmpty()
        return Lists(get("words").toSet(), get("soft").toSet(), get("hosts"), get("strong").toSet(), get("search").toSet(), get("with").toSet(), get("dns").firstOrNull())
    }
    fun load(text: String) { lists = parse(text) }
    private fun l(): Lists = lists ?: (try {
        lt.stillhome.App.app.assets.open("filter.txt").bufferedReader().use { parse(it.readText()) }
    } catch (_: Throwable) { Lists(emptySet(), emptySet(), emptyList(), emptySet(), emptySet()) }).also { lists = it }

    private val split = Regex("[^\\p{L}\\p{N}+]+")
    fun tokens(text: String) = text.lowercase().split(split).filter { it.isNotEmpty() }

    /** A filtered word in this page text? A soft word only counts next to another hit. */
    fun adultText(text: String): Boolean {
        val l = l(); val hits = tokens(text).filter { it in l.words }
        return hits.any { it !in l.soft } || hits.toSet().size > 1
    }
    /** Only the unmistakable words: chats and feeds (normal slang and news pass). */
    fun strongText(text: String) = tokens(text).any { it in l().strong }
    /** Something typed as a search (address bar with no site name, or a search box). */
    /** A search: a soft word only counts next to another hit or a [with] word; a lone soft word passes. */
    fun searchText(text: String): Boolean {
        val l = l(); val t = tokens(text); val hits = t.filter { it in l.search }
        return hits.any { it !in l.soft } || hits.toSet().size > 1 || (hits.isNotEmpty() && t.any { it in l.with })
    }

    /** Chrome address bar: why it must go, or null. Covers search pages too (the query is in the address). */
    fun urlBlocked(url: String): String? {
        val clean = url.lowercase().trim()
        if (clean.isEmpty()) return null
        // a search shown in the address bar, or still being typed: search words, no site name matching
        if (' ' in clean || '.' !in clean) return if (searchText(clean)) "Blocked search" else null
        val host = lt.stillhome.detect.Detectors.host(clean)
        if (host == "tiktok.com" || host.endsWith(".tiktok.com")) return "TikTok is blocked"
        val h = "$host."
        if (l().hosts.any { if (it.startsWith("|")) Regex("(^|[.-])" + Regex.escape(it.drop(1))).containsMatchIn(h) else h.contains(it) }) return "Blocked site"
        // the rest of the address (search words, page path) word by word; %20 and + are spaces in a query
        val rest = (try { java.net.URLDecoder.decode(clean.replace("%2b", "plus"), "UTF-8") } catch (_: Exception) { clean }).replace('+', ' ')
        val path = rest.replace(host, " ")
        val query = Regex("[?&]q=([^&#]*)").find(path)?.groupValues?.get(1)
        if (query != null && searchText(query)) return "Blocked search"
        if (adultText(path)) return "Blocked page"
        return null
    }

    /** Apps whose screens are read for filtered words (chats with friends on Instagram / Snapchat are left alone). */
    val textWatched = setOf("com.discord", "org.telegram.messenger", "org.telegram.plus", "com.reddit.frontpage", "com.twitter.android")

    // ---------- Discord: 5 min, then 10 min locked ----------
    const val DISCORD = "com.discord"
    const val DISCORD_MS = 5 * 60_000L
    const val DISCORD_COOL_MS = 10 * 60_000L
    private const val DC_END = "dc.end"
    private const val DC_COOL = "dc.cool"

    fun discordEnds() = Store.long(DC_END, 0)
    fun discordCooldown(now: Long = Clock.now()): Long? = Store.long(DC_COOL, 0).takeIf { it > now }
    /** Opening Discord: starts the 5 min unless one runs or the cooldown holds. Returns the end, or null when locked. */
    fun discordOpen(now: Long = Clock.now()): Long? {
        discordCooldown(now)?.let { return null }
        val end = discordEnds()
        if (end > now) return end
        val nu = now + DISCORD_MS
        Store.set(DC_END, nu.toString())
        Guard.log("discord", "Discord 5 min started")
        return nu
    }
    /** Time ran out and not handled yet. */
    fun discordDue(now: Long = Clock.now()) = discordEnds() in 1..now
    /** Pure: cooldown end for a timer that ended at [end] (never shortens [existing]). */
    fun coolAfter(end: Long, existing: Long) = maxOf(existing, end + DISCORD_COOL_MS)
    fun discordExpire(now: Long = Clock.now()) {
        val end = maxOf(discordEnds(), now)
        Store.setAll(mapOf(DC_END to "0", DC_COOL to coolAfter(end, Store.long(DC_COOL, 0)).toString()))
        Guard.log("discord", "Discord time ran out, 10 min locked")
    }

    // ---------- filter DNS ----------
    /** The filter DNS host (DNS over TLS), from the local list file. None there = nothing is enforced. */
    fun dnsHost(): String? = l().dns
    private const val DNS_PAUSE = "dnsPauseUntil"
    const val DNS_PAUSE_MS = 10 * 60_000L

    fun dnsPaused(now: Long = Clock.now()) = Store.long(DNS_PAUSE, 0) > now
    /**
     * Wifi that can't reach the filter (a sign-in page, or a network that blocks it) leaves the phone with no internet.
     * Android then posts a notification; [lt.stillhome.notif.NotifService] calls this, and Private DNS goes to
     * Automatic for 10 min, then back on.
     */
    fun pauseDns(ctx: Context, now: Long = Clock.now()) {
        if (dnsPaused(now) || !Gray.canWrite(ctx)) return
        Store.set(DNS_PAUSE, (now + DNS_PAUSE_MS).toString())
        try { Settings.Global.putString(ctx.contentResolver, "private_dns_mode", "opportunistic") } catch (_: Exception) {}
        Guard.log("strict", "Wifi can't reach the filter DNS: off for 10 min")
    }
    /** Android's "Private DNS server cannot be accessed" or a wifi sign-in notification. */
    fun dnsTrouble(pkg: String, title: String, text: String): Boolean {
        if (pkg != "android" && !pkg.startsWith("com.android.networkstack") && pkg != "com.android.systemui" && !pkg.contains("captiveportal")) return false
        val t = "$title $text".lowercase()
        return "private dns" in t || "privataus dns" in t || "sign in to" in t || "prisijunkite prie" in t
    }

    /** Puts the phone's Private DNS back on the filter. Needs WRITE_SECURE_SETTINGS (adb grant). True = it had to change. */
    fun enforceDns(ctx: Context): Boolean {
        val host = dnsHost() ?: return false
        if (!Gray.canWrite(ctx) || dnsPaused()) return false
        val cr = ctx.contentResolver
        return try {
            if (Settings.Global.getString(cr, "private_dns_mode") == "hostname" &&
                Settings.Global.getString(cr, "private_dns_specifier") == host) return false
            Settings.Global.putString(cr, "private_dns_specifier", host)
            Settings.Global.putString(cr, "private_dns_mode", "hostname")
            Log.i("Strict", "private DNS set back")
            true
        } catch (e: Exception) { Log.w("Strict", "dns: $e"); false }
    }
}
