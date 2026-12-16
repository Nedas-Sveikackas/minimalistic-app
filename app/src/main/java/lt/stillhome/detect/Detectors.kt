package lt.stillhome.detect

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import lt.stillhome.core.Cats
import lt.stillhome.data.Store

/** FREE = no budget (DMs), METERED = needs a session, BLOCK = back out at once (Shorts), UNKNOWN = fail closed. */
enum class Kind { FREE, METERED, BLOCK, UNKNOWN }

/** Result of looking at one screen. target/cat override the app's own (used for Chrome sites). */
data class Screen(val kind: Kind, val name: String, val target: String? = null, val cat: String? = null)

/**
 * One pass over the visible view tree, collecting what the detectors need.
 * View IDs below come from real `uiautomator dump`s taken on the phone (see TESTING.md), not guesses.
 */
class Snapshot(root: AccessibilityNodeInfo) {
    val ids = HashSet<String>()
    val descs = ArrayList<String>()
    val texts = ArrayList<Pair<String, Rect>>()
    var selectedTab: String? = null
    val selectedDescs = ArrayList<String>()   // label of every selected node (apps without view ids, eg Facebook tabs)
    var urlBar: String? = null
    var barTitle: String? = null   // Settings/Security page title (action_bar_title / _expand)
    private var count = 0

    init { walk(root, null) }

    private fun walk(n: AccessibilityNodeInfo, tab: String?) {
        if (count++ > 2500) return                       // hard cap: keeps each event cheap
        val rid = n.viewIdResourceName?.substringAfter(":id/")
        var curTab = tab
        if (rid != null) {
            if (rid == "url_bar") urlBar = n.text?.toString()
            if (rid.startsWith("action_bar_title") && n.text != null) barTitle = n.text.toString()
            if (n.isVisibleToUser) ids.add(rid)
            if (rid.endsWith("_tab")) curTab = rid
        }
        if (n.isSelected && curTab != null) selectedTab = curTab
        if (n.isSelected) (n.contentDescription ?: n.text)?.toString()?.takeIf { it.isNotEmpty() }?.let { selectedDescs.add(it) }
        if (n.isVisibleToUser) {
            n.contentDescription?.let { descs.add(it.toString()) }
            n.text?.let { t -> Rect().also { n.getBoundsInScreen(it) }.let { texts.add(t.toString() to it) } }
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, curTab) }
    }

    fun has(vararg id: String) = id.any { it in ids }
    fun idContains(part: String) = ids.any { it.contains(part) }
    fun descStarts(prefix: String) = descs.any { it.startsWith(prefix) }
    /** Text of a page title near the top of the screen. */
    fun topText(options: Set<String>) = texts.firstOrNull { (t, r) -> r.top < 320 && t.trim() in options }?.first?.trim()
}

object Detectors {
    const val IG = "com.instagram.android"
    const val SNAP = "com.snapchat.android"
    const val YT = "com.google.android.youtube"
    const val FB = "com.facebook.katana"
    const val TT = "com.zhiliaoapp.musically"

    /** Apps that have an in-app detector and therefore a "chats free" option. */
    val withDetector = setOf(IG, SNAP)

    /** Apps listed in Reels-only mode: the ones above plus YouTube (only Shorts blocked, rest free). */
    val reelsApps = withDetector + setOf(YT, FB, TT)
    /** Instagram / Snapchat start in reels-only; YouTube, Facebook and TikTok start as whole gated apps. */
    private fun defaultMode(pkg: String) = if (pkg in withDetector) "chats" else "whole"

    fun chatsFree(pkg: String) = pkg in reelsApps && Store.str("mode.$pkg", defaultMode(pkg)) == "chats"

