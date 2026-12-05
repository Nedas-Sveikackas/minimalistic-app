package lt.stillhome.cards

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.Location
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import lt.stillhome.App
import lt.stillhome.core.Clock
import lt.stillhome.data.Store
import lt.stillhome.service.GuardService
import org.json.JSONArray

data class StoreLoc(val brand: String, val name: String, val lat: Double, val lon: Double)

/**
 * Store geofences (section 11). Store locations come from the bundled OpenStreetMap export
 * (assets/stores.json, refreshed on the PC with tools/fetch_stores.py) plus places saved by hand.
 * Location is only ever handed to Play Services' on-device geofencing; nothing is uploaded by us.
 */
object Geo {
    private const val MOVE_ID = "move"
    private const val MAX = 90           // leave room for the "move" fence (limit is 100 per app)
    private const val NEAR = 1500f       // fallback polls only this close to a carded store
    private const val CLOSE = 300f       // HIGH accuracy inside this; leaving it ends a visit
    private const val INSIDE = 100f
    private const val VISIT_MS = 2 * 3600_000L
    private var assetStores: List<StoreLoc>? = null
    private var pollAt = 0L
    @Volatile private var needFix = false   // fences registered without a location

    fun stores(ctx: Context): List<StoreLoc> {
        val base = assetStores ?: run {
            val json = ctx.assets.open("stores.json").bufferedReader().readText()
            val a = JSONArray(json)
            List(a.length()) { i -> a.getJSONObject(i).let { StoreLoc(it.getString("b"), it.getString("n"), it.getDouble("lat"), it.getDouble("lon")) } }
                .also { assetStores = it }
        }
        return base + App.db.dao().places().map { StoreLoc(it.brand, "${it.brand} (saved)", it.lat, it.lon) }
    }

