package app.obsi.core.notify

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * What core's notices and the "Add to note" share target need from the app. The app's Application class is one.
 * Each app saves a note its own way (a note on the lesson, a thought on the article, a note on the quote); core
 * only carries the text there.
 */
interface NoticeHost {
    /**
     * A note typed into a notice, or shared in with "Add to note". [kind] is what the notice was about (the app's
     * own words, like "lesson" or "quote"), [item] the item's id, [ref] anything more (a highlight id).
     * Returns the short answer for the shade ("Note saved"), or null when it could not be saved.
     * Called off the main thread, maybe in a process started just for it: load what you need first.
     */
    suspend fun noticeReply(context: Context, kind: String, item: String, ref: String, text: String): String?

    /** A one-tap button on a notice ("Next lesson", "Remove"). True when it was done. Off the main thread. */
    suspend fun noticeAct(context: Context, kind: String, item: String, ref: String): Boolean = false

    /**
     * What "Add to note" adds to: the item open or playing now, as its id and title. Null when nothing is, or when
     * the app has no "current item"; then the share target says so.
     */
    suspend fun noteTarget(context: Context): NoteTarget? = null
}

/** An item a shared note can go to: its id and the title the toast names. */
data class NoteTarget(val id: String, val title: String)

/** A text box on a notice: the button's [label] and the box's [hint]. */
data class NoticeReply(val kind: String, val item: String, val ref: String = "", val label: String, val hint: String)

/**
 * A one-tap button on a notice. [onLock]: also works from the lock screen, without unlocking. [open]: the button
 * opens this screen instead of going to [NoticeHost.noticeAct] (a screen cannot be opened from a receiver).
 */
data class NoticeAct(val kind: String, val item: String, val ref: String = "", val label: String, val onLock: Boolean = false, val open: PendingIntent? = null)

/**
 * A notice about one item, in the app's words: "Lesson done · <lesson>" with What stuck? and Next lesson.
 * Silent, gone by itself, and the lock screen shows [lockTitle] only.
 */
data class ItemNotice(
    val id: Int,
    /** The item, so each item has its own notice and a new one replaces only its own. */
    val tag: String,
    val title: String,
    val text: String = "",
    val lockTitle: String,
    val open: PendingIntent? = null,
    val reply: NoticeReply? = null,
    val acts: List<NoticeAct> = emptyList(),
    val timeoutMs: Long = NoticeKit.DONE_TIMEOUT_MS,
)

object ItemNotices {
    /** Posts [n] on the Quick notes channel. False when the app may not post. */
    fun post(ctx: Context, n: ItemNotice, icon: Int = 0): Boolean {
        if (!ObsiNotify.canPost(ctx)) return false
        val nm = ObsiNotify.ensure(ctx, NoticeChannel.ID, NoticeChannel.LABEL, NoticeChannel.IMPORTANCE, NoticeChannel.ABOUT) ?: return false
        val b = ObsiNotify.builder(ctx, NoticeChannel.ID, icon)
            .setContentTitle(n.title)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(true)
            .setAutoCancel(true)
            .setTimeoutAfter(n.timeoutMs)
        if (n.text.isNotBlank()) b.setContentText(n.text)
        n.open?.let { b.setContentIntent(it) }
        val reply = n.reply?.let { r ->
            NoticeKit.reply(NoticeReceiver.reply(ctx, r, n.tag, n.id), NoticeRules.buttonLabel(r.label), r.hint)
        }
        val acts = n.acts.map { a ->
            val pi = a.open ?: NoticeReceiver.act(ctx, a, n.tag, n.id)
            a to NoticeKit.button(pi, NoticeRules.buttonLabel(a.label), opens = a.open != null)
        }
        NoticeKit.actions(b, listOfNotNull(reply), acts.map { it.second })
        NoticeKit.privateVersion(ctx, b, NoticeChannel.ID, n.lockTitle, icon, acts.filter { it.first.onLock }.map { it.second }, n.timeoutMs)
        return runCatching { nm.notify(n.tag, n.id, b.build()); true }.getOrDefault(false)
    }

    fun cancel(ctx: Context, tag: String, id: Int) {
        runCatching { ctx.getSystemService(android.app.NotificationManager::class.java)?.cancel(tag, id) }
    }
}

/**
 * Takes the taps and typed notes of core's notices and hands them to the app's [NoticeHost]. Declared in core's
 * manifest, not exported: only this app's own notifications reach it.
 */
class NoticeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_REPLY && action != ACTION_ACT) return
        val app = context.applicationContext
        val host = app as? NoticeHost
        val kind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        val item = intent.getStringExtra(EXTRA_ITEM).orEmpty()
        val ref = intent.getStringExtra(EXTRA_REF).orEmpty()
        val tag = intent.getStringExtra(EXTRA_TAG)
        val id = intent.getIntExtra(EXTRA_ID, 0)
        val text = if (action == ACTION_REPLY) NoticeKit.typed(intent) else null
        val done = goAsync()
        scope.launch {
            try {
                if (action == ACTION_REPLY) {
                    val answer = if (host == null || text == null) null
                    else runCatching { host.noticeReply(app, kind, item, ref, text) }.getOrNull()
                    if (text == null) ItemNotices.cancel(app, tag.orEmpty(), id)
                    else NoticeKit.saved(app, NoticeChannel.ID, tag, id, answer ?: "Could not save the note")
                } else {
                    runCatching { host?.noticeAct(app, kind, item, ref) }
                    ItemNotices.cancel(app, tag.orEmpty(), id)
                }
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "app.obsi.core.notify.REPLY"
        const val ACTION_ACT = "app.obsi.core.notify.ACT"
        const val EXTRA_KIND = "kind"
        const val EXTRA_ITEM = "item"
        const val EXTRA_REF = "ref"
        const val EXTRA_TAG = "tag"
        const val EXTRA_ID = "id"
        private const val CODE_REPLY = 0x30000
        private const val CODE_ACT = 0x40000
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun Bundle.fill(kind: String, item: String, ref: String, tag: String, id: Int) {
            putString(EXTRA_KIND, kind); putString(EXTRA_ITEM, item); putString(EXTRA_REF, ref)
            putString(EXTRA_TAG, tag); putInt(EXTRA_ID, id)
        }

        /** The PendingIntent behind a text box: mutable, so Android can put the typed text in. */
        fun reply(ctx: Context, r: NoticeReply, tag: String, id: Int): PendingIntent =
            NoticeKit.broadcast(ctx, NoticeReceiver::class.java, NoticeRules.requestCode(CODE_REPLY, "${r.kind}|${r.item}|${r.ref}|$id"), ACTION_REPLY, mutable = true) {
                fill(r.kind, r.item, r.ref, tag, id)
            }

        /** The PendingIntent behind a one-tap button. */
        fun act(ctx: Context, a: NoticeAct, tag: String, id: Int): PendingIntent =
            NoticeKit.broadcast(ctx, NoticeReceiver::class.java, NoticeRules.requestCode(CODE_ACT, "${a.kind}|${a.item}|${a.ref}|$id"), ACTION_ACT) {
                fill(a.kind, a.item, a.ref, tag, id)
            }
    }
}

/**
 * The share sheet's "Add to note": share text or a link from any app and it goes into the note of what you are
 * reading or listening to now ([NoticeHost.noteTarget]), with a toast; no screen opens. An app with a clear
 * current item declares it in its own manifest (ObsiRead, ObsiLearn), with a translucent theme.
 */
class AddToNoteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val text = if (i?.action == Intent.ACTION_SEND) ShareText.of(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()) else ""
        val app = applicationContext
        val host = app as? NoticeHost
        if (text.isEmpty() || host == null) {
            Toast.makeText(this, "Nothing to add", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        scope.launch {
            val target = runCatching { host.noteTarget(app) }.getOrNull()
            val said = when {
                target == null -> "Open something first, then share again"
                runCatching { host.noticeReply(app, KIND_SHARE, target.id, "", text) }.getOrNull() != null -> "Added to " + NoticeRules.itemTitle(target.title, false, "your note", 40)
                else -> "Could not add it"
            }
            Handler(Looper.getMainLooper()).post { Toast.makeText(app, said, Toast.LENGTH_SHORT).show() }
        }
        finish()
    }

    companion object {
        /** The [NoticeHost.noticeReply] kind of a shared note. */
        const val KIND_SHARE = "share"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** The text a share carries, with no Android in it. */
object ShareText {
    /** At most this much goes into a note from one share. */
    const val MAX = 2000

    /** The subject and the text (a link kept whole), paragraphs kept, at most [MAX] characters. */
    fun of(subject: String?, text: String?): String {
        val t = text?.trim().orEmpty()
        val s = subject?.trim().orEmpty()
        val joined = when {
            t.isEmpty() -> s
            s.isEmpty() || t.contains(s) -> t
            else -> "$s\n$t"
        }
        return joined.replace("\r\n", "\n").replace(Regex("""[ \t]+"""), " ").replace(Regex("""\n{3,}"""), "\n\n").trim().take(MAX).trim()
    }
}
