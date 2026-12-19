package app.obsi.core.data

import android.content.Context

/**
 * What the phone's network costs. Big downloads (lessons saved for offline, speech models, updates) can be
 * kept to Wi-Fi with a "Wi-Fi only" setting: they check [paysForData] before they start.
 */
object Network {
    /** True on mobile data, or on a Wi-Fi the phone marks as metered (a hotspot). False with no network too. */
    fun paysForData(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        cm.activeNetwork ?: return false
        cm.isActiveNetworkMetered
    }.getOrDefault(false)

    /** The words when a download waits for Wi-Fi. [where] names the setting that turns it off. */
    fun waitsForWifi(where: String): String = "On mobile data, so it waits for Wi-Fi. To use mobile data too, turn off Wi-Fi only in $where."
}