    /** Classify the current screen of a gated app (or Chrome). */
    fun classify(pkg: String, s: Snapshot): Screen = when (pkg) {
        IG -> if (chatsFree(pkg)) instagram(s) else Screen(Kind.METERED, "Instagram")
        SNAP -> if (chatsFree(pkg)) snapchat(s) else Screen(Kind.METERED, "Snapchat")
        YT -> youtube(s)
        FB -> if (chatsFree(pkg)) facebook(s) else Screen(Kind.METERED, "Facebook")
        TT -> if (chatsFree(pkg)) tiktok(s) else Screen(Kind.METERED, "TikTok")
        Cats.CHROME -> chrome(s)
        else -> Screen(Kind.METERED, "whole app")
    }

    /** An Instagram DM chat is open (its composer / thread views). Checked on the phone 2026-12-16 with a sent reel. */
    fun igDmThread(s: Snapshot) = s.selectedTab == null && (s.idContains("direct_thread") || s.idContains("row_thread_composer") ||
        s.idContains("thread_message") || s.idContains("direct_text_message"))

    /** Chrome incognito screen markers. */
    val chromeIncognitoIds = arrayOf("incognito_ntp", "new_tab_incognito_container", "incognito_badge", "incognito_description")
    val chromeIncognitoText = listOf("You've gone Incognito", "You’ve gone Incognito", "Įjungėte inkognito", "Įjungtas inkognito")

    // Instagram — order matters: overlays (story viewer, reel player) sit on top of the tab pages.
    // Owner's call (2026-11-07): like Snapchat, Instagram is free to use; only Reels goes through the Gate.
    private fun instagram(s: Snapshot): Screen = when {
        s.has("clips_video_container", "clips_media_component") -> Screen(Kind.METERED, "Reels")
        s.selectedTab == "clips_tab" -> Screen(Kind.METERED, "Reels")
        else -> Screen(Kind.FREE, s.selectedTab ?: "other")
    }

    // Snapchat — the page title ("Chat"/"Stories"/"Spotlight") stays in the tree under the media viewer ("opera").
    private val snapChat = setOf("Chat", "Pokalbiai")
    private val snapStories = setOf("Stories", "Istorijos")
    private val snapSpot = setOf("Spotlight")

    private fun snapchat(s: Snapshot): Screen {
        val title = s.topText(snapChat + snapStories + snapSpot)
        val opera = s.descStarts("opera_content_index")
        // Owner's call (2026-10-31): Snapchat is free to use; only Spotlight (Snap's reels) goes through the Gate.
        return when {
            title in snapSpot -> Screen(Kind.METERED, "Spotlight")
            s.descs.any { it == "Snap Map" } -> Screen(Kind.FREE, "Map")
            title in snapStories -> Screen(Kind.FREE, "Stories")
            s.has("chat_input_text_field") -> Screen(Kind.FREE, "Chat thread")
            title in snapChat -> Screen(Kind.FREE, if (opera) "Snap from a friend" else "Chats")
            s.has("profile_identity_section_display_name") -> Screen(Kind.FREE, "Friend profile")
            opera -> Screen(Kind.FREE, "Story viewer")
            s.has("camera_capture_button", "camera_page") -> Screen(Kind.FREE, "Camera")
            else -> {   // free, but log it: if Snapchat renames "Spotlight", this is where it would show up
                android.util.Log.d("StillDetector", "snap other ids=${s.ids.sorted().take(40)}")
                Screen(Kind.FREE, "other")
            }
        }
    }

    // Facebook — no view ids, only content descriptions (dumps 2026-11-08). Reels tab is "Reels, tab 3 of 5";
    // the reel player has "Reels tab details" / "View <name>'s reels". Feed, Messaging, Notifications stay free.
    private fun facebook(s: Snapshot): Screen = when {
        s.selectedDescs.any { it.startsWith("Reels, tab") || it.startsWith("Video, tab") } -> Screen(Kind.METERED, "Reels")
        s.descs.any { it == "Reels tab details" || it == "Navigate to your Reels profile" ||
            (it.startsWith("View ") && it.endsWith("'s reels")) } -> Screen(Kind.METERED, "Reels")
        else -> Screen(Kind.FREE, "Facebook")
    }

