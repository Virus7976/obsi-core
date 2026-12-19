package app.obsi.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * One quiet notification for work that runs in the background: saving audio, downloading an update.
 * It shows the progress, then says it is done or what went wrong, and goes away by itself.
 * Each job has its own [tag], so two jobs show as two notifications.
 */
object WorkNotice {
    private const val CHANNEL = "work"
    private const val ID = 7400
    private val lastPost = HashMap<String, Long>()
    /** A job's own icon, like the AI chip. Kept so its "done" notice keeps it, not a download arrow. */
    private val icons = HashMap<String, Int>()

    private fun manager(ctx: Context): NotificationManager? {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return null
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return null
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Background work", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of long jobs, like making context, saving audio and downloading updates"
                setShowBadge(false)
            })
        }
        return nm
    }

    private fun builder(ctx: Context, title: String, text: String) =
        NotificationCompat.Builder(ctx, CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .apply {
                ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
                    setContentIntent(PendingIntent.getActivity(ctx, ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                }
            }

    /** Shows how far a job is. [total] 0 shows a bar that only moves. At most a few posts a second. */
    fun progress(ctx: Context, tag: String, title: String, text: String, done: Int, total: Int, icon: Int = 0) {
        Jobs.put(tag, title, text, done, total, Jobs.State.Running)
        if (icon != 0) synchronized(icons) { icons[tag] = icon }
        val now = SystemClock.uptimeMillis()
        synchronized(lastPost) {
            if (done in 1 until total && now - (lastPost[tag] ?: 0L) < 400) return
            lastPost[tag] = now
        }
        val nm = manager(ctx) ?: return
        val n = builder(ctx, title, text)
            .setSmallIcon(if (icon != 0) icon else android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(total, done.coerceAtMost(total), total <= 0)
            .build()
        nm.notify(tag, ID, n)
    }

    /** The job waits for something (the charger). The notice says so and offers one button, like "Run now anyway". */
    fun waiting(ctx: Context, tag: String, title: String, text: String, button: String, action: PendingIntent) {
        Jobs.put(tag, title, text, 0, 0, Jobs.State.Running)
        synchronized(lastPost) { lastPost.remove(tag) }
        val nm = manager(ctx) ?: return
        val n = builder(ctx, title, text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(0, button, action)
            .build()
        nm.notify(tag, ID, n)
    }

    /** The job is done. The notice says what it did and stays until it is tapped or swiped away. */
    fun done(ctx: Context, tag: String, title: String, text: String) = Jobs.put(tag, title, text, 1, 1, Jobs.State.Done).let { end(ctx, tag, title, text, (synchronized(icons) { icons.remove(tag) } ?: android.R.drawable.stat_sys_download_done), 0) }

    /** The job stopped. The notice says why and stays until it is swiped away. */
    fun failed(ctx: Context, tag: String, title: String, text: String) = Jobs.put(tag, title, text, 0, 0, Jobs.State.Failed).let { end(ctx, tag, title, text, android.R.drawable.stat_notify_error, 0) }

    private fun end(ctx: Context, tag: String, title: String, text: String, icon: Int, timeout: Long) {
        synchronized(lastPost) { lastPost.remove(tag) }
        val nm = manager(ctx) ?: return
        val b = builder(ctx, title, text).setSmallIcon(icon).setAutoCancel(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        if (timeout > 0) b.setTimeoutAfter(timeout)
        nm.notify(tag, ID, b.build())
    }

    /** Takes the notice away, for a job that was stopped on purpose. */
    fun cancel(ctx: Context, tag: String) {
        Jobs.remove(tag)
        synchronized(lastPost) { lastPost.remove(tag) }
        ctx.getSystemService(NotificationManager::class.java)?.cancel(tag, ID)
    }
}
