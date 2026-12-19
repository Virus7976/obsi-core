package app.obsi.core.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Heavy work on the phone (making many transcripts with the phone's own speech model) waits for a good
 * moment: on the charger, or with more than [MIN_LEVEL]% and battery saver off. One lesson runs at once
 * whatever the battery; this is only for a batch. Nothing polls: it wakes on the phone's own signals
 * (charger in, battery okay again, battery saver changed) or on "Run now anyway".
 */
object BatteryGate {
    const val MIN_LEVEL = 30
    /** The broadcast of the "Run now anyway" button. Sent only inside this app. */
    const val ACTION_ANYWAY = "app.obsi.core.RUN_ANYWAY"

    /** True when heavy work may run now. Pure, for the tests. */
    fun okToRun(charging: Boolean, level: Int, powerSave: Boolean): Boolean = charging || (level > MIN_LEVEL && !powerSave)

    /** The battery now: charging, percent (or -1 when not known), battery saver on. */
    fun now(context: Context): Triple<Boolean, Int, Boolean> {
        val b = runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL ||
            (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = b?.let { val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100); if (l < 0 || s <= 0) -1 else l * 100 / s } ?: -1
        val saver = runCatching { context.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true }.getOrDefault(false)
        return Triple(charging, level, saver)
    }

    /** True when heavy work may run now. A phone that does not say its level counts as fine. */
    fun ok(context: Context): Boolean {
        val (charging, level, saver) = now(context)
        return okToRun(charging, if (level < 0) 100 else level, saver)
    }

    /**
     * Returns when heavy work may run: at once when [ok], else when the phone says something changed and it
     * is ok now, or when "Run now anyway" is tapped (then true). [waiting] runs once, before it waits.
     */
    suspend fun awaitOk(context: Context, waiting: () -> Unit): Boolean {
        if (ok(context)) return false
        waiting()
        while (true) {
            val signal = CompletableDeferred<Boolean>()
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) { signal.complete(i.action == ACTION_ANYWAY) }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_BATTERY_OKAY)
                addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(ACTION_ANYWAY)
            }
            androidx.core.content.ContextCompat.registerReceiver(context, r, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            // A long wait still looks again now and then, in case a signal was missed. Hours apart, not minutes.
            val anyway = try { withTimeoutOrNull(3 * 3_600_000L) { signal.await() } ?: false } finally { runCatching { context.unregisterReceiver(r) } }
            if (anyway) return true
            if (ok(context)) return false
        }
    }

    /** The "Run now anyway" button's intent, for a notification. */
    fun anywayIntent(context: Context): android.app.PendingIntent = android.app.PendingIntent.getBroadcast(
        context, 7_411, Intent(ACTION_ANYWAY).setPackage(context.packageName),
        android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
