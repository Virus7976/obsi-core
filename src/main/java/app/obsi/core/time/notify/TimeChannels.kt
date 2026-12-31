package app.obsi.core.time.notify

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * ObsiTime's four notification channels (design §5.1). Each can be turned off in the phone's settings, and the
 * app's Settings links straight to each one. Silence is set here, on the channel, so nothing in the app can
 * make a reflection buzz.
 */
object TimeChannels {
    const val RUNNING = "running"
    const val REFLECT = "reflect"
    const val NUDGE = "nudge"
    const val EVENING = "evening"
    private const val GROUP = "time"
    /** The reminder channels that may pass Do Not Disturb once ObsiTime has DND access. Never the running timer. */
    val PASS_DND = setOf(REFLECT, NUDGE, EVENING)

    /** Makes the channels (cheap when they exist). Call before posting. */
    fun ensure(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.createNotificationChannelGroup(NotificationChannelGroup(GROUP, "Time")) }
        // With Do Not Disturb access (the user turns ObsiTime on in the phone's DND access page), Android lets an app
        // set "Override Do Not Disturb" on its channels, as long as the user has not changed that channel by hand.
        // Without access the flag is ignored, so this never fights the user's own choice.
        val dnd = runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)
        fun ch(id: String, name: String, about: String, importance: Int, silent: Boolean) =
            NotificationChannel(id, name, importance).apply {
                description = about
                group = GROUP
                setShowBadge(false)
                if (silent) { setSound(null, null); enableVibration(false) }
                if (dnd && id in PASS_DND) setBypassDnd(true)
            }
        nm.createNotificationChannels(
            listOf(
                // Live Updates need a channel above MIN. LOW is silent and has no heads-up.
                ch(RUNNING, "Running", "What you are tracking now, with Stop, Switch and Note.", NotificationManager.IMPORTANCE_LOW, true),
                ch(REFLECT, "How was it", "After you stop: Bad, OK or Good, then a note.", NotificationManager.IMPORTANCE_DEFAULT, true),
                ch(NUDGE, "Not tracking", "When nothing has been tracked for a while.", NotificationManager.IMPORTANCE_DEFAULT, false),
                ch(EVENING, "Evening check", "One notice in the evening: how the day went and what is next.", NotificationManager.IMPORTANCE_DEFAULT, false),
            ),
        )
    }

    /** True when the channel is on (and notifications for the app are on). */
    fun isOn(context: Context, id: String): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        return (nm.getNotificationChannel(id)?.importance ?: NotificationManager.IMPORTANCE_DEFAULT) != NotificationManager.IMPORTANCE_NONE
    }

    /** Opens the phone's page for one channel. */
    fun openChannel(context: Context, id: String) {
        val i = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    /** True when Android may show the running notification as a Live Update (Android 16 and newer). */
    fun canPromote(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
    }

    /** Opens the phone's Live Updates switch for this app (Android 16). */
    fun openPromotion(context: Context) {
        val i = Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS")
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }
}
