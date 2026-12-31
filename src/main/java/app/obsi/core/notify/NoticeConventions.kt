package app.obsi.core.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import app.obsi.core.ObsiHost

/*
 * Channel and stacking conventions every Obsi app follows:
 *  - Every channel has a short plain name and one sentence on what comes in it.
 *  - [Kind.STATUS] for what only shows where things stand (a timer, a sync): LOW, silent, no badge.
 *    [Kind.REMINDER] for what the person asked to be told (a block starts, a goal is reached): DEFAULT, heard once.
 *  - Reminders share one group, and a summary joins them once two or more are showing ([NoticeStack]).
 *  - Every actionable notice has its actions on it (Start, Stop, Keep going), so nothing needs an unlock.
 */

/** A channel as the app wants it. [bypassDnd]: may pass Do Not Disturb once the app has Do Not Disturb access. */
data class ChannelSpec(val id: String, val name: String, val about: String, val kind: Kind, val bypassDnd: Boolean = false) {
    enum class Kind { STATUS, REMINDER }

    val importance: Int get() = if (kind == Kind.STATUS) NotificationManager.IMPORTANCE_LOW else NotificationManager.IMPORTANCE_DEFAULT
}

object NoticeChannels {
    /**
     * Makes or updates [specs] in the group [groupId] ([groupName]). Android keeps what the person changed
     * (sound, importance); a new name or description is applied. [retire]: old channel ids to delete.
     */
    fun ensure(context: Context, groupId: String, groupName: String, specs: List<ChannelSpec>, retire: List<String> = emptyList()) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val dnd = runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false)
        runCatching { nm.createNotificationChannelGroup(NotificationChannelGroup(groupId, groupName)) }
        runCatching {
            nm.createNotificationChannels(specs.map { s ->
                NotificationChannel(s.id, s.name, s.importance).apply {
                    description = s.about
                    group = groupId
                    setShowBadge(s.kind == ChannelSpec.Kind.REMINDER)
                    if (s.kind == ChannelSpec.Kind.STATUS) { setSound(null, null); enableVibration(false) }
                    if (dnd && s.bypassDnd) setBypassDnd(true)
                }
            })
        }
        retire.forEach { id -> runCatching { if (nm.getNotificationChannel(id) != null) nm.deleteNotificationChannel(id) } }
    }
}

/**
 * One summary over the reminders an app shows, so several stack as one group in the shade. Call [settle] after
 * posting or taking away a reminder in [group]: with two or more showing, the summary is posted (silent, the children
 * make the sound); with fewer, it goes.
 */
object NoticeStack {
    /** How many of [group]'s notices are showing, the summary not counted. Pure over (group, isSummary) pairs. */
    fun count(shown: List<Pair<String?, Boolean>>, group: String): Int = shown.count { it.first == group && !it.second }

    fun settle(context: Context, channel: String, group: String, summaryId: Int, smallIcon: Int, colour: Int, title: (Int) -> String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val shown = runCatching {
            nm.activeNotifications.map { it.notification.group to ((it.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) }
        }.getOrDefault(emptyList())
        val n = count(shown, group)
        if (n < 2) { runCatching { nm.cancel(summaryId) }; return }
        val b = Notification.Builder(context, channel)
            .setSmallIcon(smallIcon)
            .setColor(colour)
            .setContentTitle(title(n))
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
        runCatching { nm.notify(summaryId, b.build()) }
    }
}

/** A [PickMemory] in the app's own preferences (one small file, "obsi-words"). */
class PrefsPicks(context: Context) : PickMemory {
    private val prefs = context.applicationContext.getSharedPreferences("obsi-words", Context.MODE_PRIVATE)
    override fun recent(kind: String): List<Int> = VariedWords.decode(prefs.getString(kind, null))
    override fun save(kind: String, recent: List<Int>) { prefs.edit().putString(kind, VariedWords.encode(recent)).apply() }
}

/**
 * The one way an Obsi app words a notice: varied or plain as Settings › Notifications says (shared by every Obsi
 * app), never one of the last few phrasings of that kind. Keep the plain words as the caller's fallback for the rare
 * case that no phrase fits (or the picks cannot be read), and as the lock screen title.
 */
object ObsiWords {
    @Volatile private var smith: Wordsmith? = null

    /** The app's wordsmith: picks remembered in "obsi-words", the wording read from the settings on every pick. */
    fun smith(context: Context): Wordsmith = smith ?: synchronized(this) {
        smith ?: run {
            val host = context.applicationContext
            Wordsmith(PrefsPicks(host), {
                Wording.of(runCatching { (host as? ObsiHost)?.settings?.value?.noticeWording }.getOrNull())
            }).also { smith = it }
        }
    }

    /** A filled phrase of [pool] for [kind] with [vars], or null when none fits. */
    fun say(context: Context, kind: String, pool: List<Phrase>, vars: Map<String, String>): Phrase? =
        runCatching { smith(context).say(kind, pool, vars) }.getOrNull()
}

/**
 * The group every reminder of an Obsi app joins, so two or more stack under one summary ([NoticeStack]). Each app
 * is its own package, so the same key in two apps never mixes them.
 */
object ObsiReminders {
    const val GROUP = "obsi.reminders"

    /** Joins or leaves the summary after a reminder was posted or taken away. */
    fun settle(context: Context, channel: String, smallIcon: Int) {
        runCatching {
            NoticeStack.settle(context, channel, GROUP, NoticeIds.REMINDER_SUMMARY, smallIcon, ObsiNotify.accent(context)) { n ->
                NoticePools.stackTitle(n)
            }
        }
    }
}
