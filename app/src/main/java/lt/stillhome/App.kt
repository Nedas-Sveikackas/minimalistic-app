package lt.stillhome

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import lt.stillhome.data.AppDb
import lt.stillhome.data.Store
import lt.stillhome.service.GuardService

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        Store.init(this)
        db = AppDb.get(this)
        createChannels()
        // One-off (2026-11-06): the emergency pass got used up while testing it, give today's back once.
        if (Store.get("essayPassRefund1") == null) Store.setAll(mapOf("essayPassDay" to null, "essayPassUntil" to null, "essayPassRefund1" to "1"))
        // One-off (2026-11-12): Hevy + Google were on the hidden list, so search couldn't find them. Bring them back once.
        if (Store.get("unhideHevyGoogle1") == null) {
            Store.setAll(mapOf("hiddenApps" to (Store.list("hiddenApps") - "com.hevy" - "com.google.android.googlequicksearchbox").joinToString("\n"),
                "unhideHevyGoogle1" to "1"))
        }
        // One-off: adds a weekend morning block (05:00-11:00) once
        if (Store.get("weekendAm1") == null) {
            lt.stillhome.core.BlockHours.add(lt.stillhome.core.Window(setOf(6, 7), 5 * 60, 11 * 60))
            Store.set("weekendAm1", "1")
        }
        lt.stillhome.service.Pending.migrate()   // old system allowed several pending changes: keep the newest
        GuardService.start(this)
        lt.stillhome.core.ScreenTimeWorker.schedule(this)   // daily screen-time snapshot (events only last ~a week)
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        try { nm.deleteNotificationChannel("guard") } catch (_: Exception) {}   // old id got raised to urgent on HyperOS and popped up on every update
        nm.createNotificationChannel(NotificationChannel(CH_GUARD, "Status (lock screen)", NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Session warnings", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_PING, "Allowed notifications", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_DIGEST, "Digest", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null); setShowBadge(true)
        })
        // "Still want this change?" 1 h after a loosening request (Apply / Cancel buttons).
        nm.createNotificationChannel(NotificationChannel(CH_PENDING, "Waiting changes", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
    }

    companion object {
        lateinit var app: App; private set
        lateinit var db: AppDb; private set
        const val CH_GUARD = "status"
        const val CH_ALERT = "alert"
        const val CH_PING = "ping"
        const val CH_DIGEST = "digest"
        const val CH_PENDING = "pending"
    }
}
