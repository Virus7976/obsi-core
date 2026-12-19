package app.obsi.core.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.obsi.core.R
import app.obsi.core.ReviewReminders
import app.obsi.core.link.Links

/**
 * The app icon's long-press menu, the same in every Obsi app: Continue (what you opened last, at your place),
 * Add, Review, Search, and Look up a word. They open the same screens the Continue widget's buttons open.
 * A shortcut can be dragged out onto the home screen as its own icon.
 *
 * The fixed ones are set when the app starts ([publish]); Continue follows what you opened last each time you
 * leave the app ([continueLast]), and only when it changed. Nothing runs in the background for them.
 */
object AppShortcuts {
    const val CONTINUE = "obsi-continue"
    const val ADD = "obsi-add"
    const val REVIEW = "obsi-review"
    const val SEARCH = "obsi-search"
    const val LOOKUP = "obsi-lookup"

    @Volatile private var lastContinue: String? = null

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
        val item = runCatching { source.recent(c, 1).firstOrNull() }.getOrNull()
        val key = item?.let { it.id + "\u0000" + it.title }
        if (key == lastContinue) return
        lastContinue = key
        runCatching {
            if (item == null) { ShortcutManagerCompat.removeDynamicShortcuts(c, listOf(CONTINUE)); return }
            val main = mainActivity(c) ?: return
            val open = Intent(Intent.ACTION_MAIN).setComponent(main).putExtra(Links.EXTRA_OPEN_ID, item.id)
            push(c, shortcut(c, CONTINUE, ShortcutText.CONTINUE, ShortcutText.continueLong(item.title), R.drawable.obsi_ic_sc_continue, open))
        }
    }

    private fun shortcut(c: Context, id: String, short: String, long: String, icon: Int, intent: Intent): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(c, id)
            .setShortLabel(short)
            .setLongLabel(long)
            .setIcon(IconCompat.createWithResource(c, icon))
            .setIntent(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            .setRank(ShortcutText.rank(id))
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

    /** Launchers cut a long label at about 25 characters. */
    const val LONG_MAX = 25

    /** The long label of Continue: the title of what you opened last, cut to fit. */
    fun continueLong(title: String): String {
        val t = title.trim().replace(Regex("""\s+"""), " ").ifBlank { return CONTINUE }
        return if (t.length <= LONG_MAX) t else t.take(LONG_MAX - 1).trimEnd() + "…"
    }

    /** Continue first, then Add, Review, Search, Look up a word. Launchers show about four. */
    fun rank(id: String): Int = when (id) {
        AppShortcuts.CONTINUE -> 0
        AppShortcuts.ADD -> 1
        AppShortcuts.REVIEW -> 2
        AppShortcuts.SEARCH -> 3
        else -> 4
    }
}
