package app.obsi.core

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.NoticeRules
import app.obsi.core.notify.ObsiNotify

/**
 * One quiet notification for work that runs in the background: saving audio, downloading an update.
 * It shows the progress, then says it is done or what went wrong. Each job has its own [tag], so two jobs
 * show as two notifications. No group of its own: one or two jobs at a time read best apart, and Android
 * bundles an app's notices by itself once there are several.
 *
 * A tap opens the thing the job is about when it has one (`open`, an item id), else the app. A job you
 * started and wait on (`promote`) shows as a Live Update on Android 16: a chip in the status bar with how far it is.
 * Built with [ObsiNotify], so it has the app's mark and the theme's accent.
 */
object WorkNotice {
    private val CHANNEL = ObsiNotify.Channel.Work
    private const val ID = NoticeIds.WORK
    private val lastPost = HashMap<String, Long>()
    /** A job's own icon, like the AI chip. Kept so its "done" notice keeps it, not a download arrow. */
    private val icons = HashMap<String, Int>()
    /** What a job's tap opens, kept for its "done" notice. */
    private val opens = HashMap<String, String>()
    private val promoted = HashSet<String>()

    private fun builder(ctx: Context, tag: String, title: String, text: String, icon: Int, lockText: String): NotificationCompat.Builder {
        val open = synchronized(opens) { opens[tag] }
        val b = ObsiNotify.builder(ctx, CHANNEL.id, icon)
            .setContentTitle(title)
            .setContentText(text)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (open != null) ObsiNotify.openItem(ctx, open)?.let { b.setContentIntent(it) }
        // A locked phone shows the app and how the job stands, never the title of what it works on.
        return ObsiNotify.lockScreenSafe(ctx, b, CHANNEL.id, Brand.name, lockText, icon)
    }

    /**
     * Shows how far a job is. [total] 0 shows a bar that only moves. At most a few posts a second.
     * [open] is the id of the thing it works on: a tap opens it. [promote] asks for a Live Update (Android 16).
     */
    fun progress(ctx: Context, tag: String, title: String, text: String, done: Int, total: Int, icon: Int = 0, open: String? = null, promote: Boolean = false) {
        Jobs.put(tag, title, text, done, total, Jobs.State.Running)
        if (icon != 0) synchronized(icons) { icons[tag] = icon }
        if (open != null) synchronized(opens) { opens[tag] = open }
        if (promote) synchronized(promoted) { promoted += tag }
        val now = SystemClock.uptimeMillis()
        synchronized(lastPost) {
            if (!NoticeRules.shouldPost(done, total, now, lastPost[tag])) return
            lastPost[tag] = now
        }
        val nm = ObsiNotify.manager(ctx, CHANNEL) ?: return
        val b = builder(ctx, tag, title, text, synchronized(icons) { icons[tag] } ?: 0, NoticeRules.count(done, total).ifBlank { "Working" })
            .setOngoing(true)
            .setProgress(total.coerceAtLeast(0), done.coerceIn(0, total.coerceAtLeast(0)), total <= 0)
        val wantLive = synchronized(promoted) { tag in promoted }
        if (NoticeRules.promotable(Build.VERSION.SDK_INT, ongoing = true, title = title, wanted = wantLive)) ObsiNotify.promote(b, NoticeRules.chip(done, total))
        runCatching { nm.notify(tag, ID, b.build()) }
    }

    /** The job waits for something (the charger). The notice says so and offers one button, like "Run now anyway". */
    fun waiting(ctx: Context, tag: String, title: String, text: String, button: String, action: PendingIntent) {
        Jobs.put(tag, title, text, 0, 0, Jobs.State.Running)
        synchronized(lastPost) { lastPost.remove(tag) }
        val nm = ObsiNotify.manager(ctx, CHANNEL) ?: return
        val b = builder(ctx, tag, title, text, synchronized(icons) { icons[tag] } ?: 0, "Waiting")
            .setOngoing(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(0, button, action)
        runCatching { nm.notify(tag, ID, b.build()) }
    }

    /**
     * The job is done. The notice says what it did; a tap opens the result (the thing it worked on, or [open]).
     * It goes away by itself after an hour, or when it is tapped or swiped.
     */
    fun done(ctx: Context, tag: String, title: String, text: String, open: String? = null) {
        Jobs.put(tag, title, text, 1, 1, Jobs.State.Done)
        if (open != null) synchronized(opens) { opens[tag] = open }
        end(ctx, tag, title, text, synchronized(icons) { icons.remove(tag) } ?: 0, NoticeRules.DONE_TIMEOUT_MS, "Done")
    }

    /** The job stopped. The notice says why and stays until it is tapped or swiped away. */
    fun failed(ctx: Context, tag: String, title: String, text: String) {
        Jobs.put(tag, title, text, 0, 0, Jobs.State.Failed)
        synchronized(icons) { icons.remove(tag) }
        end(ctx, tag, title, text, android.R.drawable.stat_notify_error, 0, "Stopped")
    }

    private fun end(ctx: Context, tag: String, title: String, text: String, icon: Int, timeout: Long, lockText: String) {
        synchronized(lastPost) { lastPost.remove(tag) }
        synchronized(promoted) { promoted.remove(tag) }
        val nm = ObsiNotify.manager(ctx, CHANNEL)
        if (nm == null) { synchronized(opens) { opens.remove(tag) }; return }
        val b = builder(ctx, tag, title, text, icon, lockText).setAutoCancel(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        synchronized(opens) { opens.remove(tag) }
        if (timeout > 0) b.setTimeoutAfter(timeout)
        runCatching { nm.notify(tag, ID, b.build()) }
    }

    /** Takes the notice away, for a job that was stopped on purpose. */
    fun cancel(ctx: Context, tag: String) {
        Jobs.remove(tag)
        synchronized(lastPost) { lastPost.remove(tag) }
        synchronized(opens) { opens.remove(tag) }
        synchronized(promoted) { promoted.remove(tag) }
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(tag, ID) }
    }
}
