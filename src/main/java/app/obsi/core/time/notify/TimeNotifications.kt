package app.obsi.core.time.notify

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.LocusId
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import app.obsi.core.time.Day
import app.obsi.core.time.DayEntry
import app.obsi.core.time.TimeDates
import app.obsi.core.time.TimePaths

/**
 * Where the notifications send their taps. The app names its own classes, so this file has no app in it and can
 * move onto a shared notification kit later.
 */
class TimeTargets(
    /** The receiver for [TimeActions] (Stop, Rate, Note, Day off, the alarms). */
    val receiver: Class<out BroadcastReceiver>,
    /** The app's main screen. Takes [TimeLinks] extras. */
    val main: Class<out Activity>,
    /** The path picker over whatever is on screen (Switch, Pick…). */
    val picker: Class<out Activity>,
    /** The small card that listens for a spoken note. */
    val speak: Class<out Activity>,
    /** The monochrome small icon. */
    val smallIcon: Int,
)

/** Extras the main screen reads to open the exact place a notification is about. */
object TimeLinks {
    const val EXTRA_OPEN = "open"
    const val OPEN_TODAY = "today"
    const val OPEN_ENTRY = "entry"
    const val OPEN_GAPS = "gaps"
    const val EXTRA_DATE = "date"
    const val EXTRA_ENTRY = "entry_id"
}

/** What the running notification shows. */
data class RunningCard(
    val entry: DayEntry,
    /** When it started, ms since 1970. */
    val startMs: Long,
    /** Minutes tracked today, the running one included. */
    val todayTotal: Int,
    /** Recent paths: quick picks for a typed Switch on a watch. */
    val recents: List<String>,
    /** "#4c7bd9" or "" (the app's accent). */
    val colour: String,
)

/**
 * ObsiTime's notifications, exactly as design §5.2: Running (ongoing, chronometer, a Live Update on Android 16),
 * How was it (Bad · OK · Good, then Speak · Type), Not tracking, and the evening check. All standard styles, no
 * custom layouts (a Live Update rule), no foreground service: the chronometer ticks by itself and the app sleeps.
 */
object TimeNotifications {
    const val RUNNING_ID = 0x7100
    const val NUDGE_ID = 0x7101
    const val EVENING_ID = 0x7102
    private const val REFLECT_TIMEOUT = 10 * 60_000L
    private const val NOTE_TIMEOUT = 2 * 60_000L
    private const val NUDGE_TIMEOUT = 30 * 60_000L
    private const val IMMUTABLE = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun nm(context: Context) = context.getSystemService(NotificationManager::class.java)

    /** The app's accent: the phone's Material You colour on Android 12+, else ObsiTime's blue. */
    fun accent(context: Context): Int =
        if (Build.VERSION.SDK_INT >= 31) runCatching { context.getColor(android.R.color.system_accent1_600) }.getOrDefault(0xFF4C7BD9.toInt())
        else 0xFF4C7BD9.toInt()

    private fun base(context: Context, t: TimeTargets, channel: String): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(t.smallIcon)
            .setColor(accent(context))

    /** A broadcast to the receiver. Request codes keep each button's PendingIntent its own. */
    private fun broadcast(context: Context, t: TimeTargets, code: Int, action: String, mutable: Boolean = false, extras: Bundle.() -> Unit = {}): PendingIntent {
        val i = Intent(context, t.receiver).setAction(action).putExtras(Bundle().apply(extras))
        val flags = if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE else IMMUTABLE
        return PendingIntent.getBroadcast(context, code, i, flags)
    }

