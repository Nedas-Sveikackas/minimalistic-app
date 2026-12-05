package lt.stillhome.cards

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import lt.stillhome.App
import lt.stillhome.R
import lt.stillhome.data.CardRow
import lt.stillhome.data.Store
import lt.stillhome.ui.BarcodeActivity

/**
 * One place that decides how a store card opens: Google Wallet (Wallet keeps the card, we just jump to it)
 * or our own full-screen barcode. Google Wallet has no API to read cards, so "Wallet" is a per-card choice
 * kept in Store as cardWallet.<id> (no database change needed).
 */
object CardOpen {
    const val WALLET = "com.google.android.apps.walletnfcrel"
    private const val CH_CARD = "card"
    private const val NOTIF_ID = 7101

    fun walletInstalled(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage(WALLET) != null
    fun usesWallet(id: Long) = Store.bool("cardWallet.$id", false)
    fun setWallet(id: Long, on: Boolean) = Store.set("cardWallet.$id", if (on) "1" else null)

    /** Nothing to show as a barcode here (e.g. a card seeded from Google Wallet): always goes to Wallet. */
    fun walletOnly(c: CardRow) = c.number.isBlank() && c.appPkg.isEmpty()
    fun viaWallet(c: CardRow) = usesWallet(c.id) || walletOnly(c)

    /** The store's own loyalty app, when it's on the phone. Picked app on the card wins, else the known one for the brand. */
    private val BRAND_APPS = mapOf("Maxima" to "lt.maxima.aciu", "Lidl" to "com.lidl.eci.lidlplus", "IKI" to "lt.iki.app")
    fun storeApp(ctx: Context, c: CardRow): String? =
        (c.appPkg.ifEmpty { BRAND_APPS[c.brand] ?: "" }).takeIf { it.isNotEmpty() && ctx.packageManager.getLaunchIntentForPackage(it) != null }

    /** Intent that shows this card: the store's app if installed, else Wallet if chosen, else our barcode screen. */
    fun intent(ctx: Context, id: Long): Intent {
        val card = App.db.dao().card(id)
        if (card != null && storeApp(ctx, card) != null)   // trampoline: gives the 3 min checkout pass in-store, then opens the app
            return Intent(ctx, BarcodeActivity::class.java).putExtra("card", id).putExtra("app", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val toWallet = card?.let { viaWallet(it) } ?: usesWallet(id)
        val wallet = if (toWallet) ctx.packageManager.getLaunchIntentForPackage(WALLET) else null
        val i = wallet
            // Wallet-only card but Wallet is gone: send to its Play Store page instead of an empty barcode screen.
            ?: if (card != null && walletOnly(card)) Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$WALLET"))
            else Intent(ctx, BarcodeActivity::class.java).putExtra("card", id)
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun open(ctx: Context, id: Long) {
        try { ctx.startActivity(intent(ctx, id)) }   // no Play Store / app gone between check and start
        catch (_: Exception) { android.widget.Toast.makeText(ctx, "Can't open this card", android.widget.Toast.LENGTH_SHORT).show() }
    }

    /** "You're at Maxima" heads-up with a tap-to-open card. Posted once per store visit. */
    fun notifyArrival(ctx: Context, card: CardRow, storeName: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_CARD, "Store cards", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setShowBadge(false)
        })
        val pi = PendingIntent.getActivity(ctx, NOTIF_ID, intent(ctx, card.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val where = storeApp(ctx, card)?.let { "tap to open ${lt.stillhome.core.Apps.label(ctx, it)}" }
            ?: if (viaWallet(card) && walletInstalled(ctx)) "tap to open Google Wallet" else "tap for the barcode"
        val n = Notification.Builder(ctx, CH_CARD).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("You're at ${storeName.ifBlank { card.brand }}")
            .setContentText("Use your ${card.name} card · $where")
            .setContentIntent(pi).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Open card", pi).build())
            .build()
        nm.notify(NOTIF_ID, n)
    }

    private val SEED = listOf("Maxima" to "Maxima Ačiū", "Lidl" to "Lidl Plus", "Rimi" to "Mano Rimi", "IKI" to "Mano IKI", "Norfa" to "Norfa")

    /** Once: the loyalty cards he keeps in Google Wallet, as Wallet-only cards. Brands that already have a card are skipped. */
    fun seedWallet() {
        if (Store.bool("walletSeeded", false)) return
        val dao = App.db.dao(); val have = dao.cards().map { it.brand }.toSet()
        for ((brand, name) in SEED) if (brand !in have) setWallet(dao.upsertCard(CardRow(name = name, brand = brand, number = "", format = "CODE_128")), true)
        Store.setDurable("walletSeeded", "1")
    }

    fun clearArrival(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
}
