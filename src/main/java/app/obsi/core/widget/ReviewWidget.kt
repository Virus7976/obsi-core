package app.obsi.core.widget

import app.obsi.core.ReviewCount
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.obsi.core.ObsiHost
import app.obsi.core.R
import app.obsi.core.ReviewReminders
import app.obsi.core.data.AppSettings
import app.obsi.core.data.Cloze
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.VocabReview
import app.obsi.core.data.Vocabulary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Review widget: this app's next card. Show answer turns it over; Again and Got it grade it with
 * Review's own schedule and show the next card, all without opening the app. The header opens Review.
 * Shows this app's highlights and your saved words. No AI.
 */
class ReviewWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        scope.launch { try { draw(context, manager, ids) } finally { done.finish() } }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        onUpdate(context, manager, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val e = prefs(context).edit()
        ids.forEach { e.remove(KEY + it) }
        e.apply()
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_REVEAL && action != ACTION_GRADE) return super.onReceive(context, intent)
        val wid = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val cardId = intent.getStringExtra(EXTRA_CARD) ?: return
        val done = goAsync()
        scope.launch {
            try {
                if (action == ACTION_REVEAL) prefs(context).edit().putString(KEY + wid, cardId).apply()
                else {
                    prefs(context).edit().remove(KEY + wid).apply()
                    grade(context, cardId, intent.getIntExtra(EXTRA_GRADE, ReviewCards.GOOD))
                }
                refresh(context)
            } finally { done.finish() }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val ACTION_REVEAL = "app.obsi.core.widget.REVIEW_REVEAL"
        private const val ACTION_GRADE = "app.obsi.core.widget.REVIEW_GRADE"
        private const val EXTRA_CARD = "app.obsi.core.widget.CARD"
        private const val EXTRA_GRADE = "app.obsi.core.widget.GRADE"
        private const val PREFS = "obsi-widget-review"
        /** Per widget: the card whose answer is showing. */
        private const val KEY = "revealed-"
        private var soonJob: Job? = null

        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun ids(context: Context): IntArray =
            runCatching { AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ReviewWidget::class.java)) }.getOrNull() ?: IntArray(0)

        /** Draws every Review widget of this app again. Cheap when there are none. */
        suspend fun refresh(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) draw(context, AppWidgetManager.getInstance(context), ids)
        }

        /** Redraws a moment after the last of many quick changes, like answers in Review. Does nothing when there is no widget. */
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

        /** [total] is the header's count: [pick]'s cards and the other apps' ([others]), the one count every place shows. */
        private class Loaded(val pick: ReviewPick.Pick, val schedule: Map<String, ReviewCard>, val deck: WidgetDeck?, val settings: AppSettings, val total: Int = pick.total)

        private fun load(context: Context, now: Long, others: Int = 0): Loaded {
            val app = context.applicationContext
            val deck = (app as? WidgetSource)?.let { runCatching { it.reviewDeck() }.getOrNull() }
            val words = runCatching { Vocabulary.get(app).words.value }.getOrDefault(emptyList())
            val settings = (app as? ObsiHost)?.settings?.value ?: AppSettings()
            val cards = deck?.highlights.orEmpty().map { ReviewPick.of(it) } + VocabReview.studying(words).map { ReviewPick.of(it) }
            val schedule = deck?.cards?.cards?.value.orEmpty() + VocabReview.cards(words)
            val pick = ReviewPick.pick(cards, schedule, now, settings.reviewNewPerDay, settings.reviewMaxPerDay)
            val total = if (others == 0) pick.total
                else ReviewCount.count(cards.map { it.id to it.madeAt }, schedule, others, now, settings.reviewNewPerDay, settings.reviewMaxPerDay)
            return Loaded(pick, schedule, deck, settings, total)
        }

        /** Grades [cardId] the way Review does, when it is still one of today's cards. Otherwise does nothing. */
        private fun grade(context: Context, cardId: String, grade: Int) {
            val now = System.currentTimeMillis()
            val l = load(context, now)
            if (cardId !in l.pick.dueIds) return
            val g = if (grade == ReviewCards.AGAIN) ReviewCards.AGAIN else ReviewCards.GOOD
            if (VocabReview.isWord(cardId)) {
                val vocab = Vocabulary.get(context)
                val w = vocab.words.value.firstOrNull { VocabReview.id(it) == cardId } ?: return
                vocab.schedule(w.key, ReviewCards.answer(l.schedule[cardId], cardId, g, now))
            } else l.deck?.cards?.answer(cardId, g, now)
        }

        private suspend fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val now = System.currentTimeMillis()
            // The other apps' number as last heard: a widget never starts the other apps to ask.
            val others = ReviewCount.othersCached(context)
            val l = runCatching { load(context, now, others) }.getOrNull()
            // Nothing to show now: draw again when the next card is ready. Either way, draw again as the day
            // turns over, when new cards come due. This alarm is the only time the widget wakes by itself.
            val dayTurn = ReviewCards.nextDayStart(now)
            wakeAt(context, minOf(l?.pick?.takeIf { it.card == null }?.nextAt ?: dayTurn, dayTurn))
            val p = prefs(context)
            for (wid in ids) {
                val revealed = l?.pick?.card?.id?.let { it == p.getString(KEY + wid, null) } == true
                val views = if (Build.VERSION.SDK_INT >= 31) RemoteViews(
                    mapOf(SizeF(180f, 110f) to build(context, wid, l, revealed, now, compact = true), SizeF(180f, 200f) to build(context, wid, l, revealed, now, compact = false)),
                ) else build(context, wid, l, revealed, now, compact = tooShort(manager, wid))
                runCatching { manager.updateAppWidget(wid, views) }
            }
        }

        /** Before Android 12: a widget less than 200dp tall gets the short card. */
        private fun tooShort(manager: AppWidgetManager, wid: Int): Boolean =
            runCatching { manager.getAppWidgetOptions(wid).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) in 1 until 200 }.getOrDefault(true)

        private fun build(context: Context, wid: Int, l: Loaded?, revealed: Boolean, now: Long, compact: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.obsi_widget_review)
            val card = l?.pick?.card
            v.setTextViewText(R.id.obsi_review_count, ReviewPick.count(l?.total ?: 0))
            open(context)?.let { v.setOnClickPendingIntent(R.id.obsi_review_count, it) }
            fun show(id: Int, text: CharSequence?) {
                if (text.isNullOrBlank()) v.setViewVisibility(id, View.GONE)
                else { v.setTextViewText(id, text); v.setViewVisibility(id, View.VISIBLE) }
            }
            if (card == null || l == null) {
                show(R.id.obsi_review_ask, null)
                v.setTextViewText(R.id.obsi_review_front, "All done for today")
                v.setInt(R.id.obsi_review_front, "setMaxLines", 2)
                show(R.id.obsi_review_answer, null)
                show(R.id.obsi_review_detail, ReviewPick.next(l?.pick?.nextAt, now))
                show(R.id.obsi_review_source, null)
                v.setViewVisibility(R.id.obsi_review_show, View.GONE)
                v.setViewVisibility(R.id.obsi_review_grade, View.GONE)
                open(context)?.let { v.setOnClickPendingIntent(R.id.obsi_review_body, it) }
                WidgetLook.paint(context, v, LOOK)
                return v
            }
            val gap = if (card.kind == ReviewPick.HIGHLIGHT && l.settings.reviewRecall && card.text.isNotBlank()) {
                val turn = l.schedule[card.id]?.takeIf { it.kind == ReviewCard.REVIEW }?.step ?: 0
                runCatching { Cloze.turn(card.text, Cloze.saved(context, card.id, card.text), turn) }.getOrNull()
            } else null
            val face = ReviewPick.face(card, gap)
            val (text, range) = ReviewPick.shown(face, revealed)
            val front = SpannableString(text)
            if (range != null) {
                front.setSpan(StyleSpan(Typeface.BOLD), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (revealed) front.setSpan(UnderlineSpan(), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            show(R.id.obsi_review_ask, face.ask.takeIf { !revealed || face.gap != null })
            v.setTextViewText(R.id.obsi_review_front, front)
            v.setInt(R.id.obsi_review_front, "setMaxLines", when { compact && revealed -> 2; compact -> 3; revealed -> 4; else -> 6 })
            show(R.id.obsi_review_answer, face.answer.takeIf { revealed })
            show(R.id.obsi_review_detail, face.detail.takeIf { revealed && !compact })
            show(R.id.obsi_review_source, face.source.takeIf { revealed })
            v.setViewVisibility(R.id.obsi_review_show, if (revealed) View.GONE else View.VISIBLE)
            v.setViewVisibility(R.id.obsi_review_grade, if (revealed) View.VISIBLE else View.GONE)
            if (revealed) {
                v.setOnClickPendingIntent(R.id.obsi_review_again, act(context, wid, ACTION_GRADE, card.id, ReviewCards.AGAIN))
                v.setOnClickPendingIntent(R.id.obsi_review_good, act(context, wid, ACTION_GRADE, card.id, ReviewCards.GOOD))
                open(context)?.let { v.setOnClickPendingIntent(R.id.obsi_review_body, it) }
            } else {
                val reveal = act(context, wid, ACTION_REVEAL, card.id, 0)
                v.setOnClickPendingIntent(R.id.obsi_review_show, reveal)
                v.setOnClickPendingIntent(R.id.obsi_review_body, reveal)
            }
            WidgetLook.paint(context, v, LOOK)
            return v
        }

        /** Which view wears which part of the app's theme. Again is a pill with plain text; Got it is the filled one. */
        private val LOOK = listOf(
            R.id.obsi_review_root to WidgetLook.Part.Surface,
            R.id.obsi_review_count to WidgetLook.Part.Pill,
            R.id.obsi_review_ask to WidgetLook.Part.Muted,
            R.id.obsi_review_front to WidgetLook.Part.Text,
            R.id.obsi_review_answer to WidgetLook.Part.AccentText,
            R.id.obsi_review_detail to WidgetLook.Part.Text,
            R.id.obsi_review_source to WidgetLook.Part.Muted,
            R.id.obsi_review_show to WidgetLook.Part.Pill,
            R.id.obsi_review_again to WidgetLook.Part.Pill,
            R.id.obsi_review_again to WidgetLook.Part.Text,
            R.id.obsi_review_good to WidgetLook.Part.Button,
        )

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /** One inexact alarm (no permission needed) that redraws every Review widget at [at]. Null clears it. */
        private fun wakeAt(context: Context, at: Long?) {
            val alarms = context.getSystemService(android.app.AlarmManager::class.java) ?: return
            val i = Intent(context, ReviewWidget::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids(context))
            val p = PendingIntent.getBroadcast(context, 19_998, i, FLAGS)
            alarms.cancel(p)
            if (at == null || ids(context).isEmpty()) return
            // A minute late at least, so the card is surely due when it draws.
            runCatching { alarms.set(android.app.AlarmManager.RTC, maxOf(at, System.currentTimeMillis()) + 60_000L, p) }
        }

        /** A tap that comes back to this widget. Each widget and button has its own request code, so none overwrites another. */
        private fun act(context: Context, wid: Int, action: String, cardId: String, grade: Int): PendingIntent {
            val i = Intent(context, ReviewWidget::class.java).setAction(action)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, wid).putExtra(EXTRA_CARD, cardId).putExtra(EXTRA_GRADE, grade)
            val k = when { action == ACTION_REVEAL -> 0; grade == ReviewCards.AGAIN -> 1; else -> 2 }
            return PendingIntent.getBroadcast(context, 20_000 + wid * 4 + k, i, FLAGS)
        }

        /** Opens this app's Review. */
        private fun open(context: Context): PendingIntent? {
            val i = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra(ReviewReminders.EXTRA_REVIEW, true)
            return PendingIntent.getActivity(context, 19_999, i, FLAGS)
        }
    }
}