    /** Opens one of the app's screens straight from a notification (no trampoline, as Android 12 asks). */
    fun activity(context: Context, cls: Class<out Activity>, code: Int, extras: Bundle.() -> Unit = {}): PendingIntent {
        val i = Intent(context, cls).putExtras(Bundle().apply(extras))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, code, i, IMMUTABLE)
    }

    /** A button. [icon] 0 = text only (phones show only the label in the shade anyway). */
    private fun action(icon: Int, label: String, pi: PendingIntent) =
        Notification.Action.Builder(if (icon == 0) null else Icon.createWithResource("android", icon), label, pi)

    // ------------------------------------------------------------ Running

    /**
     * Posts (or updates) the running notification. [private] hides the path on the lock screen.
     * Returns false when notifications are off, so the caller knows nothing shows.
     */
    fun running(context: Context, t: TimeTargets, c: RunningCard, private: Boolean): Boolean {
        TimeChannels.ensure(context)
        val nm = nm(context) ?: return false
        if (!nm.areNotificationsEnabled()) return false
        val e = c.entry
        val open = activity(context, t.main, 9100) {
            putString(TimeLinks.EXTRA_OPEN, TimeLinks.OPEN_TODAY)
            putString(TimeLinks.EXTRA_DATE, e.date)
        }
        val stop = broadcast(context, t, 9101, TimeActions.STOP)
        val switch = activity(context, t.picker, 9102) { putString(TimeActions.EXTRA_FROM, "notification") }
        val typedSwitch = RemoteInput.Builder(TimeActions.KEY_TEXT).setLabel("Path").apply {
            if (c.recents.isNotEmpty()) setChoices(c.recents.take(5).toTypedArray())
        }.build()
        val note = RemoteInput.Builder(TimeActions.KEY_TEXT).setLabel("What are you doing?").build()
        val notePi = broadcast(context, t, 9103, TimeActions.NOTE, mutable = true) {
            putString(TimeActions.EXTRA_DATE, e.date)
            putString(TimeActions.EXTRA_ID, e.id)
        }
        // Switch opens the picker on the phone; on a watch (where an activity cannot open) it takes a typed path.
        val switchWear = broadcast(context, t, 9104, TimeActions.SWITCH_TYPED, mutable = true)
        val b = base(context, t, TimeChannels.RUNNING)
            .setContentTitle(e.shown)
            .setContentText(TimeActions.runningLine(e, c.todayTotal))
            .setSubText(null)
            .setWhen(c.startMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(if (Build.VERSION.SDK_INT >= 31) "stopwatch" else Notification.CATEGORY_STATUS)
            .setVisibility(if (private) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setDeleteIntent(broadcast(context, t, 9105, TimeActions.DISMISSED))
            .addAction(action(android.R.drawable.ic_media_pause, "Stop", stop).build())
            .addAction(
                action(android.R.drawable.ic_menu_rotate, "Switch", switch).build(),
            )
            .addAction(
                action(android.R.drawable.ic_menu_edit, "Note", notePi)
                    .addRemoteInput(note)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
            // A watch shows only these when any are set: the same three, with Switch taking a typed path.
            .extend(
                Notification.WearableExtender()
                    .addAction(action(android.R.drawable.ic_media_pause, "Stop", stop).build())
                    .addAction(action(android.R.drawable.ic_menu_rotate, "Switch", switchWear).addRemoteInput(typedSwitch).build())
                    .addAction(action(android.R.drawable.ic_menu_edit, "Note", notePi).addRemoteInput(note).build()),
            )
        if (private) b.setPublicVersion(
            base(context, t, TimeChannels.RUNNING).setContentTitle("Tracking").setWhen(c.startMs).setShowWhen(true).setUsesChronometer(true).build(),
        )
        if (Build.VERSION.SDK_INT >= 29) b.setLocusId(LocusId("path:" + TimePaths.keyOf(e.shown)))
        b.setShortcutId("path:" + TimePaths.keyOf(e.shown))
        // Android 16 Live Update: the status-bar chip with the ticking time, the top of the shade and lock screen.
        // The shared kit sets the extras Android reads, so this builds on every SDK.
        b.addExtras(android.os.Bundle().apply {
            putBoolean(app.obsi.core.notify.NoticeRules.EXTRA_PROMOTE, true)
            TimeActions.chipText(e.shown)?.let { putString(app.obsi.core.notify.NoticeRules.EXTRA_CHIP, it.take(app.obsi.core.notify.NoticeRules.CHIP_MAX)) }
        })
        return runCatching { nm.notify(RUNNING_ID, b.build()); true }.getOrDefault(false)
    }

    fun cancelRunning(context: Context) { nm(context)?.cancel(RUNNING_ID) }

    // ------------------------------------------------------------ How was it

    /** "School/Math · 58m · How was it?" with Bad · OK · Good. Silent, gone after 10 minutes. */
    fun reflect(context: Context, t: TimeTargets, ended: DayEntry, private: Boolean) {
        TimeChannels.ensure(context)
        val nm = nm(context) ?: return
        val id = TimeActions.idFor(ended.date, ended.id)
        fun rate(code: Int, r: Int) = broadcast(context, t, id * 4 + code, TimeActions.RATE) {
            putString(TimeActions.EXTRA_DATE, ended.date)
            putString(TimeActions.EXTRA_ID, ended.id)
            putString(TimeActions.EXTRA_RATING, r.toString())
        }
        val b = base(context, t, TimeChannels.REFLECT)
            .setContentTitle(TimeActions.reflectTitle(ended.shown, ended.min))
            .setContentText("How was it?")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(if (private) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(REFLECT_TIMEOUT)
            .setContentIntent(entryLink(context, t, ended.date, ended.id, id))
            .addAction(action(0, "Bad", rate(1, TimeActions.BAD)).build())
            .addAction(action(0, "OK", rate(2, TimeActions.OK)).build())
            .addAction(action(0, "Good", rate(3, TimeActions.GOOD)).build())
        runCatching { nm.notify(id, b.build()) }
    }

    /** In place of the reflection: "Saved ★5 · Say what you did?" with Speak · Type. Gone after 2 minutes. */
    fun askNote(context: Context, t: TimeTargets, date: String, entryId: String, rating: Int?, private: Boolean) {
        TimeChannels.ensure(context)
        val nm = nm(context) ?: return
        val id = TimeActions.idFor(date, entryId)
        val speak = activity(context, t.speak, id * 4 + 1) {
            putString(TimeActions.EXTRA_DATE, date)
            putString(TimeActions.EXTRA_ID, entryId)
        }
        val type = broadcast(context, t, id * 4 + 2, TimeActions.NOTE, mutable = true) {
            putString(TimeActions.EXTRA_DATE, date)
            putString(TimeActions.EXTRA_ID, entryId)
        }
        val b = base(context, t, TimeChannels.REFLECT)
            .setContentTitle(if (rating != null) TimeActions.savedTitle(rating) else "Say what you did?")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(if (private) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(NOTE_TIMEOUT)
            .setContentIntent(entryLink(context, t, date, entryId, id))
            .addAction(action(android.R.drawable.ic_btn_speak_now, "Speak", speak).build())
            .addAction(
                action(android.R.drawable.ic_menu_edit, "Type", type)
                    .addRemoteInput(RemoteInput.Builder(TimeActions.KEY_TEXT).setLabel("What did you do?").build())
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        runCatching { nm.notify(id, b.build()) }
    }

    /** Removes an entry's reflection card. */
    fun cancelEntry(context: Context, date: String, entryId: String) { nm(context)?.cancel(TimeActions.idFor(date, entryId)) }

    /** After a typed note: the card says it is saved and goes, so the shade never spins. */
    fun noteSaved(context: Context, t: TimeTargets, date: String, entryId: String) {
        val nm = nm(context) ?: return
        val id = TimeActions.idFor(date, entryId)
        val b = base(context, t, TimeChannels.REFLECT)
            .setContentTitle("Note saved")
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(4_000)
            .setContentIntent(entryLink(context, t, date, entryId, id))
        runCatching { nm.notify(id, b.build()) }
    }

    private fun entryLink(context: Context, t: TimeTargets, date: String, entryId: String, code: Int) =
        activity(context, t.main, code) {
            putString(TimeLinks.EXTRA_OPEN, TimeLinks.OPEN_ENTRY)
            putString(TimeLinks.EXTRA_DATE, date)
            putString(TimeLinks.EXTRA_ENTRY, entryId)
        }

    // ------------------------------------------------------------ Not tracking, evening

    /** "Nothing tracked for 20m · What are you doing?" with the two likeliest paths and Pick…. */
    fun nudge(context: Context, t: TimeTargets, minutes: Int, paths: List<String>) {
        TimeChannels.ensure(context)
        val nm = nm(context) ?: return
        val b = base(context, t, TimeChannels.NUDGE)
            .setContentTitle("Nothing tracked for ${TimeDates.duration(minutes)}")
            .setContentText("What are you doing?")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(NUDGE_TIMEOUT)
            .setContentIntent(activity(context, t.picker, 9200) { putString(TimeActions.EXTRA_FROM, "nudge") })
        paths.take(2).forEachIndexed { i, p ->
            b.addAction(action(0, TimePaths.leafOf(p).ifEmpty { p }, broadcast(context, t, 9201 + i, TimeActions.START) { putString(TimeActions.EXTRA_PATH, p) }).build())
        }
        b.addAction(action(0, "Pick…", activity(context, t.picker, 9203) { putString(TimeActions.EXTRA_FROM, "nudge") }).build())
        runCatching { nm.notify(NUDGE_ID, b.build()) }
    }

    fun cancelNudge(context: Context) { nm(context)?.cancel(NUDGE_ID) }

    /** "2h 10m not tracked today" with Fill in · Day off. */
    fun evening(context: Context, t: TimeTargets, day: Day) {
        TimeChannels.ensure(context)
        val nm = nm(context) ?: return
        val fill = activity(context, t.main, 9300) {
            putString(TimeLinks.EXTRA_OPEN, TimeLinks.OPEN_GAPS)
            putString(TimeLinks.EXTRA_DATE, day.date)
        }
        val b = base(context, t, TimeChannels.EVENING)
            .setContentTitle("${TimeDates.duration(day.untracked)} not tracked today")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(fill)
            .addAction(action(0, "Fill in", fill).build())
            .addAction(action(0, "Day off", broadcast(context, t, 9301, TimeActions.DAY_OFF)).build())
        runCatching { nm.notify(EVENING_ID, b.build()) }
    }

    fun cancelEvening(context: Context) { nm(context)?.cancel(EVENING_ID) }

    /** The text typed into a notification (Note, Type, a watch's Switch), or null. */
    fun typed(intent: Intent): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TimeActions.KEY_TEXT)?.toString()
}