    // TikTok — ids are obfuscated and change per update, so go by descriptions (dumps 2026-11-08).
    // Any video player (For You, Following, Friends, a video opened from a profile) is gated; Inbox, chats, profile are free.
    private fun tiktok(s: Snapshot): Screen = when {
        s.descs.any { it.startsWith("Like video") || it.startsWith("Share video") || it.startsWith("Read or add comments") } ->
            Screen(Kind.METERED, "Videos")
        s.selectedDescs.any { it == "Home" || it == "Friends" || it == "For You" || it == "Following" } -> Screen(Kind.METERED, "Videos")
        else -> Screen(Kind.FREE, "TikTok")
    }

    // YouTube — Shorts player is blocked; everything else spends the Video budget.
    // Reels-only on: the rest of YouTube is free (owner, 2026-11-08).
    private fun youtube(s: Snapshot): Screen =
        if (s.has("reel_watch_fragment_root", "reel_recycler", "reel_player_page_container")) Screen(Kind.BLOCK, "Shorts")
        else if (chatsFree(YT)) Screen(Kind.FREE, "YouTube")
        else Screen(Kind.METERED, "YouTube")

    // ---------- Chrome ----------
    val defaultDomains = mapOf(
        "instagram.com" to Cats.SOCIAL, "tiktok.com" to Cats.SOCIAL, "facebook.com" to Cats.SOCIAL,
        "reddit.com" to Cats.SOCIAL, "x.com" to Cats.SOCIAL, "twitter.com" to Cats.SOCIAL,
        "threads.net" to Cats.SOCIAL, "threads.com" to Cats.SOCIAL, "snapchat.com" to Cats.SOCIAL, "pinterest.com" to Cats.SOCIAL,
        "youtube.com" to Cats.VIDEO, "youtu.be" to Cats.VIDEO, "twitch.tv" to Cats.VIDEO, "kick.com" to Cats.VIDEO,
        "temu.com" to Cats.SHOPS, "shein.com" to Cats.SHOPS, "aliexpress.com" to Cats.SHOPS, "aliexpress.us" to Cats.SHOPS,
        "vinted.lt" to Cats.SHOPS, "pigu.lt" to Cats.SHOPS, "amazon.de" to Cats.SHOPS, "amazon.com" to Cats.SHOPS,
        "ebay.com" to Cats.SHOPS, "zalando.lt" to Cats.SHOPS, "wish.com" to Cats.SHOPS,
    )

    fun domains(): Map<String, String> =
        Store.keys("domain.").associate { it.removePrefix("domain.") to Store.str(it, Cats.OTHER) }

    /** "https://www.Site.com/x?y" -> "site.com": how sites are stored and matched. */
    fun host(url: String) = url.trim().lowercase().removePrefix("https://").removePrefix("http://")
        .substringBefore('/').substringBefore('?').removePrefix("www.").removePrefix("m.")

    private var lastChrome: Screen = Screen(Kind.FREE, "Chrome")

    private fun chrome(s: Snapshot): Screen {
        // The URL bar hides while scrolling / in fullscreen video: keep the last verdict then.
        val url = s.urlBar ?: return lastChrome
        val clean = url.lowercase().removePrefix("https://").removePrefix("http://")
        val host = host(clean)
        val path = clean.substringAfter('/', "")
        // keys stored before the input was cleaned ("www.x.com", "https://x.com/") still match
        val match = domains().mapKeys { host(it.key) }.entries.firstOrNull { (d, _) -> d.isNotEmpty() && (host == d || host.endsWith(".$d")) }
        val r = when {
            match == null -> Screen(Kind.FREE, host)
            (match.key == "youtube.com") && path.startsWith("shorts") -> Screen(Kind.BLOCK, "Shorts")
            Cats.isGatedCat(match.value) && match.value != Cats.UNLABELED ->
                Screen(Kind.METERED, match.key, target = "chrome:${match.key}", cat = match.value)
            else -> Screen(Kind.FREE, host)
        }
        lastChrome = r
        return r
    }
}
