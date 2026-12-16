package lt.stillhome.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import lt.stillhome.R
import lt.stillhome.core.Cats
import lt.stillhome.core.Clock
import lt.stillhome.core.Decision
import lt.stillhome.core.Gray
import lt.stillhome.core.Guard
import lt.stillhome.data.Store
import lt.stillhome.detect.Detectors
import lt.stillhome.detect.Kind
import lt.stillhome.detect.Lockdown
import lt.stillhome.detect.Screen
import lt.stillhome.detect.Snapshot
import lt.stillhome.ui.GateActivity
import lt.stillhome.ui.LabelActivity
import lt.stillhome.ui.MainActivity

/**
 * Enforcement (section 15). Watches which app/screen is in front and:
 *  - gated screen without a session -> Home -> Gate (or Lock screen when locked)
 *  - YouTube Shorts -> Back
 *  - lockdown screens (accessibility / notification access / our App info...) -> Home
 *  - picture-in-picture of a gated app without a session -> dismissed
 * Session expiry is driven by [GuardService], which calls [recheck].
 */
class GuardA11yService : AccessibilityService() {

    /** What is in front right now; read by GuardService for metering and the status line. */
    data class Fg(val pkg: String, val target: String, val cat: String, val screen: Screen)

    companion object {
        @Volatile var instance: GuardA11yService? = null; private set
        @Volatile var fg: Fg? = null; private set
        fun running() = instance != null
    }

    private val main = Handler(Looper.getMainLooper())
    private var lastContentCheck = 0L
    private var lastEnforce = 0L
    private var lastEnforceTarget = ""
    private var lastBack = 0L
    private var unknownSince = 0L
    private var unknownPkg = ""
    private var lastWinCheck = 0L
    private var imes: Set<String> = emptySet()
    private lateinit var ourLabel: String

    override fun onServiceConnected() {
        instance = this
        ourLabel = getString(R.string.app_name)
        imes = getSystemService(InputMethodManager::class.java).enabledInputMethodList.map { it.packageName }.toSet()
        GuardService.start(this)   // make sure the timers are running too
    }

