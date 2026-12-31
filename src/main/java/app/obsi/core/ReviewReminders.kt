package app.obsi.core

import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.NoticeRules
import app.obsi.core.notify.ObsiNotify
import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.obsi.core.data.AppSettings
import app.obsi.core.data.HighlightReviews
import java.util.Calendar

/**
 * The daily Review nudge (Settings > Review), the same in every Obsi app. The app keeps its own small
 * receiver (named in its manifest) and calls [schedule] and [post].
 */
object ReviewReminders {
    private val CHANNEL = ObsiNotify.Channel.Review
    /** Its own slot. It was 7301, which ObsiTube's movie notification and ObsiLearn's work notice also used. */
    private const val NOTIFICATION = NoticeIds.REVIEW
    /** Put on the intent that opens the app, so it opens Review. */
    const val EXTRA_REVIEW = "review"

    private fun pending(context: Context, receiver: Class<out BroadcastReceiver>, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 7300, Intent(context, receiver).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Sets the alarm to match the settings. Safe to call again and again. [repeat] false sets one alarm for the
     * next [hour] only: the receiver sets the next one when it runs, so the hour stays right across clock changes.
     */
    fun schedule(context: Context, receiver: Class<out BroadcastReceiver>, action: String, on: Boolean, hour: Int, repeat: Boolean = true) {
        // Tell the other Obsi apps this one's nudge is armed (or off), so exactly one of them posts.
        runCatching { markArmed(context, on) }
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val p = pending(context, receiver, action)
        alarms.cancel(p)
        if (!on) return
        val next = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23)); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        // Inexact on purpose: no special permission, and a few minutes off does not matter.
        if (repeat) alarms.setInexactRepeating(AlarmManager.RTC_WAKEUP, next.timeInMillis, AlarmManager.INTERVAL_DAY, p)
        else alarms.set(AlarmManager.RTC_WAKEUP, next.timeInMillis, p)
    }

    /**
     * Notes in the shared settings that this app's nudge is armed today ([on]) or was turned off, at most one write a
     * day. No settings stamp: it is a fact about this app, not a choice, so it never overrides another app's settings.
     */
    fun markArmed(context: Context, on: Boolean, now: Long = System.currentTimeMillis()) {
        val store = (context.applicationContext as? ObsiHost)?.settings ?: return
        val mark = ReviewArmed.mark(on, ReviewArmed.day(now))
        if (store.value.reviewArmed[Brand.app.name] == mark) return
        store.syncStyle { it.copy(reviewArmed = it.reviewArmed + (Brand.app.name to mark)) }
    }

    /**
     * Shows the nudge when Review has something today. It counts what Review would show, so it never says
     * "3 to look at" and then opens an empty Review.
     */
    fun <S> post(
        context: Context, reviews: HighlightReviews<S>, items: List<S>, itemTitle: (S) -> String,
        activity: Class<out Activity>, icon: Int,
        /** Cards the other apps send ([ReviewCount.others]), so the count is the one Review shows. */
        others: Int = 0,
    ) {
        // The alarm went off, so this app's nudge is armed: the heartbeat stays fresh with no app opened.
        runCatching { markArmed(context, true) }
        if (!ObsiNotify.canPost(context)) return
        val settings = (context.applicationContext as? ObsiHost)?.settings?.value ?: AppSettings()
        // The same count as the Home badge, the widgets and Review: words and the other apps' cards too.
        val count = ReviewCount.local(context, others)
        // The reminder's hour is a good moment for the app icon's Review too: "12 cards waiting", first in the menu.
        runCatching { app.obsi.core.widget.AppShortcuts.reviewWaiting(context, count) }
        if (count <= 0) return
        // Every Obsi app counts the same cards at the same hour: one of them posts, so the phone shows one nudge.
        val installed = Brand.others.filter { it.installed(context) }.toSet()
        val today = ReviewArmed.day(System.currentTimeMillis())
        if (ReviewText.poster(Brand.app, installed, settings.reviewArmed, today) { app.obsi.core.share.SharedSettings.sharesWith(settings, it) } != Brand.app) return
        val first = reviews.today(items, settings).firstOrNull()
        val nm = ObsiNotify.manager(context, CHANNEL) ?: return
        val text = first?.let { it.highlight.text.ifBlank { it.highlight.note }.trim() } ?: "Words and cards are waiting."
        val open = PendingIntent.getActivity(
            context, 7302, Intent(context, activity).putExtra(EXTRA_REVIEW, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val plain = ReviewText.title(count)
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val title = app.obsi.core.notify.ObsiWords.say(context, app.obsi.core.notify.NoticePools.REVIEW, app.obsi.core.notify.NoticePools.review, ReviewText.vars(count, hour))?.title ?: plain
        val b = ObsiNotify.builder(context, CHANNEL.id, icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text).also { b -> first?.let { b.setSummaryText(itemTitle(it.item)) } })
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setNumber(count)
            .setAutoCancel(true)
            // Yesterday's nudge never waits in the shade: the next one comes tomorrow.
            .setTimeoutAfter(NoticeRules.REVIEW_TIMEOUT_MS)
            .setGroup(app.obsi.core.notify.ObsiReminders.GROUP)
        // A locked phone shows the count, never the highlight itself.
        ObsiNotify.lockScreenSafe(context, b, CHANNEL.id, plain, icon = icon)
        nm.notify(NOTIFICATION, b.build())
        app.obsi.core.notify.ObsiReminders.settle(context, CHANNEL.id, if (icon != 0) icon else R.drawable.obsi_ic_notify)
    }
}

