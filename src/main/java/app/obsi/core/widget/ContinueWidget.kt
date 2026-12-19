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
import app.obsi.core.Brand
import app.obsi.core.R
import app.obsi.core.link.Links
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    /** A video or lesson at [atSec] of [totalSec]. */
    fun timed(id: String, title: String, atSec: Double, totalSec: Double, extra: String = ""): WidgetItem {
        val p = if (totalSec > 0) (atSec / totalSec).toFloat().coerceIn(0f, 1f) else null
        val left = if (totalSec > 0) Math.ceil((totalSec - atSec).coerceAtLeast(0.0) / 60).toInt().coerceAtLeast(1) else null
        return WidgetItem(id, title, p, line(p, left, extra))
    }

    /** An article or book at word [at] of [words]. */
    fun read(id: String, title: String, at: Int, words: Int, extra: String = ""): WidgetItem {
        val p = if (words > 0) (at.toFloat() / words).coerceIn(0f, 1f) else null
        val left = if (words > 0) ((words - at).coerceAtLeast(0) + WORDS_PER_MINUTE - 1) / WORDS_PER_MINUTE else null
        return WidgetItem(id, title, p, line(p, left, extra))
    }

    /** How many rows fit: two in a 4x2 widget, three when it is taller. */
    fun rows(heightDp: Int): Int = if (heightDp >= TALL_DP) 3 else 2

    /** A widget at least this tall shows three rows. */
    const val TALL_DP = 220
}

/**
 * The Continue widget: up to three of this app's things you opened last, each with how far you are. Tap
 * one to open it at your place. Add and Search open those in the app. No AI.
 */
class ContinueWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        scope.launch { try { draw(context, manager, ids) } finally { done.finish() } }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        onUpdate(context, manager, intArrayOf(id))
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var soonJob: Job? = null

        private val ROW = intArrayOf(R.id.obsi_continue_row1, R.id.obsi_continue_row2, R.id.obsi_continue_row3)
        private val TITLE = intArrayOf(R.id.obsi_continue_title1, R.id.obsi_continue_title2, R.id.obsi_continue_title3)
        private val BAR = intArrayOf(R.id.obsi_continue_bar1, R.id.obsi_continue_bar2, R.id.obsi_continue_bar3)
        private val SUB = intArrayOf(R.id.obsi_continue_sub1, R.id.obsi_continue_sub2, R.id.obsi_continue_sub3)

        /** Which view wears which part of the app's theme. */
        private val LOOK: List<Pair<Int, WidgetLook.Part>> = listOf(
            R.id.obsi_continue_root to WidgetLook.Part.Surface,
            R.id.obsi_continue_empty to WidgetLook.Part.Muted,
            R.id.obsi_continue_label to WidgetLook.Part.Muted,
            R.id.obsi_continue_add to WidgetLook.Part.Pill,
            R.id.obsi_continue_search to WidgetLook.Part.Pill,
        ) + TITLE.map { it to WidgetLook.Part.Text } + BAR.map { it to WidgetLook.Part.Bar } + SUB.map { it to WidgetLook.Part.Muted }

        private fun ids(context: Context): IntArray =
            runCatching { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ContinueWidget::class.java)) }.getOrNull() ?: IntArray(0)

        /** Draws every Continue widget of this app again. Cheap when there are none. */
        suspend fun refresh(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) draw(context, AppWidgetManager.getInstance(context), ids)
        }

        /** Redraws a moment after the last of many quick changes. Does nothing when there is no widget. */
        fun soon(context: Context) {
            val app = context.applicationContext ?: return
            synchronized(this) {
                soonJob?.cancel()
                soonJob = scope.launch {
                    delay(1500)
                    if (ids(app).isNotEmpty()) runCatching { refresh(app) }
                }
            }
        }

        private suspend fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val source = context.applicationContext as? WidgetSource
            val items = source?.let { s -> runCatching { s.recent(context, 3) }.getOrNull() }.orEmpty().take(3)
            for (wid in ids) {
                val views = if (Build.VERSION.SDK_INT >= 31) RemoteViews(
                    mapOf(
                        SizeF(180f, 110f) to build(context, wid, items, 2),
                        SizeF(180f, ContinueText.TALL_DP.toFloat()) to build(context, wid, items, 3),
                    ),
                ) else build(context, wid, items, ContinueText.rows(height(manager, wid)))
                runCatching { manager.updateAppWidget(wid, views) }
            }
        }

        /** Before Android 12: the widget's height in portrait, or 0 when not known. */
        private fun height(manager: AppWidgetManager, wid: Int): Int =
            runCatching { manager.getAppWidgetOptions(wid).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) }.getOrDefault(0)

        private fun build(context: Context, wid: Int, items: List<WidgetItem>, rows: Int): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.obsi_widget_continue)
            v.setViewVisibility(R.id.obsi_continue_empty, if (items.isEmpty()) View.VISIBLE else View.GONE)
            for (i in 0 until 3) {
                val item = items.getOrNull(i)?.takeIf { i < rows }
                if (item == null) { v.setViewVisibility(ROW[i], View.GONE); continue }
                v.setViewVisibility(ROW[i], View.VISIBLE)
                v.setTextViewText(TITLE[i], item.title.ifBlank { "Untitled" })
                if (item.progress != null) {
                    v.setViewVisibility(BAR[i], View.VISIBLE)
                    v.setProgressBar(BAR[i], 100, (item.progress * 100).toInt().coerceIn(0, 100), false)
                } else v.setViewVisibility(BAR[i], View.GONE)
                if (item.subtitle.isBlank()) v.setViewVisibility(SUB[i], View.GONE)
                else { v.setViewVisibility(SUB[i], View.VISIBLE); v.setTextViewText(SUB[i], item.subtitle) }
                v.setContentDescription(ROW[i], listOf("Open ${item.title}", item.subtitle).filter { it.isNotBlank() }.joinToString(", "))
                launch(context, 40_000 + wid * 8 + i) { it.putExtra(Links.EXTRA_OPEN_ID, item.id) }?.let { v.setOnClickPendingIntent(ROW[i], it) }
            }
            v.setTextViewText(R.id.obsi_continue_label, "Continue in ${Brand.app.title}")
            launch(context, 40_000 + wid * 8 + 5) { it.putExtra(WidgetActions.EXTRA, WidgetActions.ADD) }?.let { v.setOnClickPendingIntent(R.id.obsi_continue_add, it) }
            launch(context, 40_000 + wid * 8 + 6) { it.putExtra(WidgetActions.EXTRA, WidgetActions.SEARCH) }?.let { v.setOnClickPendingIntent(R.id.obsi_continue_search, it) }
            launch(context, 40_000 + wid * 8 + 7) { }?.let { v.setOnClickPendingIntent(R.id.obsi_continue_root, it) }
            WidgetLook.paint(context, v, LOOK)
            return v
        }

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /** Opens this app with [extras]. Each widget and button has its own request code, so none overwrites another. */
        private fun launch(context: Context, code: Int, extras: (Intent) -> Unit): PendingIntent? {
            val i = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            extras(i)
            return PendingIntent.getActivity(context, code, i, FLAGS)
        }
    }
}