    fun brands(ctx: Context) = stores(ctx).map { it.brand }.distinct().sortedBy { it.lowercase() }

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)   // must be mutable: Play Services fills in the event

    /** Re-register the <=90 nearest stores whose brand has a card, plus a 3 km "moved away" fence. */
    @SuppressLint("MissingPermission")
    fun refresh(ctx: Context) {
        if (!hasPermission(ctx)) return
        val c = ctx.applicationContext
        Thread {
            try {
                val brands = App.db.dao().cards().map { it.brand }.toSet()
                val client = LocationServices.getGeofencingClient(c)
                client.removeGeofences(pendingIntent(c))
                if (brands.isEmpty()) return@Thread
                val fused = LocationServices.getFusedLocationProviderClient(c)
                // no fix: fall back to the last known one, else retry on the next poll that has a fix
                fun withLast() { fused.lastLocation.addOnSuccessListener { l -> needFix = l == null; register(c, brands, l) }
                    .addOnFailureListener { needFix = true; register(c, brands, null) } }
                fused.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                    .addOnSuccessListener { loc -> if (loc != null) { needFix = false; register(c, brands, loc) } else withLast() }
                    .addOnFailureListener { withLast() }
            } catch (e: Exception) { Log.w("Geo", "refresh", e) }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun register(c: Context, brands: Set<String>, loc: Location?) {
        val list = stores(c).filter { it.brand in brands }
            .sortedBy { s -> loc?.let { dist(it.latitude, it.longitude, s.lat, s.lon) } ?: 0f }
            .take(MAX)
        val fences = list.mapIndexed { i, s ->
            // Stable id (position, not list index) so a refresh while inside the store still matches on exit.
            Geofence.Builder().setRequestId(fenceId(s))
                .setCircularRegion(s.lat, s.lon, 100f)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setLoiteringDelay(60_000)
                .setExpirationDuration(Geofence.NEVER_EXPIRE).build()
        }.toMutableList()
        if (loc != null) fences += Geofence.Builder().setRequestId(MOVE_ID)
            .setCircularRegion(loc.latitude, loc.longitude, 3000f)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT).setExpirationDuration(Geofence.NEVER_EXPIRE).build()
        if (fences.isEmpty()) return
        val req = GeofencingRequest.Builder().setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_DWELL).addGeofences(fences).build()
        LocationServices.getGeofencingClient(c).addGeofences(req, pendingIntent(c))
            .addOnFailureListener { Log.w("Geo", "addGeofences failed", it) }
    }

    fun fenceId(s: StoreLoc) = "s:${"%.5f_%.5f".format(java.util.Locale.ROOT, s.lat, s.lon)}:${s.brand}:${s.name}"

    private fun nearest(c: Context, brands: Set<String>, loc: Location) = stores(c).filter { it.brand in brands }
        .map { it to dist(loc.latitude, loc.longitude, it.lat, it.lon) }.minByOrNull { it.second }

    /**
     * HyperOS drops or delays geofences: every 3 min (GuardService tick) check the last known location, and only
     * within ~1.5 km of a carded store ask for a fresh fix. Inside ~100 m = the same arrival path as the fence.
     */
    @SuppressLint("MissingPermission")
    fun poll(ctx: Context) {
        val now = Clock.now()
        if (now - pollAt < 175_000L || !hasPermission(ctx)) return
        pollAt = now
        val c = ctx.applicationContext
        val brands = App.db.dao().cards().map { it.brand }.toSet()
        if (brands.isEmpty()) return
        try {
            val fused = LocationServices.getFusedLocationProviderClient(c)
            fused.lastLocation.addOnSuccessListener { last ->
                if (last == null) return@addOnSuccessListener
                if (needFix) { needFix = false; refresh(c) }
                checkLeft(c, last)
                val d = nearest(c, brands, last)?.second ?: return@addOnSuccessListener
                if (d > NEAR) return@addOnSuccessListener
                val prio = if (d < CLOSE) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
                fused.getCurrentLocation(prio, null).addOnSuccessListener { loc ->
                    if (loc == null) return@addOnSuccessListener
                    checkLeft(c, loc)
                    val (s, ds) = nearest(c, brands, loc) ?: return@addOnSuccessListener
                    if (loc.accuracy <= 150f && ds - minOf(loc.accuracy, 50f) <= INSIDE) enter(c, s.brand, s.name, fenceId(s))
                }
            }
        } catch (e: Exception) { Log.w("Geo", "poll", e) }
    }

    /** A fresh fix ~300 m from the visited store ends the visit, so the next arrival pings again. */
    private fun checkLeft(c: Context, loc: Location) {
        val lat = Store.get("visit.lat")?.toDoubleOrNull() ?: return
        val lon = Store.get("visit.lon")?.toDoubleOrNull() ?: return
        if (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 300_000_000_000L) return   // stale: proves nothing
        if (dist(loc.latitude, loc.longitude, lat, lon) - loc.accuracy < CLOSE) return
        Store.setAll(mapOf("visit.brand" to null, "visit.lat" to null, "visit.lon" to null, "visit.at" to null))
        if (Store.get("inStoreCard") != null) leaveStore(c)   // its exit fence never came
    }

    private fun dist(a: Double, b: Double, c: Double, d: Double) = FloatArray(1).also { Location.distanceBetween(a, b, c, d, it) }[0]

    /** Called when a store fence fires or the 3-min fallback finds you inside one. */
    fun enter(ctx: Context, brand: String, name: String, fenceId: String) {
        val card = App.db.dao().cards().firstOrNull { it.brand == brand } ?: return
        val now = Clock.now()
        // A visit older than 3 h is over even if its exit got lost.
        val already = Store.get("inStoreBrand") == brand && now - Store.long("inStoreAt", 0) < 3 * 3600_000L
        // One ping per visit for fence + fallback together; a new visit needs ~300 m away (checkLeft) or 2 h.
        val seen = Store.get("visit.brand") == brand && now - Store.long("visit.at", 0) < VISIT_MS
        val m = mutableMapOf<String, String?>("inStoreCard" to card.id.toString(), "inStoreBrand" to brand, "inStoreName" to name,
            "inStoreFence" to fenceId, "inStoreAt" to (if (already) Store.get("inStoreAt") else now.toString()))
        if (!seen) {
            val ll = fenceId.split(":", limit = 3).getOrNull(1)?.split("_")
            m += mapOf("visit.brand" to brand, "visit.lat" to ll?.getOrNull(0), "visit.lon" to ll?.getOrNull(1))
        }
        Store.setAll(m)
        if (!seen) Store.setDurable("visit.at", now.toString())   // receiver process may die right after
        GuardService.refresh(ctx)
        if (!seen) CardOpen.notifyArrival(ctx, card, name.removeSuffix(" (saved)"))
    }

    fun exit(ctx: Context, fenceId: String) {
        if (Store.get("inStoreFence") != fenceId) return
        leaveStore(ctx)
    }

    /** Once a minute: a visit older than 3 h, or no location permission, ends it (its exit may never come). */
    fun expireStore(ctx: Context) {
        if (Store.get("inStoreCard") == null) return
        if (!hasPermission(ctx) || Clock.now() - Store.long("inStoreAt", 0) > 3 * 3600_000L) leaveStore(ctx)
    }

    /** Forget the current store visit: home button, notification card action and arrival heads-up all go. */
    fun leaveStore(ctx: Context) {
        Store.setAll(mapOf("inStoreCard" to null, "inStoreBrand" to null, "inStoreName" to null, "inStoreFence" to null, "inStoreAt" to null))
        GuardService.refresh(ctx)
        CardOpen.clearArrival(ctx)
    }
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) return
        for (f in ev.triggeringGeofences.orEmpty()) {
            if (f.requestId == "move") { Geo.refresh(ctx); continue }   // significant move: re-pick nearest stores
            val parts = f.requestId.split(":", limit = 4)   // s:<i>:<brand>:<name>
            if (parts.size < 4) continue
            when (ev.geofenceTransition) {
                Geofence.GEOFENCE_TRANSITION_DWELL, Geofence.GEOFENCE_TRANSITION_ENTER -> Geo.enter(ctx, parts[2], parts[3], f.requestId)
                Geofence.GEOFENCE_TRANSITION_EXIT -> Geo.exit(ctx, f.requestId)
            }
        }
    }
}