/** The words of the Review nudge, with no Android in them so they can be tested. */
object ReviewText {
    /** "1 card to review", "3 cards to review". */
    fun title(count: Int): String = if (count == 1) "1 card to review" else "$count cards to review"

    /** The values the varied titles use ([app.obsi.core.notify.NoticePools.review]). */
    fun vars(count: Int, hour: Int): Map<String, String> = mapOf(
        "count" to count.toString(), "cards" to app.obsi.core.notify.NoticePools.cards(count), "part" to app.obsi.core.notify.NoticePools.partOf(hour),
    )

    /** The apps that may post the nudge, first one first. */
    val ORDER = listOf(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn)

    /**
     * Which app posts the daily nudge: the first of [ORDER] that is this app, or is on the phone ([installed]),
     * shares settings with this one, and armed its nudge in the last [ReviewArmed.FRESH_DAYS] days ([armed], by
     * [today]). Every app counts the cards of the others too, so one nudge says it all; three at the same minute
     * were noise. An app installed but never opened (no alarm) never holds the others back.
     */
    fun poster(me: ObsiApp, installed: Set<ObsiApp>, armed: Map<String, Long>, today: Long, sharesWith: (ObsiApp) -> Boolean): ObsiApp =
        ORDER.firstOrNull { it == me || (it in installed && sharesWith(it) && ReviewArmed.fresh(armed[it.name], today)) } ?: me
}

/** The Review heartbeats in [AppSettings.reviewArmed], as pure rules. */
object ReviewArmed {
    /** An app counts as armed when it armed its nudge this many days ago or less. */
    const val FRESH_DAYS = 2L

    /** The local day of [ms], as an epoch day. */
    fun day(ms: Long): Long = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /** The stored mark: the day when armed, minus the day when turned off. */
    fun mark(on: Boolean, day: Long): Long = if (on) day else -day

    /** True when [mark] says armed within [FRESH_DAYS] of [today]. Off, missing or old: false. */
    fun fresh(mark: Long?, today: Long): Boolean = mark != null && mark > 0L && mark >= today - FRESH_DAYS

    /**
     * [mine] joined with [theirs], key by key: the newer mark wins (armed or off, whichever day is later), and this
     * app's own entry ([me]) is always its own, since only it knows whether its alarm is set.
     */
    fun union(mine: Map<String, Long>, theirs: Map<String, Long>, me: String): Map<String, Long> {
        val out = mine.toMutableMap()
        for ((k, v) in theirs) {
            if (k == me && k in mine) continue
            val m = out[k]
            if (m == null || kotlin.math.abs(v) > kotlin.math.abs(m)) out[k] = v
        }
        return out
    }
}