    override fun onDestroy() { instance = null; fg = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        lockTick()
        // Window-list changes (PiP appearing, etc.) have no package name.
        // Switching apps from Recents on HyperOS often sends ONLY this (no window-state event with the app's
        // package), so during a full lock look at what is in front now and again once the animation settles.
        if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            checkPip()
            val t = SystemClock.uptimeMillis()
            if (t - lastWinCheck >= 500) { lastWinCheck = t; recheck() }   // app switch from Recents may send only this
            if (fullLock()) main.postDelayed({ recheck() }, 600)
            return
        }
        val pkg = e.packageName?.toString() ?: return
        if (pkg == "com.android.systemui" || pkg in imes) {
            // Shade / keyboard / PiP menu: never changes what app is "in front", but PiP shows up here.
            if (e.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) checkPip()
            return
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != "android") lastAppPkg = pkg
        gymQr(pkg, e.eventType)
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> { checkPip(); return }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && pkg == Detectors.IG) igPagerScroll(e)
                // Content changes only matter inside scoped apps (gated, Chrome, lockdown targets). Throttled for battery:
                // the cheap time check runs first, so a fast scroll costs ~2 checks a second, not one per event.
                val t = SystemClock.uptimeMillis()
                if (t - lastContentCheck < 400) return
                if (!inScope(pkg) && pkg !in lt.stillhome.core.Strict.textWatched && lt.stillhome.core.Groups.all().none { it.on && it.has(pkg) } &&
                    !(lt.stillhome.core.Essay.due() && !essayAllowed(pkg)) &&
                    lt.stillhome.core.BlockHours.blockedNow(this, pkg) == null) return
                lastContentCheck = t   // only an in-scope event uses the slot, so other apps can't starve it
                handle(pkg, null)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> handle(pkg, e.className?.toString())
        }
    }

    // ---------- Lemon Gym: open straight on "My QR code" ----------
    // Each time he comes INTO the app (from another app or home), tap its QR tile once. Then hands off:
    // back from the QR goes to the gym dashboard and nothing re-taps until he leaves the app and comes back.
    private val GYM = "com.perfectgym.perfectgymgo2.lemongymlithuania"
    private val GYM_QR = "$GYM:id/homeMobileCheckInGenerateQrCode"
    private var gymLastPkg = ""
    private var gymArmedUntil = 0L
    private fun gymQr(pkg: String, type: Int) {
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        if (pkg != GYM) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != "android") { gymLastPkg = pkg; gymArmedUntil = 0 }
            return
        }
        val t = SystemClock.uptimeMillis()
        if (gymLastPkg != GYM) { gymLastPkg = GYM; gymArmedUntil = t + 60_000; gymPickClub = false }   // just came in: look for the tile for 60 s (its splash can hang on a slow server)
        if (t > gymArmedUntil) return
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return
        if (!gymPickClub) {   // step 1: "My QR code" tile on the dashboard
            val node = root.findAccessibilityNodeInfosByViewId(GYM_QR)?.firstOrNull() ?: return
            if (node.isVisibleToUser && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                gymPickClub = true; gymArmedUntil = t + 8_000
            }
        } else {              // step 2: the tile asks which club -> Skraja
            var n = root.findAccessibilityNodeInfosByText(GYM_CLUB)?.firstOrNull { it.text?.toString()?.trim() == GYM_CLUB } ?: return
            while (!n.isClickable) n = n.parent ?: return
            if (n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) { gymArmedUntil = 0; gymPickClub = false }
        }
    }
    private val GYM_CLUB = "Skraja"
    private var gymPickClub = false

    private val focusAllowed = setOf("com.android.systemui", "android", "com.android.phone", "com.android.server.telecom",
        "com.android.incallui", "com.google.android.dialer", "com.android.contacts", "com.google.android.contacts",
        "com.android.mms", "com.google.android.apps.messaging", "com.android.deskclock", "com.google.android.deskclock",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.emergency")

    /** Usable before the essay: calls, system screens, keyboards, Settings (lockdown guards it), launchers, the picked essay apps. */
    private fun essayAllowed(pkg: String) = pkg in focusAllowed || pkg in imes || pkg in Lockdown.packages ||
        pkg.contains("inputmethod") || pkg.contains("dialer") || pkg in launchers || pkg in essayHelpers ||
        pkg in lt.stillhome.core.Essay.apps(this)
    /** Screens the allowed apps open: permission dialogs, location / sign-in sheets, photo picker, files, camera. */
    private val essayHelpers = setOf("com.lbe.security.miui", "com.google.android.gms", "com.google.android.providers.media.module",
        "com.google.android.photopicker", "com.android.documentsui", "com.google.android.documentsui", "com.android.camera",
        "com.google.android.GoogleCamera", "com.android.providers.media")
    private var lastEssayKick = 0L
    /** Emergency access ends at [until]: look at what's in front then, so the essay comes back even mid-video. */
    fun essayPassStarted(until: Long) = main.postDelayed({ lastEssayKick = 0; recheck() }, (until - Clock.now()).coerceAtLeast(0) + 500)
    private var fgClass = ""; private var fgClassPkg = ""   // last activity class seen, to spot in-app browsers
    /** A call (phone or VoIP like WhatsApp / Messenger) is going on: never pull its screen away. */
    private fun inCall() = getSystemService(android.media.AudioManager::class.java)?.mode.let {
        it == android.media.AudioManager.MODE_IN_CALL || it == android.media.AudioManager.MODE_IN_COMMUNICATION || it == android.media.AudioManager.MODE_RINGTONE }
    /** Apps that can hold a call: only these stay usable during one, not every app. */
    private fun callApp(pkg: String) = pkg in focusAllowed || pkg.contains("dialer") || Cats.of(pkg) == Cats.CHAT
    private fun callHere(pkg: String) = callApp(pkg) && inCall()
    private val launchers by lazy {
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
    }

    private fun inScope(pkg: String) = pkg == Cats.CHROME || pkg in Lockdown.packages || Cats.isGated(this, pkg)

    /** Settings is a lockdown package, but when labelled gated it is gated like any app (not while our own pass runs). */
    private fun gatableSettings(pkg: String) = pkg == Guard.SETTINGS && !Guard.settingsPass()

    /**
     * End the Settings pass once Settings was in front and then something else is (home, another app):
     * opening Settings later from the drawer / recents is gated again. Permission dialogs and the
     * HyperOS Security app (autostart page) are part of the same trip and don't end it.
     */
    private var passSeen = false
    private var passExtended = 0L
    private fun settingsPassCheck(pkg: String) {
        if (pkg == Guard.SETTINGS) {
            if (!Guard.settingsPass()) return
            val t = SystemClock.uptimeMillis()
            if (!passSeen || t - passExtended > 30_000) { Guard.extendSettingsPass(); passExtended = t }   // write at most every 30 s
            passSeen = true; return
        }
        if (passSeen && pkg != "android" && pkg != "com.lbe.security.miui" && !pkg.contains("permissioncontroller") && pkg !in Lockdown.packages) {
            passSeen = false; Guard.endSettingsPass()
        }
    }

    /**
     * Grant pass: ends once a lockdown page was in front and then something else is (home, another app).
     * Permission dialogs and HyperOS's power keeper are part of the same trip.
     */
    private var grantSeen = false
    private fun grantPassCheck(pkg: String) {
        if (Guard.grantPass() == null) { grantSeen = false; return }
        if (pkg in Lockdown.packages || pkg == "com.miui.powerkeeper") { grantSeen = true; return }
        if (grantSeen && pkg != "android" && pkg != "com.lbe.security.miui" && !pkg.contains("permissioncontroller")) {
            grantSeen = false; Guard.endGrantPass()
        }
    }

    /** Last activity class seen in front inside a lockdown package (content events carry no class). */
    private var lockPkg: String? = null
    private var lockClass: String? = null
    private fun noteLockClass(pkg: String, eventPkg: String, cls: String?) {
        if (pkg !in Lockdown.packages) { lockPkg = null; lockClass = null; return }
        if (pkg != lockPkg) { lockPkg = pkg; lockClass = null }
        if (pkg != eventPkg || cls == null) return
        // Dialogs / widgets inside the page don't replace the page's activity.
        if (cls.startsWith("android.widget.") || cls.startsWith("android.view.") ||
            (cls.contains("Dialog") && !cls.endsWith("Activity"))) return
        lockClass = cls
    }

    private var lastGrantLog: String? = null

    /**
     * Lockdown exception for our own permission checklist: only while a grant pass runs, only while
     * that permission is still missing, and only on that step's own grant page (never accessibility,
     * uninstall or App info with its Force stop button). Once granted, lockdown applies again.
     */
    private fun grantOpen(snap: Snapshot?): Boolean {
        val step = Guard.grantPass() ?: return false
        if (!Lockdown.grantAllows(step, lockClass, snap)) return false
        if (!lt.stillhome.ui.stepMissing(this, step)) { Guard.endGrantPass(); return false }
        return true
    }

    private fun mentionsUs(s: Snapshot): Boolean = (s.texts.map { it.first } + s.descs).any {
        it.contains("stillhome", ignoreCase = true) || it.contains(ourLabel, ignoreCase = true)
    }

    // ---------- full lock (blocked hours, strict focus): never trust events alone ----------
    // Apps reopened from Recents can come back without any event we act on. While a full lock runs,
    // check what is in front every 1.5 s, so nothing stays usable for more than a moment.
    private fun fullLock() = lt.stillhome.core.BlockHours.until() != null || Guard.focusStrict()
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            if (!fullLock()) { ticking = false; return }
            if ((getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive) { recheck(); checkPip() }
            main.postDelayed(this, 1500)
        }
    }
    private var lastTickCheck = 0L
    private fun lockTick() {
        if (ticking) return
        val t = SystemClock.uptimeMillis()
        if (t - lastTickCheck < 5000) return      // the lock check reads settings: not on every event
        lastTickCheck = t
        if (fullLock()) { ticking = true; main.postDelayed(tick, 1500) }
    }

    /** Called by GuardService the second blocked hours / strict focus begin, and every few seconds while
     *  they run: kick whatever app is already open and keep the 1.5 s check going even with no events
     *  (a video or game just sitting there sends none). */
    fun lockRunning(justStarted: Boolean) = main.post {
        if (!fullLock()) return@post
        if (justStarted) recheck()
        if (!ticking) { ticking = true; main.postDelayed(tick, 1500) }
    }

    /** Last app that came to the front (window state event), for when the window tree is hidden. */
    @Volatile private var lastAppPkg: String? = null

    /** The app in front. Video players, games and secure screens often give no active window root,
     *  so fall back to the top app window, then to the last app we saw come up. */
    private fun frontPkg(): String? {
        rootInActiveWindow?.packageName?.toString()?.let { return it }
        try {
            val apps = windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            (apps.firstOrNull { it.isActive || it.isFocused } ?: apps.firstOrNull())?.root?.packageName?.toString()?.let { return it }
            // an app window is up but unreadable (video / game surface): it's the last app that came up.
            // no app window at all: don't guess, a stale name would loop the Gate.
            return if (apps.isNotEmpty()) lastAppPkg else null
        } catch (_: Exception) { return null }
    }

    /** Re-evaluate whatever is in front now (called after a session expires or focus starts). */
    fun recheck() = main.post {
        val pkg = frontPkg() ?: return@post
        // Shade / keyboard: normal events skip these too (they never change what app is "in front").
        if (pkg == "com.android.systemui" || pkg in imes) return@post
        handle(pkg, null)
    }

    private fun handle(eventPkg: String, cls: String?) {
        if (Guard.paused()) { pausedCooldown(eventPkg, cls); return }   // master switch off: only cooldowns still hold
        // Right after a notification tap the active window can still be the shade: look again once the app is up.
        // Same for blocked hours: a tapped notification would otherwise open the app past the block.
        if (cls != null && (lt.stillhome.core.Essay.due() || lt.stillhome.core.BlockHours.until() != null)) main.postDelayed({ recheck() }, 700)
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: eventPkg
        noteFront(pkg)
        settingsPassCheck(pkg)
        grantPassCheck(pkg)
        noteLockClass(pkg, eventPkg, cls)
        if (pkg != unknownPkg) { unknownPkg = pkg; unknownSince = 0 }   // grace restarts per app
        if (pkg == packageName) { leaveGated(); return }   // our own Home / Gate (never gates itself)

        // ---- store checkout: Google Wallet is always allowed while you're in a store with a card ----
        if (pkg == lt.stillhome.cards.CardOpen.WALLET && Store.get("inStoreCard") != null) { leaveGated(); return }

        // ---- daily essay not written: any app opened another way (notification, recents, link) goes back to it ----
        if (pkg == eventPkg && cls != null && !cls.startsWith("android.")) { fgClass = cls; fgClassPkg = pkg }
        val inAppBrowser = fgClassPkg == pkg && fgClass.contains("browser", ignoreCase = true)   // eg Messenger's BrowserLiteActivity
        if (lt.stillhome.core.Essay.due() && inAppBrowser && essayAllowed(pkg) && !callHere(pkg)) {
            // Allowed app, but its built-in browser: Back (repeats per event until it closes) keeps you in the chat.
            val now = SystemClock.uptimeMillis()
            if (now - lastEssayKick > 700) {
                lastEssayKick = now; performGlobalAction(GLOBAL_ACTION_BACK); toast("Links open after today's essay")
                main.postDelayed({ recheck() }, 900)   // web history: still in the browser after one Back
            }
            return
        }
        if (lt.stillhome.core.Essay.due() && !essayAllowed(pkg) && !callHere(pkg)) {
            leaveGated()
            val now = SystemClock.uptimeMillis()
            if (now - lastEssayKick > 1500) {
                lastEssayKick = now
                // Home shows the essay. NO_USER_ACTION so the app can't slip into picture-in-picture.
                try { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)) }
                catch (_: Exception) { performGlobalAction(GLOBAL_ACTION_HOME) }
                toast("Write today's essay first")
            }
            return
        }

        // ---- whole-phone focus: only calls, messages, the clock and system screens ----
        if (Guard.focusStrict() && pkg !in focusAllowed && !pkg.contains("inputmethod") && !pkg.contains("dialer") && !callHere(pkg)) {
            leaveGated()
            performGlobalAction(GLOBAL_ACTION_HOME)
            toast("Focus mode until ${lt.stillhome.core.fmtHm(Clock.minuteOfDay(Guard.focusUntil()))}")
            return
        }

        if (lockdown(pkg, eventPkg, cls, root)) return
        if (strict(pkg, root)) return

        // ---- blocked hours: everything but the picked essential apps (calls, keyboards, system always work) ----
        if (pkg !in imes && pkg !in launchers && !callHere(pkg))   // BlockHours.exempt covers system / messages / clock
            lt.stillhome.core.BlockHours.blockedNow(this, pkg)?.let { (why, until) -> enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }
        if (discord(pkg)) return
        // Instagram / Snapchat in chats-free mode: the minutes picker only comes on their reels (below), chats stay free
        if (pkg !in imes && pkg !in launchers && !Detectors.chatsFree(pkg) && socialTimer(pkg)) return

        // ---- app groups: blocked always / in their time periods, any app (not just gated ones) ----
        // (system Settings counts like any app here, unless we opened it ourselves)
        if ((pkg !in Lockdown.packages || gatableSettings(pkg)) && pkg !in focusAllowed && !pkg.contains("inputmethod"))
            lt.stillhome.core.Groups.blockedNow(this, pkg)?.let { (why, until) ->
                enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }

        if (!inScope(pkg) || (pkg in Lockdown.packages && !(gatableSettings(pkg) && Cats.isGated(this, pkg)))) { leaveGated(); return }

        // ---- brand-new app: label it first ----
        if (Cats.needsLabel(this, pkg)) {
            goHomeThen(Intent(this, LabelActivity::class.java).putExtra("pkg", pkg))
            return
        }

        val snap = root?.let { Snapshot(it) }
        val screen = if (snap == null) Screen(Kind.UNKNOWN, "no window") else Detectors.classify(pkg, snap)
        val cat = screen.cat ?: Cats.of(pkg)
        val target = screen.target ?: pkg

        when (screen.kind) {
            Kind.BLOCK -> {
                // Shorts: Back first. Ignore the events of the back animation (1.2 s); if Shorts is still
                // there after that (deep link, Shorts tab as start page), go Home.
                val now = SystemClock.uptimeMillis()
                when {
                    now - lastBack < 1200 -> {}
                    now - lastBack < 5000 -> { performGlobalAction(GLOBAL_ACTION_HOME); lastBack = 0 }
                    else -> { performGlobalAction(GLOBAL_ACTION_BACK); toast("Shorts are blocked"); lastBack = now }
                }
            }
            Kind.FREE -> {
                unknownSince = 0
                if (pkg == Detectors.IG && snap != null) { igThread = Detectors.igDmThread(snap); dmReelAt = 0 }
                noteFree(pkg, screen, snap)
                if (pkg == Cats.CHROME) { leaveGated(); return }    // a normal website
                setFg(Fg(pkg, target, cat, screen))
            }
            Kind.METERED, Kind.UNKNOWN -> {
                if (screen.kind == Kind.UNKNOWN) {
                    noteUnknown(pkg, snap)
                    // Fail closed, but not on splash/loading frames: re-check after a short grace period.
                    if (Clock.now() - unknownSince < 1500) {
                        setFg(Fg(pkg, target, cat, screen))   // metered meanwhile
                        main.postDelayed({ recheck() }, 1600)
                        return
                    }
                } else unknownSince = 0
                if (pkg == Detectors.IG && screen.name == "Reels" && dmReel(snap)) { setFg(Fg(pkg, target, cat, screen)); return }
                if (stepBack(pkg, root, snap)) return
                if (toChats(pkg, root)) return
                if (Detectors.chatsFree(pkg) && socialTimer(pkg)) return   // reels / Spotlight: picker or cooldown
                val d = Guard.decide(target, pkg, cat).let {
                    // picked minutes on the social timer = already asked: no second (reason) prompt
                    if (it is Decision.Gate && lt.stillhome.core.SocialTimer.applies(pkg) && lt.stillhome.core.SocialTimer.running(pkg)) Decision.Allow else it
                }
                when (d) {
                    Decision.Allow -> setFg(Fg(pkg, target, cat, screen))
                    else -> enforce(d, target, pkg, cat)
                }
            }
        }
    }

    /** Blocker off: nothing is gated, but an app (or its website) in cooldown stays locked. Chats-free screens stay free. */
    /** Lockdown (protect the off switch) + the clock during Downtime / cooldowns. True = sent home. */
    private fun lockdown(pkg: String, eventPkg: String, cls: String?, root: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
        if (pkg !in Lockdown.packages) return false
        val snap = root?.let { Snapshot(it) }
        if (Guard.timeLocked() && !Clock.behind() && Lockdown.timePage(pkg, if (pkg == eventPkg) cls ?: lockClass else lockClass, snap)) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            Guard.log("lockdown", "$pkg: date & time locked")
            toast("Locked: the clock can't change during Downtime or a cooldown")
            return true
        }
        if (!Guard.lockdownArmed()) return false
        // Home sheet uninstalling ANOTHER app: skip the uninstall-screen rules, unless the screen mentions us.
        val skipUninstall = Guard.uninstallPass() != null && snap != null && !mentionsUs(snap)
        val why = Lockdown.shouldBlock(pkg, if (pkg == eventPkg) cls else null, snap, ourLabel, skipUninstall) ?: return false
        if (grantOpen(snap)) {
            if (lastGrantLog != lockClass) { lastGrantLog = lockClass; Guard.log("lockdown", "$pkg: grant pass (${Guard.grantPass()}) opened $lockClass ($why)") }
            return false
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        Guard.log("lockdown", "$pkg: $why")
        toast("Locked: $ourLabel's settings are protected")
        return true
    }

    private fun pausedCooldown(eventPkg: String, cls: String? = null) {
        if (lt.stillhome.core.BlockHours.until() != null && eventPkg != "com.android.systemui") main.postDelayed({ recheck() }, 700)
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: eventPkg
        noteFront(pkg)
        if (pkg == packageName) { leaveGated(); return }
        noteLockClass(pkg, eventPkg, cls)
        if (lockdown(pkg, eventPkg, cls, root)) return
        if (strict(pkg, root)) return
        if (!pkg.contains("inputmethod") && pkg !in imes && pkg !in launchers && !callHere(pkg))
            lt.stillhome.core.BlockHours.blockedNow(this, pkg)?.let { (why, until) -> enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }
        // app groups hold with the blocker off too, else the 20 min wait to unblock one is one tap on the tile
        if ((pkg !in Lockdown.packages || gatableSettings(pkg)) && pkg !in imes && pkg !in launchers && !pkg.contains("inputmethod") && !callHere(pkg))
            lt.stillhome.core.Groups.blockedNow(this, pkg)?.let { (why, until) -> enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }
        if (discord(pkg)) return
        if (!Detectors.chatsFree(pkg) && socialTimer(pkg)) return
        if (!inScope(pkg)) { leaveGated(); return }
        val snap = root?.let { Snapshot(it) }
        val screen = snap?.let { Detectors.classify(pkg, it) }
        if (screen?.kind == Kind.FREE) {
            if (pkg == Detectors.IG) { igThread = Detectors.igDmThread(snap); dmReelAt = 0 }
            noteFree(pkg, screen, snap)
            leaveGated(); return
        }
        if (pkg == Detectors.IG && screen?.name == "Reels" && dmReel(snap)) { leaveGated(); return }
        // cold start: no window yet, so nothing says it's reels. Look again instead of asking for minutes.
        if (Detectors.chatsFree(pkg) && screen == null) { main.postDelayed({ recheck() }, 800); return }
        if (stepBack(pkg, root, snap)) return
        if (toChats(pkg, root)) return
        if (Detectors.chatsFree(pkg) && socialTimer(pkg)) return
        val target = screen?.target ?: pkg
        Guard.appCooldownUntil(target)?.let { enforce(Decision.Locked("Cooldown", it), target, pkg, screen?.cat ?: Cats.of(pkg)); return }
        // social cooldown covers the app's website too (instagram.com in Chrome)
        if (target.startsWith("chrome:")) Guard.cooldownKey(target).takeIf { it != target && lt.stillhome.core.SocialTimer.applies(it) }
            ?.let { lt.stillhome.core.SocialTimer.cooldown()?.let { u -> enforce(Decision.Locked(lt.stillhome.core.SocialTimer.COOLDOWN_WHY, u), target, pkg, screen?.cat ?: Cats.of(pkg)); return } }
        leaveGated()
    }

    // ---------- a reel a friend sent in DMs: that one reel, no scrolling on ----------
    private var igThread = false      // last Instagram screen was a DM chat
    private var dmReelAt = 0L         // uptime the sent reel opened, 0 = none
    private var igScrollAt = 0L
    private var dmReelIndex = -1      // the reel pager's item when the sent reel opened

    /**
     * Only the reel pager moving to another item counts as a swipe: a full-height vertical scroll that changes
     * the pager's item. The comments sheet or a caption opening scroll too, but by less or in another list.
     */
    private fun igPagerScroll(e: AccessibilityEvent) {
        if (dmReelAt == 0L) return
        val h = resources.displayMetrics.heightPixels
        val dy = if (android.os.Build.VERSION.SDK_INT >= 28) kotlin.math.abs(e.scrollDeltaY) else h
        if (dy < h * 0.4) return
        val idx = e.fromIndex
        if (dmReelIndex == -1) { dmReelIndex = idx; return }   // first full-height move: the pager settling on the sent reel
        if (idx >= 0 && idx != dmReelIndex) igScrollAt = SystemClock.uptimeMillis()
    }

    /** True = this reel is the one opened from a chat: let it play. Scrolling to the next one = Back to the chat. */
    private fun dmReel(snap: Snapshot?): Boolean {
        val t = SystemClock.uptimeMillis()
        if (dmReelAt == 0L) {
            if (!igThread) return false
            dmReelAt = t; igThread = false; dmReelIndex = -1; igScrollAt = 0
            return true
        }
        // swiping on from a sent reel lands on Instagram's "Suggested" reels: that's scrolling on your own
        if (snap?.has("suggested_title") == true) { dmReelAt = 0; igScrollAt = 0; kickBack("Only the reels they send you"); return true }
        // the opening animation scrolls too: only a scroll 1.5 s after opening counts as a swipe
        if (igScrollAt > dmReelAt + 1500) { dmReelAt = 0; igScrollAt = 0; kickBack("Only the reels they send you"); return true }
        return true
    }

    // ---------- hard rules (Strict): hold with the blocker off too ----------
    private var strictBackAt = 0L
    private var strictBacks = 0

    /** TikTok / other browsers locked, adult filter, Chrome incognito, Discord 5 min. True = handled. */
    private fun strict(pkg: String, root: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
        val st = lt.stillhome.core.Strict
        if (pkg in imes || pkg in launchers) return false
        st.blockedApp(this, pkg)?.let { why -> enforce(Decision.Locked(why, Long.MAX_VALUE), pkg, pkg, Cats.of(pkg)); return true }
        // Discord's 10 min break is a full lock: show it before the text filter starts pressing Back.
        if (pkg == st.DISCORD && !callHere(pkg)) {
            val now = Clock.now()
            if (st.discordDue(now)) st.discordExpire(now)
            st.discordCooldown(now)?.let { enforce(Decision.Locked("Discord: 10 min break", it), pkg, pkg, Cats.of(pkg)); return true }
        }
        val snap = if (pkg == Cats.CHROME || pkg in st.textWatched) root?.let { Snapshot(it) } else null
        if (snap != null) {
            val why = when {
                pkg == Cats.CHROME && chromeIncognito(snap) -> "Incognito is blocked"
                pkg == Cats.CHROME -> snap.urlBar?.let { st.urlBlocked(it) }
                callHere(pkg) -> null
                else -> chatHit(pkg, snap)?.let { "Blocked content" }
            }
            if (why != null) { kickBack(why); return true }
        }
        return false
    }

    /** Discord 5 min, then 10 min locked. Runs after blocked hours, so a blocked Discord doesn't burn the 5 min. */
    private fun discord(pkg: String): Boolean {
        val st = lt.stillhome.core.Strict
        if (pkg == st.DISCORD && !callHere(pkg)) {
            val now = Clock.now()
            if (st.discordDue(now)) st.discordExpire(now)
            st.discordCooldown(now)?.let { enforce(Decision.Locked("Discord: 10 min break", it), pkg, pkg, Cats.of(pkg)); return true }
            val fresh = st.discordEnds() <= now
            st.discordOpen(now)?.let { end ->
                if (fresh) toast("Discord: 5 min")
                main.removeCallbacks(discordEnd); main.postDelayed(discordEnd, end - now + 1500)
            }
        }
        return false
    }
    private val discordEnd = Runnable { recheck() }

    /**
     * Back out of a bad screen; still there after the back animation (1.2 s) -> another Back, after 4 -> Home.
     * Back keeps you in the app (Chrome's last page, Discord's channel list) when it can.
     */
    // chat apps: one Back per hit, then that same text is left alone for 10 min (one message can't lock the chat)
    private val chatHits = HashMap<String, Long>()

    /** The first filtered text on a chat screen that wasn't already kicked for. Channel names (starting with "#") don't count. */
    private fun chatHit(pkg: String, snap: Snapshot): String? {
        val st = lt.stillhome.core.Strict
        val now = SystemClock.uptimeMillis()
        chatHits.entries.removeAll { now - it.value > 10 * 60_000L }
        val hit = (snap.texts.map { it.first } + snap.descs).firstOrNull { t ->
            !t.trimStart().startsWith("#") && st.strongText(t) && "$pkg|$t" !in chatHits } ?: return null
        chatHits["$pkg|$hit"] = now
        return hit
    }

    private fun kickBack(why: String) {
        val t = SystemClock.uptimeMillis()
        if (t - strictBackAt < 1200) return
        // A lock screen just went up (or something else is in front): Back would close it, not the bad screen.
        if (t - lastEnforce < 2500 || rootInActiveWindow?.packageName?.toString() == packageName) return
        strictBacks = if (t - strictBackAt < 6000) strictBacks + 1 else 1
        strictBackAt = t
        leaveGated()
        if (strictBacks > 4) { performGlobalAction(GLOBAL_ACTION_HOME); strictBacks = 0 } else performGlobalAction(GLOBAL_ACTION_BACK)
        toast(why)
        Guard.log("strict", why)
        main.postDelayed({ recheck() }, 1300)
    }

    /** Chrome incognito: its new tab page says so, and the toolbar marks it. */
    private fun chromeIncognito(s: Snapshot) = s.has(*lt.stillhome.detect.Detectors.chromeIncognitoIds) ||
        (s.texts.map { it.first } + s.descs).any { t -> lt.stillhome.detect.Detectors.chromeIncognitoText.any { t.startsWith(it, ignoreCase = true) } }

    /** Backup for the service ticker: look at the front app the moment a picked time runs out. */
    private val timerEnd = Runnable { recheck() }

    /**
     * Social media timer (its own switch). No time picked -> home + "how many minutes?".
     * Time ran out -> app closed + 10 min cooldown for every Social app, then the picker again.
     */
    private fun socialTimer(pkg: String): Boolean {
        val st = lt.stillhome.core.SocialTimer
        val now = Clock.now()
        // mornings hold whatever the switch says (for Instagram / Snapchat this is only reached on reels)
        st.morning(pkg, now)?.let { until ->
            if (lt.stillhome.core.Groups.blockedNow(this, pkg, now) != null) return false
            enforce(Decision.Locked("Social media opens at ${if (Clock.dayOfWeek(now).value >= 6) "12:00" else "8:00"}", until), pkg, pkg, Cats.of(pkg)); return true }
        if (!st.applies(pkg)) return false
        if (lt.stillhome.core.Groups.blockedNow(this, pkg, now) != null || (!Guard.paused() && Guard.focusActive(now))) return false   // their lock shows instead
        st.cooldown(pkg, now)?.let { until -> enforce(Decision.Locked(st.why(pkg), until), pkg, pkg, Cats.of(pkg)); return true }
        val end = st.endsAt(pkg)
        if (end > now) {   // still has time (GuardService ends it; this is the backup)
            main.removeCallbacks(timerEnd); main.postDelayed(timerEnd, end - now + 1500)
            return false
        }
        if (end > 0) {     // ran out and the ticker hasn't handled it yet
            st.expire(pkg, now); timeUpInFront(pkg); return true
        }
        val t = SystemClock.uptimeMillis()
        if (pkg == lastEnforceTarget && t - lastEnforce < 1500) return true
        lastEnforce = t; lastEnforceTarget = pkg
        leaveGated()
        goHomeThen(Intent(this, GateActivity::class.java).putExtra("mode", "timer").putExtra("pkg", pkg).putExtra("target", pkg))
        return true
    }

    /** Called by GuardService the second a social timer runs out (the timer is already expired). */
    fun socialTimeUp(pkg: String) = main.post {
        if (frontPkg() != pkg) closeInBackground(pkg)
        // in chats (reels-only apps): stay; the next reel hits the cooldown
        else if (!(Detectors.chatsFree(pkg) && rootInActiveWindow?.let { Detectors.classify(pkg, Snapshot(it)) }?.kind == Kind.FREE)) timeUpInFront(pkg)
    }

    /** Discord's 5 min ran out (GuardService): out of Discord now, unless a call is going on. */
    fun discordTimeUp() = main.post {
        val d = lt.stillhome.core.Strict.DISCORD
        if (frontPkg() != d) lt.stillhome.core.Strict.discordExpire()
        else if (!callHere(d)) recheck()
    }

    /** In front: fade to the "touch grass" line, then home; the app is closed once it's behind us. */
    private fun timeUpInFront(pkg: String) {
        lastEnforce = SystemClock.uptimeMillis(); lastEnforceTarget = pkg
        leaveGated()
        try {
            startActivity(Intent(this, lt.stillhome.ui.GrassActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (_: Exception) { performGlobalAction(GLOBAL_ACTION_HOME) }
        main.postDelayed({ closeInBackground(pkg) }, 2500)
    }

    /**
     * Close an app whose time ran out while it sat in the background. Android 14+ won't let us kill
     * another app's process, so: stop anything it's playing, ask the system to drop it (works where
     * allowed), and make the next open start it fresh instead of resuming where it was.
     */
    private fun closeInBackground(pkg: String) {
        try {
            getSystemService(android.media.session.MediaSessionManager::class.java)
                .getActiveSessions(android.content.ComponentName(this, lt.stillhome.notif.NotifService::class.java))
                .filter { it.packageName == pkg }.forEach { it.transportControls.pause() }
        } catch (_: Exception) {}   // needs notification access
        try { getSystemService(android.app.ActivityManager::class.java).killBackgroundProcesses(pkg) } catch (_: Exception) {}
        Guard.log("timer", "time ran out: closed $pkg")
    }

    /** FAIL CLOSED: an unidentified screen is metered; if it lasts >5 s, flag the detector as broken. */
    private fun noteUnknown(pkg: String, snap: Snapshot?) {
        val now = Clock.now()
        android.util.Log.d("StillDetector", "unknown $pkg tab=${snap?.selectedTab} ids=${snap?.ids?.sorted()?.take(40)}")
        if (unknownSince == 0L) unknownSince = now
        else if (now - unknownSince > 5000 && Store.long("broken.$pkg", 0) < now - 3600_000) {
            Store.set("broken.$pkg", now.toString())
            // Fingerprint (view IDs) so the detector can be fixed from Settings → Stats / logcat.
            val ids = snap?.ids?.sorted()?.take(25)?.joinToString(",") ?: "-"
            Guard.log("detector", "unknown screen in $pkg: $ids")
            android.util.Log.w("StillDetector", "unknown $pkg: $ids")
        }
    }

    private var frontPkgSeen = ""
    private fun noteFront(pkg: String) {
        if (pkg == frontPkgSeen || pkg == "com.android.systemui" || pkg in imes) return
        frontPkgSeen = pkg; if (pkg in Detectors.withDetector) igFrontAt = SystemClock.uptimeMillis()
    }
    private var igFrontAt = 0L
    private var igChatsClickAt = 0L
    /** Instagram just opened on its feed or Reels, no timer running: go to the DMs, no picker. */
    private fun toChats(pkg: String, root: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
        if (pkg !in Detectors.withDetector || !Detectors.chatsFree(pkg)) return false
        val now = SystemClock.uptimeMillis()
        if (now - igChatsClickAt < 2000) return true   // the chats are still loading: the reels are just behind them
        if (now - igFrontAt > 4000 || lt.stillhome.core.SocialTimer.running(pkg)) return false
        val tab = (if (pkg == Detectors.IG) root?.findAccessibilityNodeInfosByViewId("${Detectors.IG}:id/direct_tab")?.firstOrNull()
                   else snapChatTab(root)) ?: return false
        igFrontAt = 0
        var n: android.view.accessibility.AccessibilityNodeInfo? = tab
        while (n != null && !n.isClickable) n = n.parent
        if (n?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) != true) return false
        igChatsClickAt = now
        main.postDelayed({ recheck() }, 2100)
        return true
    }
    /** Snapchat's bottom bar has no view ids: the chat icon is the one left of "Camera". */
    private fun snapChatTab(root: android.view.accessibility.AccessibilityNodeInfo?) = snapTab(root, -1)
    /** A Snapchat bottom bar item by its place next to "Camera": Map -2, Chat -1, Camera 0, Stories +1. */
    private fun snapTab(root: android.view.accessibility.AccessibilityNodeInfo?, offset: Int): android.view.accessibility.AccessibilityNodeInfo? {
        val cam = root?.findAccessibilityNodeInfosByText("Camera")?.firstOrNull { it.contentDescription?.toString() == "Camera" } ?: return null
        val p = cam.parent ?: return null
        val i = (0 until p.childCount).firstOrNull { p.getChild(it) == cam } ?: return null
        return if (i + offset in 0 until p.childCount) p.getChild(i + offset) else null
    }

    // ---------- Cancel on the reels picker: back to the page before the reels ----------
    private val lastFree = HashMap<String, String>()
    private var stepBackPkg = ""
    private var stepBackUntil = 0L
    private var stepBackAt = 0L
    private fun noteFree(pkg: String, screen: Screen, snap: Snapshot?) {
        if (!Detectors.chatsFree(pkg)) return
        if (pkg == stepBackPkg) stepBackUntil = 0   // made it back
        lastFree[pkg] = if (pkg == Detectors.IG) snap?.selectedTab ?: lastFree[pkg] ?: "feed_tab" else screen.name
    }
    /** Called from the picker's Cancel: reopen the app; [stepBack] then leaves the reels for the last free page. */
    fun backFromReels(pkg: String) = main.post {
        stepBackPkg = pkg; stepBackUntil = SystemClock.uptimeMillis() + 5000; stepBackAt = 0
        igFrontAt = 0   // not a fresh open: no jump to the chats
        packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    private fun stepBack(pkg: String, root: android.view.accessibility.AccessibilityNodeInfo?, snap: Snapshot?): Boolean {
        val t = SystemClock.uptimeMillis()
        if (pkg != stepBackPkg || t > stepBackUntil) return false
        if (t - stepBackAt < 700) return true   // the last tap is still moving the page
        stepBackAt = t
        val node = when {
            pkg == Detectors.IG && snap?.selectedTab == "clips_tab" ->   // the Reels tab: tap the tab he came from
                root?.findAccessibilityNodeInfosByViewId("${Detectors.IG}:id/${lastFree[pkg]?.takeIf { it.endsWith("_tab") && it != "clips_tab" } ?: "feed_tab"}")?.firstOrNull()
            pkg == Detectors.SNAP -> snapTab(root, when (lastFree[pkg]) {
                "Map" -> -2; "Chats", "Chat thread", "Snap from a friend", "Friend profile" -> -1; "Stories", "Story viewer" -> 1; else -> 0 })
            else -> null   // a reel opened over a page (profile, feed): Back closes it
        }
        var n = node
        while (n != null && !n.isClickable) n = n.parent
        if (n?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) != true) performGlobalAction(GLOBAL_ACTION_BACK)
        main.postDelayed({ recheck() }, 800)
        return true
    }

    private fun setFg(f: Fg) {
        val first = fg?.pkg != f.pkg
        fg = f
        if (Gray.enabledFor(f.pkg)) Gray.set(this, true, force = first) else Gray.set(this, false)
    }

    private fun leaveGated() {
        unknownSince = 0
        if (fg != null) { fg = null; Gray.set(this, false) }
    }

    private fun enforce(d: Decision, target: String, pkg: String, cat: String) {
        val now = SystemClock.uptimeMillis()
        if (target == lastEnforceTarget && now - lastEnforce < 1500) return   // one Gate per open, not per event
        lastEnforce = now; lastEnforceTarget = target
        leaveGated()
        val i = Intent(this, GateActivity::class.java)
            .putExtra("target", target).putExtra("pkg", pkg).putExtra("cat", cat)
        if (d is Decision.Locked) i.putExtra("mode", "lock").putExtra("why", d.why).putExtra("until", d.until)
        else i.putExtra("mode", "gate")
        goHomeThen(i)
        // Slow starters (Discord) can finish opening on top of the lock: look again once the 1.5 s dedupe is over.
        main.postDelayed({ recheck() }, 1700)
    }

    /** Called by GuardService when a session ends while its app is in front. */
    fun timesUp(target: String, pkg: String, sessionId: Long) {
        main.post {
            lastPip = 0; checkPip()
            // Only throw you out if you're still on the timed screen (e.g. Spotlight), not in Snapchat chats.
            if (fg?.target != target || fg?.screen?.kind == Kind.FREE) return@post
            leaveGated()
            goHomeThen(Intent(this, GateActivity::class.java).putExtra("mode", "timesup")
                .putExtra("target", target).putExtra("pkg", pkg).putExtra("session", sessionId))
        }
    }

    /**
     * Go Home, then show [i] on top. Done through our own home screen (it is the launcher):
     * HyperOS runs GLOBAL_ACTION_HOME asynchronously, so "Home then start the Gate" raced and the
     * Home transition could land on top of the Gate. MainActivity opens [i] once it is in front.
     */
    private fun goHomeThen(i: Intent) {
        val home = Intent(this, MainActivity::class.java)
            // NO_USER_ACTION: the gated app gets no onUserLeaveHint, so it can't auto-enter picture-in-picture.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            .putExtra(MainActivity.EXTRA_NEXT, i)
        try { startActivity(home) } catch (_: Exception) {
            performGlobalAction(GLOBAL_ACTION_HOME)
            main.postDelayed({ try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {} }, 600)
        }
    }

    // ---------- picture-in-picture ----------
    private var lastPip = 0L

    /** Also called by GuardService when a session ends or focus starts. */
    fun checkPip() {
        val pip = try { windows.firstOrNull { it.isInPictureInPictureMode } } catch (_: Exception) { null } ?: return
        val pkg = pipPackage(pip)
        android.util.Log.d("StillPip", "pip window title=${pip.title} pkg=$pkg")
        if (pkg == null) return
        // blocked hours close ANY non-allowed PiP (even with the guard paused, like the rest of blocked hours)
        if (pkg == Cats.CHROME) { if (lt.stillhome.core.BlockHours.blockedNow(this, pkg) == null && !chromePipLocked()) return }
        else if (lt.stillhome.core.BlockHours.blockedNow(this, pkg) == null &&
            !(lt.stillhome.core.SocialTimer.applies(pkg) && lt.stillhome.core.SocialTimer.cooldown(pkg) != null)) {
            if (Guard.paused()) return
            if (!Cats.gatedAtLaunch(this, pkg)) return   // reels-only / chats-free apps keep their PiP
            val allowed = Guard.openSessions().any { it.pkg == pkg && Clock.now() < it.plannedEnd } && !Guard.focusActive()
            if (allowed) return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastPip < 2500) return
        lastPip = now
        closePip(pip)
    }

    /**
     * Chrome PiP: we can't tell which site it shows, so close it while any recent chrome: site is
     * in its cooldown (also the Social one), unless a site session is still running. Cooldowns hold with the blocker off.
     */
    private fun chromePipLocked(): Boolean {
        val now = Clock.now()
        val sites = lt.stillhome.App.db.dao().sessionsSince(now - 24 * 3600_000L)
            .map { it.target }.filter { it.startsWith("chrome:") }.distinct()
        val social = lt.stillhome.core.SocialTimer.cooldown(now) != null
        return sites.any { t -> Guard.appCooldownUntil(t, now) != null ||
            (social && Guard.cooldownKey(t).let { it != t && lt.stillhome.core.SocialTimer.applies(it) }) }
    }

    /**
     * Dismiss a PiP window. HyperOS's PiP menu ignores injected taps and drag-to-dismiss, so instead:
     * bring the app back to full screen (its launch intent re-opens the pinned task); the normal
     * enforcement then sees a gated app without a session and sends it to the Gate. Because Home is
     * started with FLAG_ACTIVITY_NO_USER_ACTION, the app gets no "user leave" and can't re-enter PiP.
     */
    /** HyperOS gives PiP windows no root node; the window title is the app's label then. */
    private fun pipPackage(w: AccessibilityWindowInfo): String? =
        w.root?.packageName?.toString() ?: w.title?.toString()?.let { t -> lt.stillhome.core.Apps.all(this).firstOrNull { it.label == t }?.pkg }

    private fun closePip(w: AccessibilityWindowInfo) {
        val pkg = pipPackage(w) ?: return
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) } catch (_: Exception) {}
        lastEnforceTarget = ""   // make sure the following enforcement isn't debounced
        Guard.log("pip", "closed PiP of $pkg")
    }

    private fun toast(s: String) = main.post { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
}
