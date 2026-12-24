package app.obsi.core.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.obsi.core.ObsiHost
import app.obsi.core.R
import app.obsi.core.ReviewCount
import app.obsi.core.ReviewReminders
import app.obsi.core.link.Links
import app.obsi.core.phone.ShortcutRank
import app.obsi.core.phone.TimeOfDayRank
import app.obsi.core.quick.QuickNoteActivity

/**
 * The app icon's long-press menu, the same in every Obsi app: Continue (what you opened last, at your place),
 * Add, Review, Quick note (a line in today's daily note), Search, and Look up a word. They open the same
 * screens the Continue widget's buttons open; Quick note opens its own small sheet.
 * A shortcut can be dragged out onto the home screen as its own icon.
 *
 * The fixed ones are set when the app starts ([publish]); Continue follows what you open each time you leave the
 * app ([continueLast]), and only when it changed. Of the things you have going, Continue offers the one you
 * usually open at this hour and weekday ([ShortcutRank]), so the morning book and the evening course each come
 * up at their time; with no habit yet it is simply the last one. Each app names it in its own word
 * ([WidgetSource.continueWord]). An app that asks for it ([WidgetSource.reviewAtUsualHour]) also gets Review
 * first, with "12 cards waiting", around the hour you usually review ([reviewWaiting]). Nothing runs in the
 * background for them.
 */
object AppShortcuts {
    const val CONTINUE = "obsi-continue"
    const val ADD = "obsi-add"
    const val REVIEW = "obsi-review"
    const val SEARCH = "obsi-search"
    const val LOOKUP = "obsi-lookup"
    const val QUICK_NOTE = "obsi-quick-note"

    @Volatile private var lastContinue: String? = null
    /** The item Continue offers now, so opening it counts as using the shortcut. */
    @Volatile private var offered: String? = null
    /** Review is first in the menu now (cards wait, at your usual hour). */
    @Volatile private var reviewFirst = false

    /** Sets Add, Review and Search. Safe to call on every start: it runs on its own thread, so the start is not slower. */
    fun publish(context: Context) {
        val c = context.applicationContext
        kotlin.concurrent.thread(name = "obsi-shortcuts", isDaemon = true) { set(c) }
    }

    private fun set(c: Context) {
        val main = mainActivity(c) ?: return
        runCatching {
            push(c, shortcut(c, ADD, ShortcutText.ADD, ShortcutText.ADD_LONG, R.drawable.obsi_ic_sc_add, Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(WidgetActions.EXTRA, WidgetActions.ADD)))
            push(c, shortcut(c, REVIEW, ShortcutText.REVIEW, ShortcutText.REVIEW_LONG, R.drawable.obsi_ic_sc_review, Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(ReviewReminders.EXTRA_REVIEW, true)))
            push(c, shortcut(c, SEARCH, ShortcutText.SEARCH, ShortcutText.SEARCH_LONG, R.drawable.obsi_ic_sc_search, Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(WidgetActions.EXTRA, WidgetActions.SEARCH)))
            // Quick note opens its own small sheet over the home screen, not the app.
            push(c, shortcut(c, QUICK_NOTE, ShortcutText.QUICK_NOTE, ShortcutText.QUICK_NOTE_LONG, R.drawable.obsi_ic_sc_note, Intent(c, QuickNoteActivity::class.java).setAction(Intent.ACTION_VIEW)))
        }
    }

    /** The Look up a word shortcut, which opens the dictionary on its own. */
    fun lookup(context: Context, intent: Intent) {
        val c = context.applicationContext
        runCatching { push(c, shortcut(c, LOOKUP, ShortcutText.LOOKUP, ShortcutText.LOOKUP, R.drawable.obsi_ic_lookup, intent)) }
    }

    /**
     * Continue: the thing you opened last, at your place. Updated only when it changed; taken away when there is
     * nothing to continue. Call it off the main thread.
     */
    suspend fun continueLast(context: Context) {
        val c = context.applicationContext
        val source = c as? WidgetSource ?: return
        val items = runCatching { source.recent(c, 6) }.getOrNull().orEmpty()
        val now = System.currentTimeMillis()
        // The newest is what you had open: one use of it (one per sitting), told to the launcher when Continue offered it.
        items.firstOrNull()?.let { ShortcutRank.use(c, ShortcutRank.item(it.id), if (offered == it.id) CONTINUE else null, now) }
        val pick = ShortcutRank.order(items.map { it.id }, ShortcutRank.uses(c), now).firstOrNull()
        val item = items.firstOrNull { it.id == pick }
        offered = item?.id
        if (source.reviewAtUsualHour) runCatching { reviewWaiting(c, ReviewCount.todayCached(c)) }
        val key = item?.let { it.id + "\u0000" + it.title + "\u0000" + reviewFirst }
        if (key == lastContinue) return
        lastContinue = key
        runCatching {
            if (item == null) { ShortcutManagerCompat.removeDynamicShortcuts(c, listOf(CONTINUE)); return }
            val main = mainActivity(c) ?: return
            val open = Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(Links.EXTRA_OPEN_ID, item.id)
            val word = source.continueWord.trim().ifEmpty { ShortcutText.CONTINUE }
            push(c, shortcut(c, CONTINUE, word, ShortcutText.continueLong(item.title, word), R.drawable.obsi_ic_sc_continue, open))
        }
    }

