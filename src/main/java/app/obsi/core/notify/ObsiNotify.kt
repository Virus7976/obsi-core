package app.obsi.core.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.obsi.core.ObsiHost
import app.obsi.core.R
import app.obsi.core.data.AppSettings
import app.obsi.core.link.Links

/**
 * One look for every notification the Obsi apps post: the app's own mark as the small icon, the accent of the
 * theme picked in the app, quiet by default, and a tap that opens the exact thing it is about.
 *
 * Shared on purpose, so ObsiTube, ObsiRead, ObsiLearn (and ObsiTime) read as one family in the shade.
 * The usual shape:
 * ```
 * val nm = ObsiNotify.manager(ctx, ObsiNotify.Channel.Work) ?: return
 * val n = ObsiNotify.builder(ctx, ObsiNotify.Channel.Work.id)
 *     .setContentTitle("Saving audio").setContentText("3 of 10")
 *     .setContentIntent(ObsiNotify.openItem(ctx, itemId))
 * ObsiNotify.promote(n, "30%")          // Android 16 Live Update, for a job you are waiting on
 * ObsiNotify.timer(n, startedAt)        // a running clock, like a time tracker
 * nm.notify(tag, NoticeIds.WORK, n.build())
 * ```
 */
object ObsiNotify {
    /** The channels core posts on. An app adds its own with [ensure]. */
    enum class Channel(val id: String, val label: String, val importance: Int, val about: String) {
        Work(
            "work", "Background work", NotificationManager.IMPORTANCE_LOW,
            "Long jobs while they run, like saving audio, making transcripts and downloading updates, then what they did.",
        ),
        Review("review", "Review", NotificationManager.IMPORTANCE_DEFAULT, "Once a day, when cards are waiting for you."),
        Update("update", "Updates", NotificationManager.IMPORTANCE_DEFAULT, "A new version is downloaded and ready to install."),
    }

