package app.obsi.core.link

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Whether web links (like youtube.com) open in this app. Since Android 12 an app that does not own a site
 * only opens its links after you turn them on in the system's "Open by default" page.
 */
object OpenByDefault {
    /** True when you can turn it on in system settings: Android 12 and later. Before that, the phone asks. */
    val needed: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /**
     * How many of this app's web addresses are on, and how many it has. Null before Android 12, or when the
     * phone does not say.
     */
    fun state(context: Context): Pair<Int, Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val dvm = context.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java) ?: return null
            val user = dvm.getDomainVerificationUserState(context.packageName) ?: return null
            if (!user.isLinkHandlingAllowed) return 0 to user.hostToStateMap.size
            val map = user.hostToStateMap
            val on = map.values.count {
                it == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_SELECTED ||
                    it == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_VERIFIED
            }
            on to map.size
        }.getOrNull()
    }

    /** One short line for a settings row: "On", "Off" or "2 of 4 on". */
    fun label(context: Context): String {
        val (on, of) = state(context) ?: return if (needed) "Tap to set" else "Your phone asks which app to use"
        return when {
            of == 0 -> "Tap to set"
            on == 0 -> "Off"
            on >= of -> "On"
            else -> "$on of $of on"
        }
    }

    /** Opens the system page where you turn them on, or the app's info page on a phone without one. */
    fun open(context: Context) {
        val pkg = Uri.parse("package:${context.packageName}")
        val ask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, pkg)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val ok = runCatching { context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!ok) runCatching {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
