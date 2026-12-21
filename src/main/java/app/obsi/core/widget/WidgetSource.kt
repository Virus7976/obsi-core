package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import app.obsi.core.data.HighlightReviews
import app.obsi.core.data.ReviewCards
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the Review and Continue widgets need from the app. Each app's Application class is one.
 * All the widget work is in core; the app only lists its own things.
 */
interface WidgetSource {
    /** Up to [n] of this app's items you opened last, newest first. Called off the main thread. */
    suspend fun recent(context: Context, n: Int): List<WidgetItem>

    /** This app's review schedule and its highlights, for the Review widget. Saved words are added by core. */
    fun reviewDeck(): WidgetDeck

    /** The short word on the app icon's Continue shortcut, in this app's own voice: "Watch", "Read", "Continue". */
    val continueWord: String get() = ShortcutText.CONTINUE

    /**
     * True puts Review first in the app icon's menu, with "12 cards waiting", around the hour you usually review.
     * For an app where Review is the daily habit (ObsiLearn); the others keep Review in its usual place.
     */
    val reviewAtUsualHour: Boolean get() = false
}

/**
 * One row of the Continue widget. [progress] is 0 to 1, or null when it is not known. [subtitle] is the
 * short line under the title, like "40% · 12 min left". [id] opens it at your place in this app. [at] is when
 * it was last played or read (wall clock, ms), so the shared widget can put every app's rows in one order;
 * 0 when not known.
 */
data class WidgetItem(val id: String, val title: String, val progress: Float?, val subtitle: String, val at: Long = 0L)

/** One highlight the Review widget can show. [id] is its review card id. */
data class WidgetCard(val id: String, val text: String, val note: String, val source: String, val madeAt: Long)

/** An app's review schedule with every highlight it can show. */
class WidgetDeck(val cards: ReviewCards, val highlights: List<WidgetCard>)

/** The deck for the Review widget, from an app's schedule and items. [title] names where a highlight is from. */
fun <S> HighlightReviews<S>.widgetDeck(items: List<S>, title: (S) -> String): WidgetDeck =
    WidgetDeck(this, all(items).map { WidgetCard(it.highlight.id, it.highlight.text, it.highlight.note, title(it.item), it.madeAt) })

/**
 * The Add and Search buttons of the Continue widget. They open the app with [EXTRA] set; the app's
 * MainActivity passes the intent to [take], and its home screen opens the Add or Search sheet and clears [asked].
 */
object WidgetActions {
    const val EXTRA = "app.obsi.WIDGET"
    const val ADD = "add"
    const val SEARCH = "search"

    /** What a widget asked the app to open: [ADD], [SEARCH] or null. */
    val asked = MutableStateFlow<String?>(null)

    /** Reads the widget's ask from [intent], once. */
    fun take(intent: Intent?) {
        val a = intent?.getStringExtra(EXTRA) ?: return
        intent.removeExtra(EXTRA)
        if (a == ADD || a == SEARCH) asked.value = a
    }
}
