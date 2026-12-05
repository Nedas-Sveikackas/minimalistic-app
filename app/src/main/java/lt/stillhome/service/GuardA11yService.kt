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
                // Content changes only matter inside scoped apps (gated, Chrome, lockdown targets). Throttled for battery:
                // the cheap time check runs first, so a fast scroll costs ~2 checks a second, not one per event.
                val t = SystemClock.uptimeMillis()
                if (t - lastContentCheck < 400) return
                if (!inScope(pkg) && lt.stillhome.core.Groups.all().none { it.on && it.has(pkg) } &&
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

        // ---- blocked hours: everything but the picked essential apps (calls, keyboards, system always work) ----
        if (pkg !in imes && pkg !in launchers && !callHere(pkg))   // BlockHours.exempt covers system / messages / clock
            lt.stillhome.core.BlockHours.blockedNow(this, pkg)?.let { (why, until) -> enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }
        if (pkg !in imes && pkg !in launchers && socialTimer(pkg)) return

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
        if (Guard.timeLocked() && Lockdown.timePage(pkg, if (pkg == eventPkg) cls ?: lockClass else lockClass, snap)) {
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
        if (pkg == packageName) { leaveGated(); return }
        noteLockClass(pkg, eventPkg, cls)
        if (lockdown(pkg, eventPkg, cls, root)) return
        if (!pkg.contains("inputmethod") && pkg !in imes && pkg !in launchers && !callHere(pkg))
            lt.stillhome.core.BlockHours.blockedNow(this, pkg)?.let { (why, until) -> enforce(Decision.Locked(why, until), pkg, pkg, Cats.of(pkg)); return }
        if (socialTimer(pkg)) return
        if (!inScope(pkg)) { leaveGated(); return }
        val screen = root?.let { Detectors.classify(pkg, Snapshot(it)) }
        if (screen?.kind == Kind.FREE) { leaveGated(); return }
        val target = screen?.target ?: pkg
        Guard.appCooldownUntil(target)?.let { enforce(Decision.Locked("Cooldown", it), target, pkg, screen?.cat ?: Cats.of(pkg)); return }
        leaveGated()
    }

    /** Backup for the service ticker: look at the front app the moment a picked time runs out. */
    private val timerEnd = Runnable { recheck() }

    /**
     * Social media timer (its own switch). No time picked -> home + "how many minutes?".
     * Time ran out -> app closed + 3 min cooldown for every Social app, then the picker again.
     */
    private fun socialTimer(pkg: String): Boolean {
        val st = lt.stillhome.core.SocialTimer
        if (!st.applies(pkg)) return false
        val now = Clock.now()
        if (!Guard.paused() && (Guard.focusActive(now) || lt.stillhome.core.Groups.blockedNow(this, pkg, now) != null)) return false   // their lock shows instead
        val end = st.endsAt(pkg)
        if (end > now) {   // still has time (GuardService ends it; this is the backup)
            main.removeCallbacks(timerEnd); main.postDelayed(timerEnd, end - now + 1500)
            return false
        }
        if (end > 0) {     // ran out and the ticker hasn't handled it yet
            st.expire(pkg, now); timeUpInFront(pkg); return true
        }
        st.cooldown(now)?.let { until -> enforce(Decision.Locked("Social media cooldown", until), pkg, pkg, Cats.of(pkg)); return true }
        val t = SystemClock.uptimeMillis()
        if (pkg == lastEnforceTarget && t - lastEnforce < 1500) return true
        lastEnforce = t; lastEnforceTarget = pkg
        leaveGated()
        goHomeThen(Intent(this, GateActivity::class.java).putExtra("mode", "timer").putExtra("pkg", pkg).putExtra("target", pkg))
        return true
    }

    /** Called by GuardService the second a social timer runs out (the timer is already expired). */
    fun socialTimeUp(pkg: String) = main.post {
        if (frontPkg() == pkg) timeUpInFront(pkg) else closeInBackground(pkg)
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
        else if (lt.stillhome.core.BlockHours.blockedNow(this, pkg) == null) {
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
        if (Guard.openSessions().any { it.target.startsWith("chrome:") && now < it.plannedEnd }) return false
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
