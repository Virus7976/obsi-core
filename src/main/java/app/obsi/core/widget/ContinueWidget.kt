package app.obsi.core.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.obsi.core.ObsiApp
import app.obsi.core.R
import app.obsi.core.link.Links
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The lines the Continue widget shows, with no Android in them so they can be tested. Apps build their
 * rows with [timed] (videos, lessons) or [read] (articles, books).
 */
object ContinueText {
    /** About how many words a minute people read. The reader's "min left" uses the same. */
    const val WORDS_PER_MINUTE = 230

    /** "40% · 12 min left", "1 h 5 min left", or "" when nothing is known. [extra] goes first, like "Book". */
    fun line(progress: Float?, minutesLeft: Int?, extra: String = ""): String {
        val parts = ArrayList<String>()
        if (extra.isNotBlank()) parts += extra
        if (progress != null && progress >= 0.01f) parts += "${(progress * 100).toInt().coerceIn(1, 99)}%"
        if (minutesLeft != null && minutesLeft > 0) parts += if (minutesLeft >= 60) "${minutesLeft / 60} h ${minutesLeft % 60} min left" else "$minutesLeft min left"
        return parts.joinToString(" · ")
    }

    /** A video or lesson at [atSec] of [totalSec]. [lastAt]: when it was last played (ms), for the shared widget's order. */
    fun timed(id: String, title: String, atSec: Double, totalSec: Double, extra: String = "", lastAt: Long = 0L): WidgetItem {
        val p = if (totalSec > 0) (atSec / totalSec).toFloat().coerceIn(0f, 1f) else null
        val left = if (totalSec > 0) Math.ceil((totalSec - atSec).coerceAtLeast(0.0) / 60).toInt().coerceAtLeast(1) else null
        return WidgetItem(id, title, p, line(p, left, extra), lastAt)
    }

    /** An article or book at word [at] of [words]. [lastAt]: when it was last read (ms). */
    fun read(id: String, title: String, at: Int, words: Int, extra: String = "", lastAt: Long = 0L): WidgetItem {
        val p = if (words > 0) (at.toFloat() / words).coerceIn(0f, 1f) else null
        val left = if (words > 0) ((words - at).coerceAtLeast(0) + WORDS_PER_MINUTE - 1) / WORDS_PER_MINUTE else null
        return WidgetItem(id, title, p, line(p, left, extra), lastAt)
    }

    /**
     * How many rows fit in a widget [heightDp] tall: the "Continue" line takes about 42dp with the padding, each
     * row 48dp. One to three; two when the height is not known.
     */
    fun rows(heightDp: Int): Int = if (heightDp <= 0) 2 else ((heightDp - 42) / 48).coerceIn(1, 3)
}

/**
 * The Continue widget, one for all the Obsi player apps: up to three things to go on with, newest first, from
 * ObsiTube, ObsiRead and ObsiLearn together. Each row has its app's dot and opens in that app, at your place.
 *
 * Only one app shows it in the widget list ([NowShare.settle]); every app sends that one its things when you
 * leave it ([NowShare.publishContinue]), and it asks them all when it draws from scratch. No AI.
 */
class ContinueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        scope.launch {
            try {
                // Drawn first from what it knows, then again once every app has answered.
                draw(context, manager, ids)
                withTimeoutOrNull(8_000L) { NowShare.pullContinue(context) }
                draw(context, manager, ids)
            } finally { done.finish() }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        scope.launch { draw(context, manager, intArrayOf(id)) }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val ROW = intArrayOf(R.id.obsi_continue_row1, R.id.obsi_continue_row2, R.id.obsi_continue_row3)
        private val DOT = intArrayOf(R.id.obsi_continue_dot1, R.id.obsi_continue_dot2, R.id.obsi_continue_dot3)
        private val TITLE = intArrayOf(R.id.obsi_continue_title1, R.id.obsi_continue_title2, R.id.obsi_continue_title3)
        private val SUB = intArrayOf(R.id.obsi_continue_sub1, R.id.obsi_continue_sub2, R.id.obsi_continue_sub3)

        private fun ids(context: Context): IntArray =
            runCatching { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ContinueWidget::class.java)) }.getOrNull() ?: IntArray(0)

        /** Draws every Continue widget of this app again from what it knows. Cheap when there are none. */
        fun refresh(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) draw(context, AppWidgetManager.getInstance(context), ids)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val rows = NowShare.continueRows(context, NowShare.ROWS)
            for (wid in ids) {
                val views = if (Build.VERSION.SDK_INT >= 31) RemoteViews(
                    mapOf(
                        SizeF(110f, 90f) to build(context, wid, rows, 1),
                        SizeF(110f, 138f) to build(context, wid, rows, 2),
                        SizeF(110f, 186f) to build(context, wid, rows, 3),
                    ),
                ) else build(context, wid, rows, ContinueText.rows(height(manager, wid)))
                runCatching { manager.updateAppWidget(wid, views) }
            }
        }

        /** Before Android 12: the widget's height in portrait, or 0 when not known. */
        private fun height(manager: AppWidgetManager, wid: Int): Int =
            runCatching { manager.getAppWidgetOptions(wid).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) }.getOrDefault(0)

        private fun build(context: Context, wid: Int, rows: List<ContinueRow>, n: Int): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.obsi_widget_continue)
            v.setViewVisibility(R.id.obsi_continue_empty, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            for (i in 0 until 3) {
                val r = rows.getOrNull(i)?.takeIf { i < n }
                if (r == null) { v.setViewVisibility(ROW[i], View.GONE); continue }
                v.setViewVisibility(ROW[i], View.VISIBLE)
                v.setImageViewResource(DOT[i], PlayerWidget.dotOf(r.app))
                v.setTextViewText(TITLE[i], r.item.title.ifBlank { "Untitled" })
                val line = ContinuePick.line(r)
                v.setTextViewText(SUB[i], line)
                v.setContentDescription(ROW[i], listOf("Open ${r.item.title}", line).filter { it.isNotBlank() }.joinToString(", "))
                open(context, 40_000 + wid * 8 + i, r.app, r.item.id)?.let { v.setOnClickPendingIntent(ROW[i], it) }
            }
            // The card itself opens this app.
            open(context, 40_000 + wid * 8 + 7, null, null)?.let { v.setOnClickPendingIntent(android.R.id.background, it) }
            return v
        }

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /**
         * Opens [app] (this app when null) at item [id]. Each widget and row has its own request code, so none
         * overwrites another. Opening another app's start screen from a widget needs nothing from that app.
         */
        private fun open(context: Context, code: Int, app: ObsiApp?, id: String?): PendingIntent? {
            val pkg = app?.pkg ?: context.packageName
            val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (!id.isNullOrBlank()) i.putExtra(Links.EXTRA_OPEN_ID, id)
            return PendingIntent.getActivity(context, code, i, FLAGS)
        }
    }
}