    /**
     * Review in the menu: "12 cards waiting" while cards wait, and first in the menu within an hour of when you
     * usually review (learned from when you open Review; until then, the Review reminder's hour when it is on).
     * Called on leaving the app and by the daily Review reminder, so nothing wakes for it. Only for an app whose
     * [WidgetSource.reviewAtUsualHour] is on.
     */
    fun reviewWaiting(context: Context, count: Int, now: Long = System.currentTimeMillis()) {
        val c = context.applicationContext
        if ((c as? WidgetSource)?.reviewAtUsualHour != true) return
        val main = mainActivity(c) ?: return
        val s = (c as? ObsiHost)?.settings?.value
        val usual = TimeOfDayRank.usualMinute(ShortcutRank.uses(c), ShortcutRank.REVIEW, now)
            ?: s?.takeIf { it.reviewReminder }?.let { it.reviewHour.coerceIn(0, 23) * 60 }
        val at = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
        val first = ShortcutText.reviewFirst(count, at, usual)
        reviewFirst = first
        runCatching {
            push(c, shortcut(
                c, REVIEW, ShortcutText.REVIEW, ShortcutText.reviewLong(count), R.drawable.obsi_ic_sc_review,
                Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(ReviewReminders.EXTRA_REVIEW, true),
                rank = ShortcutText.rank(REVIEW, first),
            ))
        }
    }

    private fun shortcut(c: Context, id: String, short: String, long: String, icon: Int, intent: Intent, rank: Int = ShortcutText.rank(id, reviewFirst)): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(c, id)
            .setShortLabel(short)
            .setLongLabel(long)
            .setIcon(IconCompat.createWithResource(c, icon))
            .setIntent(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            .setRank(rank)
            .build()

    private fun push(c: Context, s: ShortcutInfoCompat) { ShortcutManagerCompat.pushDynamicShortcut(c, s) }

    /**
     * The real main activity, not the launcher alias the icon picker turns on and off: a shortcut aimed at an
     * alias would stop working when you pick another icon.
     */
    private fun mainActivity(c: Context): ComponentName? = runCatching {
        val launch = c.packageManager.getLaunchIntentForPackage(c.packageName) ?: return null
        val info = c.packageManager.resolveActivity(launch, 0)?.activityInfo ?: return launch.component
        ComponentName(c.packageName, info.targetActivity ?: info.name)
    }.getOrNull()
}

/** The words and order of the app icon's menu, with no Android in them so they can be tested. */
object ShortcutText {
    const val CONTINUE = "Continue"
    const val ADD = "Add"
    const val ADD_LONG = "Add something new"
    const val REVIEW = "Review"
    const val REVIEW_LONG = "Review your cards"
    const val SEARCH = "Search"
    const val SEARCH_LONG = "Search everything"
    const val LOOKUP = "Look up a word"
    const val QUICK_NOTE = "Quick note"
    const val QUICK_NOTE_LONG = "Add to today's note"

    /** Launchers cut a long label at about 25 characters. */
    const val LONG_MAX = 25

    /**
     * The long label of Continue: [word] and the title of what you opened last ("Read Deep Work"), cut to fit,
     * so the menu says what a tap does and to what. A blank [word] gives the title alone.
     */
    fun continueLong(title: String, word: String = ""): String {
        val t = title.trim().replace(Regex("""\s+"""), " ").ifBlank { return word.trim().ifEmpty { CONTINUE } }
        val w = word.trim()
        val all = if (w.isEmpty()) t else "$w $t"
        return if (all.length <= LONG_MAX) all else all.take(LONG_MAX - 1).trimEnd() + "…"
    }

    /**
     * Continue first, then Add, Review, Quick note, Search, Look up a word. Launchers show about four. With
     * [reviewFirst] (cards wait, at your usual review hour) Review goes ahead of everything.
     */
    fun rank(id: String, reviewFirst: Boolean = false): Int = when (id) {
        AppShortcuts.REVIEW -> if (reviewFirst) 0 else 2
        AppShortcuts.CONTINUE -> if (reviewFirst) 1 else 0
        AppShortcuts.ADD -> if (reviewFirst) 2 else 1
        AppShortcuts.QUICK_NOTE -> 3
        AppShortcuts.SEARCH -> 4
        else -> 5
    }

    /** "12 cards waiting" while cards wait, else the plain long label. */
    fun reviewLong(count: Int): String = when {
        count <= 0 -> REVIEW_LONG
        count == 1 -> "1 card waiting"
        else -> "$count cards waiting"
    }

    /** Review goes first only while cards wait and within an hour of [usual] (a minute of the day; null: never). */
    fun reviewFirst(count: Int, minute: Int, usual: Int?): Boolean =
        count > 0 && usual != null && TimeOfDayRank.near(minute, usual)
}