    /** True when the app may post (Android 13 asks for it). */
    fun canPost(ctx: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * Makes a channel once. Calling it again keeps what the person changed (sound, importance) as it is; a new
     * [label] or [about] is applied, so the phone's settings page always says what the channel is for now.
     */
    fun ensure(ctx: Context, id: String, label: String, importance: Int, about: String = "", badge: Boolean = false): NotificationManager? {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return null
        val old = if (Build.VERSION.SDK_INT >= 26) runCatching { nm.getNotificationChannel(id) }.getOrNull() else null
        // Android updates only the name and the description of a channel that exists: the person's choices stay.
        if (old != null && (old.name?.toString() != label || (about.isNotBlank() && old.description != about))) {
            runCatching {
                nm.createNotificationChannel(NotificationChannel(id, label, old.importance).apply { if (about.isNotBlank()) description = about })
            }
        }
        if (Build.VERSION.SDK_INT >= 26 && old == null) {
            runCatching {
                nm.createNotificationChannel(NotificationChannel(id, label, importance).apply {
                    if (about.isNotBlank()) description = about
                    setShowBadge(badge)
                })
            }
        }
        return nm
    }

    /** The manager with [channel] made, or null when the app may not post. */
    fun manager(ctx: Context, channel: Channel): NotificationManager? {
        if (!canPost(ctx)) return null
        return ensure(ctx, channel.id, channel.label, channel.importance, channel.about, badge = channel == Channel.Review)
    }

    /**
     * A notification in the family look: the app's mark ([icon] for a job with its own, like the AI chip), the
     * theme's accent, silent after the first post, and a tap that opens the app. Set a better tap with
     * [openItem] or [openLink] when it is about one thing.
     */
    fun builder(ctx: Context, channelId: String, icon: Int = 0): NotificationCompat.Builder =
        NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(if (icon != 0) icon else R.drawable.obsi_ic_notify)
            .setColor(accent(ctx))
            .setOnlyAlertOnce(true)
            .apply { openApp(ctx, NoticeRules.CODE_APP)?.let { setContentIntent(it) } }

    /** The theme's accent, the colour the app's own buttons have. */
    fun accent(ctx: Context): Int = runCatching {
        val s = (ctx.applicationContext as? ObsiHost)?.settings?.value ?: AppSettings()
        if (s.accentOverride != 0L) s.accentOverride.toInt()
        else app.obsi.core.ui.paletteOf(s.themePreset, s.customPalettes).accentLight.toArgb()
    }.getOrDefault(0xFF7F5AF0.toInt())

    /** Opens this app, with [extras] on the intent. Each kind of tap has its own [code], so none overwrites another. */
    fun openApp(ctx: Context, code: Int, extras: (Intent) -> Unit = {}): PendingIntent? {
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return null
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        extras(i)
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * Opens one saved thing ([id]: a video, article, book or lesson) in this app, at [at] (seconds or a word),
     * the same way a widget row or another Obsi app does. Null [id] opens the app.
     */
    fun openItem(ctx: Context, id: String?, at: String = ""): PendingIntent? {
        if (id.isNullOrBlank()) return openApp(ctx, NoticeRules.CODE_APP)
        return openApp(ctx, NoticeRules.requestCode(NoticeRules.CODE_ITEM, id + "@" + at)) {
            it.putExtra(Links.EXTRA_OPEN_ID, id)
            if (at.isNotBlank()) it.putExtra(Links.EXTRA_OPEN_AT, at)
        }
    }

    /** Opens a note link (obsitube://, obsiread://, obsilearn://) in this app. */
    fun openLink(ctx: Context, link: String): PendingIntent = PendingIntent.getActivity(
        ctx, NoticeRules.requestCode(NoticeRules.CODE_LINK, link),
        Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(ctx.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Asks Android 16 to show an ongoing notification as a Live Update: at the top of the shade, on the lock
     * screen, and as a chip in the status bar with [chip] in it ("42%", "12:05"). Only for something the person
     * started and is waiting on. Android decides; older versions ignore it. The notification must be ongoing,
     * have a title, and not be a group summary.
     */
    fun promote(b: NotificationCompat.Builder, chip: String? = null): NotificationCompat.Builder = b.addExtras(Bundle().apply {
        putBoolean(NoticeRules.EXTRA_PROMOTE, true)
        if (!chip.isNullOrBlank()) putString(NoticeRules.EXTRA_CHIP, chip.take(NoticeRules.CHIP_MAX))
    })

    /**
     * A clock that runs by itself from [startedAt] (wall time), drawn by Android: no updates, no wakeups.
     * For a running timer, like ObsiTime's. With [live] it also asks to be a Live Update.
     */
    fun timer(b: NotificationCompat.Builder, startedAt: Long, live: Boolean = true): NotificationCompat.Builder {
        b.setWhen(startedAt).setShowWhen(true).setUsesChronometer(true).setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
        return if (live) promote(b) else b
    }

    /**
     * What a locked phone shows instead of the full notification: the app and [title] only, never a highlight,
     * a private title or a line from a note.
     */
    fun lockScreenSafe(ctx: Context, b: NotificationCompat.Builder, channelId: String, title: String, text: String = "", icon: Int = 0): NotificationCompat.Builder {
        val pub = builder(ctx, channelId, icon).setContentTitle(title)
        if (text.isNotBlank()) pub.setContentText(text)
        return b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(pub.build())
    }
}

/**
 * Every notification id the Obsi apps use, in one place, so two never share a slot (a review nudge once
 * replaced the movie notification, and ObsiLearn's work notice took the review nudge down with it).
 * ObsiTime: use 7500 to 7599.
 */
object NoticeIds {
    /** Background work: one per job, told apart by its tag (the update download uses tag "update"). */
    const val WORK = 7400
    /** The daily Review nudge. */
    const val REVIEW = 7350
    /** ObsiLearn: lessons saving or transcribing, while the app is away. */
    const val LEARN_WORK = 7311
    /** ObsiLearn: a note waiting for its fields. */
    const val SAVE_ASK = 7310
    /** ObsiTube: saving audio for offline, while the app is away. */
    const val AUDIO_SAVE = 7420
    /** ObsiTube movie quotes: the movie, the "is this a movie?" ask, the rating ask. */
    const val MOVIE = 7301
    const val MOVIE_ASK = 7302
    const val MOVIE_RATE = 7303
    /** Something you listened to ended ("Lesson done", "Finished"): one per item, told apart by its id as the tag. */
    const val DONE = 7450
    /** A highlight made from the lock screen or the shade, with a place for a note: one per highlight (tag). */
    const val MARKED = 7460
    /** Sync with GitSync: "Syncing with GitSync…", then "Synced" or "Not synced. Tap to sync". One for all. */
    const val SYNC = 7470
    /** Export (app.obsi.core.export): the running exports (one, untagged), and each finished one (tag "export:<key>"). */
    const val EXPORT = 7480
    /** Sync on unlock (obsidian/SyncTriggers.kt): the quiet notice of the service that listens for the unlock. */
    const val SYNC_KEEP = 7490
    /** ObsiTube movie quotes: the scene capture while it listens (movie/SceneCapture.kt). */
    const val SCENE = 7304
    /** ObsiLearn: the daily new episodes notice. */
    const val EPISODES = 7410
    /** The summary over two or more reminders of one app ([ObsiReminders]). */
    const val REMINDER_SUMMARY = 7360
    /** The on-phone AI model while it runs (ai/ModelBridgeService.kt). */
    const val AI_BRIDGE = 47391
    /** Time tracking (time/notify/TimeNotifications.kt): the running timer, the nudge, the evening notice. */
    const val TIME_RUNNING = 0x7100
    const val TIME_NUDGE = 0x7101
    const val TIME_EVENING = 0x7102

    /** ObsiTime keeps its own notices in this block; nothing in core may use it. */
    val OBSITIME_BLOCK = 7500..7599
}

/** The rules behind the notifications, with no Android in them so they can be tested. */
object NoticeRules {
    /** Android 16's key for "show this as a Live Update" (Notification.EXTRA_REQUEST_PROMOTED_ONGOING). */
    const val EXTRA_PROMOTE = "android.requestPromotedOngoing"
    /** Android 16's key for the status bar chip text (Notification.EXTRA_SHORT_CRITICAL_TEXT). */
    const val EXTRA_CHIP = "android.shortCriticalText"
    /** A chip holds about seven characters before Android cuts it. */
    const val CHIP_MAX = 7

    /** Request codes: each kind of tap has its own block, so a tap never takes another's extras. */
    const val CODE_APP = 0x7A00
    const val CODE_ITEM = 0x10000
    const val CODE_LINK = 0x20000

    /** A finished job's notice goes away by itself after this long. */
    const val DONE_TIMEOUT_MS = 60 * 60_000L
    /** The Review nudge goes away by itself after this long, so yesterday's never waits in the shade. */
    const val REVIEW_TIMEOUT_MS = 12 * 60 * 60_000L
    /** At most one progress post this often per job; the first, the last and any change of step always post. */
    const val MIN_GAP_MS = 400L

    /** A request code that stays the same for [key], inside [base]'s block. */
    fun requestCode(base: Int, key: String): Int = base + (key.hashCode() and 0xFFFF)

    /** "3 of 10", or "" when the total is not known. */
    fun count(done: Int, total: Int): String = if (total > 0) "${done.coerceIn(0, total)} of $total" else ""

    /** The chip of a Live Update: "42%", or "" when the total is not known. */
    fun chip(done: Int, total: Int): String = if (total > 0) "${(done.coerceIn(0, total) * 100L / total)}%" else ""

    /** Whether a progress update posts now, or is skipped because one posted a moment ago. */
    fun shouldPost(done: Int, total: Int, nowMs: Long, lastMs: Long?): Boolean =
        lastMs == null || done !in 1 until total || nowMs - lastMs >= MIN_GAP_MS

    /** How many of [next] buttons fit after [main] ones: a phone shows three ([NoticeKit.MAX_BUTTONS]). */
    fun fit(main: Int, next: Int): Int = (NoticeKit.MAX_BUTTONS - main).coerceAtLeast(0).coerceAtMost(next.coerceAtLeast(0))

    /**
     * The title a notice may show for an item: [title] cut to fit a line, or [fallback] (the app's words, like
     * "Lesson done") when the item is private or has no title.
     */
    fun itemTitle(title: String?, private: Boolean, fallback: String, max: Int = 60): String {
        val t = title?.trim()?.replace(Regex("""\s+"""), " ").orEmpty()
        if (private || t.isEmpty()) return fallback
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /** A notification button's label cut to fit (about 14 characters show before the phone cuts it). */
    fun buttonLabel(label: String, max: Int = 14): String {
        val t = label.trim().replace(Regex("""\s+"""), " ")
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /** A Live Update is asked for only on Android 16 and up, for an ongoing notice with a title. */
    fun promotable(sdk: Int, ongoing: Boolean, title: String, wanted: Boolean): Boolean =
        wanted && ongoing && sdk >= 36 && title.isNotBlank()
}
