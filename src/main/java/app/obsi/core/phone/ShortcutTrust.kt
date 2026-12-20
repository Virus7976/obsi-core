package app.obsi.core.phone

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.UUID

/**
 * Tells an app's own launches (its launcher shortcuts, pinned shortcuts and widgets) from other apps' ones.
 * A shortcut that starts something (a timer, playback) needs an exported activity, because launchers start
 * shortcuts; without this check any app on the phone could start it.
 *
 * Our own intents carry a random token made once on this phone and never shown. A launch with the token, or
 * (Android 14+) one the system reports as started by this app itself (shortcuts run as the app that made them),
 * is ours. Anything else is another app's: the app decides what that may do (ObsiTime: only with Automation on).
 * Shortcuts that only open a screen need none of this.
 */
object ShortcutTrust {
    const val EXTRA_TOKEN = "obsi_token"
    private const val PREFS = "obsi_trust"
    private const val KEY = "token"

    @Volatile private var cached: String? = null

    /** This phone's token, made the first time it is asked for. [prefs] keeps an app's older store, like ObsiTime's. */
    fun token(context: Context, prefs: String = PREFS): String {
        cached?.let { return it }
        val p = context.getSharedPreferences(prefs, Context.MODE_PRIVATE)
        val t = p.getString(KEY, null) ?: UUID.randomUUID().toString().also { p.edit().putString(KEY, it).apply() }
        cached = t
        return t
    }

    /** Puts the token on one of our own intents, under [extra]. */
    fun mark(context: Context, intent: Intent, extra: String = EXTRA_TOKEN, prefs: String = PREFS): Intent =
        intent.putExtra(extra, token(context, prefs))

    /** True when [given] is this phone's token. Pure, so the rule is plain. */
    fun matches(given: String?, token: String): Boolean = !given.isNullOrEmpty() && given == token

    /** True when this launch came from this app itself (its shortcuts or widgets). */
    fun isOurs(activity: Activity, extra: String = EXTRA_TOKEN, prefs: String = PREFS): Boolean {
        val given = runCatching { activity.intent?.getStringExtra(extra) }.getOrNull()
        if (matches(given, token(activity, prefs))) return true
        if (Build.VERSION.SDK_INT >= 34) {
            val from = runCatching { activity.launchedFromPackage }.getOrNull()
            if (from == activity.packageName) return true
        }
        return false
    }

    /** Whether a launch may act: ours, or another app's while the app allows that ([othersAllowed]). */
    fun allowed(ours: Boolean, othersAllowed: Boolean): Boolean = ours || othersAllowed
}
