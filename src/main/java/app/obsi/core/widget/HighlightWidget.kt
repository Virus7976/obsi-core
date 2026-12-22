package app.obsi.core.widget

import app.obsi.core.ReviewCount
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.R
import app.obsi.core.data.Activity
import app.obsi.core.link.Links
import app.obsi.core.share.SharedHighlight
import app.obsi.core.share.SharedReview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * The home-screen widget: one of your highlights each day from every Obsi app, your streak and
 * time today, and how many highlights wait for review. Tap the highlight to see it as a card: share it,
 * open it where it is, or review.
 * No AI.
 */
class HighlightWidget : AppWidgetProvider() {
    /** The New highlight button: another one now, from every Obsi app, kept until the day turns over. */
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NEXT) return super.onReceive(context, intent)
        val done = goAsync()
        scope.launch {
            try {
                val p = shownPrefs(context)
                val today = LocalDate.now().toString()
                val shift = if (p.getString("day", null) == today) p.getInt("shift", 0) + 1 else 1
                p.edit().putString("day", today).putInt("shift", shift).apply()
                refresh(context, live = true)
            } finally { done.finish() }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        scope.launch {
            // From the system (added, or the day turned over): drawn from what is kept, starting no other app.
            try { draw(context, manager, ids, live = false); wakeAtDayTurn(context, ids.isNotEmpty()) } finally { done.finish() }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Draws every widget of this app again. Cheap when there are none. [live] asks the other Obsi apps for
         * their highlights and time, which starts any that is not running: only when you just left this app.
         */
        suspend fun refresh(context: Context, live: Boolean = true) {
            val m = AppWidgetManager.getInstance(context)
            val ids = m.getAppWidgetIds(ComponentName(context, HighlightWidget::class.java))
            if (ids.isNotEmpty()) draw(context, m, ids, live)
            wakeAtDayTurn(context, ids.isNotEmpty())
        }

        private fun prefs(context: Context) = context.getSharedPreferences("obsi-highlight-widget", Context.MODE_PRIVATE)
        /** What New highlight showed today: how many times it was tapped, and the highlight, for the draws after. */
        private fun shownPrefs(context: Context) = context.getSharedPreferences("obsi-highlight-widget-shown", Context.MODE_PRIVATE)
        private const val NEXT = "app.obsi.core.widget.HIGHLIGHT_NEXT"

        private fun keepShown(context: Context, h: SharedHighlight) {
            shownPrefs(context).edit().putString("app", h.app.name).putString("item", h.itemId).putString("title", h.itemTitle)
                .putString("text", h.text).putString("at", h.at).putString("place", h.place).apply()
        }

        /** Today's New highlight pick, or null when it was not tapped today. */
        private fun shown(context: Context, day: LocalDate): Pair<Int, SharedHighlight?>? {
            val p = shownPrefs(context)
            if (p.getString("day", null) != day.toString()) return null
            val from = p.getString("app", null)?.let { n -> ObsiApp.entries.firstOrNull { it.name == n } }
            val h = from?.let { SharedHighlight(it, p.getString("item", "").orEmpty(), p.getString("title", "").orEmpty(), p.getString("text", "").orEmpty(), "", 0L, p.getString("at", "").orEmpty(), p.getString("place", "").orEmpty(), 0L) }
            return p.getInt("shift", 0) to h
        }

        /**
         * The next day's highlight and the streak, worked out on a live draw, so the draw as the day turns
         * over shows them without asking the other apps.
         */
        private fun keepForTomorrow(context: Context, h: SharedHighlight?, streak: Int, day: LocalDate) {
            val e = prefs(context).edit().clear().putString("day", day.toString()).putInt("streak", streak)
            if (h != null) e.putString("app", h.app.name).putString("item", h.itemId).putString("title", h.itemTitle)
                .putString("text", h.text).putString("at", h.at).putString("place", h.place)
            e.apply()
        }

        /** What [keepForTomorrow] kept for [day], or null. */
        private fun kept(context: Context, day: LocalDate): Pair<SharedHighlight?, Int>? {
            val p = prefs(context)
            if (p.getString("day", null) != day.toString()) return null
            val from = p.getString("app", null)?.let { n -> ObsiApp.entries.firstOrNull { it.name == n } }
            val h = from?.let { SharedHighlight(it, p.getString("item", "").orEmpty(), p.getString("title", "").orEmpty(), p.getString("text", "").orEmpty(), "", 0L, p.getString("at", "").orEmpty(), p.getString("place", "").orEmpty(), 0L) }
            return h to p.getInt("streak", 0)
        }

        /** One alarm as the day turns over, delivered when the phone is next awake: a new highlight each day. */
        private fun wakeAtDayTurn(context: Context, any: Boolean) {
            val alarms = context.getSystemService(android.app.AlarmManager::class.java) ?: return
            val m = AppWidgetManager.getInstance(context)
            val i = Intent(context, HighlightWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, m.getAppWidgetIds(ComponentName(context, HighlightWidget::class.java)))
            val p = PendingIntent.getBroadcast(context, 19_997, i, FLAGS)
            alarms.cancel(p)
            if (!any) return
            val next = LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            runCatching { alarms.set(android.app.AlarmManager.RTC, next + 60_000L, p) }
        }

        /** The highlight for [day]: the same one all day, a new one each day, short enough to read at a glance. */
        fun pick(all: List<SharedHighlight>, day: LocalDate, shift: Int = 0): SharedHighlight? {
            val good = all.filter { it.text.length in 12..420 }.sortedBy { it.key.ifBlank { it.text } }
            val list = good.ifEmpty { all.filter { it.text.isNotBlank() } }
            if (list.isEmpty()) return null
            val i = Math.floorMod((day.toEpochDay() * 2654435761L).toInt() + shift, list.size)
            return list[i]
        }

        private suspend fun draw(context: Context, manager: AppWidgetManager, ids: IntArray, live: Boolean) {
            val today = LocalDate.now()
            // Live: every app's days and highlights. Otherwise only this app's, and what a live draw kept for today.
            val data = runCatching { if (live) Activity.raw(context) else Activity.own(context) }.getOrNull()
            val stats = data?.let { runCatching { Activity.build(it.days, it.highlights) }.getOrNull() }
            // The one Review count, the same as the Home badge and Review itself; the other apps' part as last heard.
            val due = runCatching { ReviewCount.todayCached(context) }.getOrDefault(0)
            val keep = if (live) null else kept(context, today)
            // New highlight was tapped today: its pick, worked out on a live draw and kept for the quiet draws after.
            val tapped = shown(context, today)
            val h = when {
                tapped != null && live && data != null -> pick(data.highlights, today, tapped.first)?.also { keepShown(context, it) }
                tapped?.second != null -> tapped.second
                else -> keep?.first ?: data?.let { pick(it.highlights, today) }
            }
            if (live && data != null) keepForTomorrow(context, pick(data.highlights, today.plusDays(1)), stats?.streak ?: 0, today.plusDays(1))
            val streak = maxOf(stats?.streak ?: 0, keep?.second ?: 0)
            val todaySec = stats?.week?.lastOrNull()?.second?.values?.sum() ?: 0

            val v = RemoteViews(context.packageName, R.layout.obsi_widget)
            val top = buildList {
                add(if (todaySec >= 60) "Today ${Activity.duration(todaySec)}" else "Today")
                streak.takeIf { it > 1 }?.let { add("$it-day streak") }
            }.joinToString("  ·  ")
            v.setTextViewText(R.id.obsi_widget_top, top)
            if (h != null) {
                v.setTextViewText(R.id.obsi_widget_quote, "“" + h.text.trim().replace(Regex("""\s+"""), " ") + "”")
                v.setTextViewText(R.id.obsi_widget_source, listOf(h.itemTitle, h.place, h.app.title).filter { it.isNotBlank() }.distinct().joinToString("  ·  "))
                v.setViewVisibility(R.id.obsi_widget_source, View.VISIBLE)
                open(context, h)?.let { v.setOnClickPendingIntent(R.id.obsi_widget_quote_box, it) }
            } else {
                v.setTextViewText(R.id.obsi_widget_quote, "Your highlights show here, one each day.")
                v.setViewVisibility(R.id.obsi_widget_source, View.GONE)
                home(context, review = false)?.let { v.setOnClickPendingIntent(R.id.obsi_widget_quote_box, it) }
            }
            if (due > 0) {
                v.setTextViewText(R.id.obsi_widget_review, if (due == 1) "1 to review" else "$due to review")
                v.setViewVisibility(R.id.obsi_widget_review, View.VISIBLE)
                home(context, review = true)?.let { v.setOnClickPendingIntent(R.id.obsi_widget_review, it) }
            } else v.setViewVisibility(R.id.obsi_widget_review, View.GONE)
            home(context, review = false)?.let { v.setOnClickPendingIntent(R.id.obsi_widget_root, it) }
            v.setOnClickPendingIntent(R.id.obsi_widget_next, PendingIntent.getBroadcast(context, 4, Intent(context, HighlightWidget::class.java).setAction(NEXT), FLAGS))
            WidgetLook.paint(context, v, LOOK)
            manager.updateAppWidget(ids, v)
        }

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /** Which view wears which part of the app's theme. */
        private val LOOK = listOf(
            R.id.obsi_widget_root to WidgetLook.Part.Surface,
            R.id.obsi_widget_top to WidgetLook.Part.Muted,
            R.id.obsi_widget_rule to WidgetLook.Part.Rule,
            R.id.obsi_widget_quote to WidgetLook.Part.Text,
            R.id.obsi_widget_source to WidgetLook.Part.Muted,
            R.id.obsi_widget_review to WidgetLook.Part.Pill,
            R.id.obsi_widget_next to WidgetLook.Part.MutedIcon,
        )

        private fun home(context: Context, review: Boolean): PendingIntent? {
            val i = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (review) i.putExtra("review", true)
            return PendingIntent.getActivity(context, if (review) 2 else 1, i, FLAGS)
        }

        /** Shows the highlight as a card, with Share, Open where it is and Review. */
        private fun open(context: Context, h: SharedHighlight): PendingIntent? =
            PendingIntent.getActivity(context, 3, HighlightCardActivity.intent(context, h), FLAGS)
    }
}
