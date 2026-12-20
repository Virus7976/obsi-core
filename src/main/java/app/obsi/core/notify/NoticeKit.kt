package app.obsi.core.notify

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/**
 * The building blocks of a notification you can act on without opening the app, shared by every Obsi app and
 * first made for ObsiTime: a **Note** typed straight into the shade (inline reply), one-tap **next** buttons, a
 * lock screen that never names what you were doing, and Android 16 Live Updates.
 *
 * Each app uses them its own way, in its own words: ObsiTime's timer and "How was it?", ObsiTube's "Quote saved ·
 * Add a note", ObsiRead's "Finished · Add a thought", ObsiLearn's "Lesson done · What stuck? · Next lesson".
 * The rules stay the same everywhere:
 * - at most [MAX_BUTTONS] buttons (a phone shows three; the rest are lost),
 * - silent and gone by themselves ([DONE_TIMEOUT_MS]),
 * - a locked phone shows the app's words only ([privateVersion]),
 * - a typed note always gets an answer in the shade ([saved]), so it never spins.
 *
 * Taps and typed notes go to core's [NoticeReceiver], which hands them to the app's [NoticeHost].
 */
object NoticeKit {
    /** The RemoteInput key for typed text. */
    const val KEY_TEXT = "obsi_text"
    /** A phone shows three buttons on a notification; a fourth is never seen. */
    const val MAX_BUTTONS = 3
    /** A notice about something that just ended goes by itself after this long. */
    const val DONE_TIMEOUT_MS = 6 * 60 * 60_000L
    /** A notice offering a note on something you just did goes after this long. */
    const val NOTE_TIMEOUT_MS = 10 * 60_000L
    /** "Note saved" shows this long, then goes. */
    const val SAVED_TIMEOUT_MS = 4_000L

    // ---------- intents ----------

    /**
     * A broadcast to [receiver] with [action] and [extras]. [mutable] is for an inline reply (Android must write the
     * typed text into it). Each button needs its own [code], else one overwrites another's extras.
     */
    fun broadcast(ctx: Context, receiver: Class<out BroadcastReceiver>, code: Int, action: String, mutable: Boolean = false, extras: Bundle.() -> Unit = {}): PendingIntent {
        val i = Intent(ctx, receiver).setAction(action).putExtras(Bundle().apply(extras))
        val flags = if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(ctx, code, i, flags)
    }

    /** The text typed into a notification (an inline reply), or null. Reads compat and platform replies alike. */
    fun typed(intent: Intent, key: String = KEY_TEXT): String? =
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    // ---------- buttons ----------

    /**
     * A button that opens a text box in the shade ("Add a note", "What stuck?"). [hint] is the grey text in the
     * box. The keyboard's own mic dictates, so there is no speech of our own. No smart replies: a note is yours.
     */
    fun reply(pi: PendingIntent, label: String, hint: String, icon: Int = 0, key: String = KEY_TEXT): NotificationCompat.Action =
        NotificationCompat.Action.Builder(icon, label, pi)
            .addRemoteInput(RemoteInput.Builder(key).setLabel(hint).build())
            .setAllowGeneratedReplies(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()

    /** A one-tap button ("Next lesson", "Remove"). Nothing opens unless [opens]: then [pi] opens a screen. */
    fun button(pi: PendingIntent, label: String, icon: Int = 0, opens: Boolean = false): NotificationCompat.Action =
        NotificationCompat.Action.Builder(icon, label, pi).setShowsUserInterface(opens).build()

    /**
     * Adds [main] then [next] to [b], at most [MAX_BUTTONS] in all, main ones first. Returns how many it added.
     * Use it for every notice with buttons, so none ever loses one off the edge.
     */
    fun actions(b: NotificationCompat.Builder, main: List<NotificationCompat.Action>, next: List<NotificationCompat.Action> = emptyList()): Int {
        val keep = NoticeRules.fit(main.size, next.size)
        val all = main.take(MAX_BUTTONS) + next.take(keep)
        all.forEach { b.addAction(it) }
        return all.size
    }

    // ---------- lock screen ----------

    /**
     * What a locked phone shows: [title] (the app's words, like "Lesson done"), never the item, a highlight or a
     * note. [buttons] are the ones safe without unlocking (Next lesson, Stop); a text box never is.
     */
    fun privateVersion(
        ctx: Context, b: NotificationCompat.Builder, channelId: String, title: String,
        icon: Int = 0, buttons: List<NotificationCompat.Action> = emptyList(), timeoutMs: Long = 0L,
    ): NotificationCompat.Builder {
        val pub = ObsiNotify.builder(ctx, channelId, icon).setContentTitle(title)
        if (timeoutMs > 0) pub.setTimeoutAfter(timeoutMs)
        buttons.take(MAX_BUTTONS).forEach { pub.addAction(it) }
        return b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(pub.build())
    }

    // ---------- Live Updates ----------

    /**
     * The extras that ask Android 16 for a Live Update, for a platform [android.app.Notification.Builder] (ObsiTime)
     * as well as a compat one ([ObsiNotify.promote]). What setRequestPromotedOngoing writes, so it builds on every SDK.
     */
    fun promoteExtras(chip: String? = null): Bundle = Bundle().apply {
        putBoolean(NoticeRules.EXTRA_PROMOTE, true)
        if (!chip.isNullOrBlank()) putString(NoticeRules.EXTRA_CHIP, chip.take(NoticeRules.CHIP_MAX))
    }

    // ---------- after a typed note ----------

    /**
     * Answers a typed note in place: the notice becomes [title] ("Note saved") for a moment, then goes. Android
     * keeps a spinner on a reply until the notice is posted again, so every reply ends here (or in a cancel).
     */
    fun saved(ctx: Context, channelId: String, tag: String?, id: Int, title: String, icon: Int = 0) {
        val nm = ObsiNotify.ensure(ctx, NoticeChannel.ID, NoticeChannel.LABEL, NoticeChannel.IMPORTANCE, NoticeChannel.ABOUT) ?: return
        val b = ObsiNotify.builder(ctx, channelId, icon)
            .setContentTitle(title)
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(SAVED_TIMEOUT_MS)
        runCatching { nm.notify(tag, id, b.build()) }
    }

    /** True when a screen of the app is on show (the person is in it, so a notice would only be noise). */
    fun appOnShow(): Boolean = runCatching {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }.getOrDefault(false)
}

/**
 * The one channel for notes typed from the shade: "Quick notes". Silent (low importance: no sound, no pop-up), so
 * a person can turn it off alone without losing Review or background work.
 */
object NoticeChannel {
    const val ID = "notes"
    const val LABEL = "Quick notes"
    const val IMPORTANCE = android.app.NotificationManager.IMPORTANCE_LOW
    const val ABOUT = "After something ends, or a highlight from the lock screen: a place to type a note. Silent."
}