object Barcodes {
    /** Guess the format of a typed number (scanned cards keep the format the scanner reported). */
    fun guess(number: String): String {
        val digits = number.all { it.isDigit() }
        return when {
            digits && number.length == 13 && eanOk(number) -> "EAN_13"
            digits && number.length == 8 && eanOk(number) -> "EAN_8"
            digits && number.length == 12 -> "UPC_A"
            else -> "CODE_128"
        }
    }

    private fun eanOk(n: String): Boolean {
        val d = n.map { it.digitToInt() }
        val sum = d.dropLast(1).reversed().mapIndexed { i, v -> if (i % 2 == 0) v * 3 else v }.sum()
        return (10 - sum % 10) % 10 == d.last()
    }

    fun render(number: String, format: String, w: Int, h: Int): Bitmap? = try {
        val f = BarcodeFormat.valueOf(format)
        val square = f in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.AZTEC, BarcodeFormat.DATA_MATRIX)
        val (bw, bh) = if (square) minOf(w, h).let { it to it } else w to h
        val m = MultiFormatWriter().encode(number, f, bw, bh, mapOf(EncodeHintType.MARGIN to 2))
        Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888).apply {
            for (x in 0 until m.width) for (y in 0 until m.height) setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
    } catch (e: Exception) {
        // e.g. an EAN-13 typed with a wrong check digit: show it as Code 128 rather than nothing.
        Log.w("Barcodes", "render $format failed, trying CODE_128", e)
        if (format != "CODE_128") render(number, "CODE_128", w, h) else null
    }
}
