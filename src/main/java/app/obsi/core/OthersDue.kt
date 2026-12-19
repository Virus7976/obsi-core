package app.obsi.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.obsi.core.share.SharedHighlights
import app.obsi.core.share.SharedReview
import app.obsi.core.widget.HighlightWidget
import app.obsi.core.widget.ReviewWidget

/**
 * How many Review cards each other Obsi app sends, as last heard, kept on this phone.
 *
 * Widgets used to ask the other apps every hour, which started up to three apps each time in the
 * background. Now each app tells the others its number when it changes ([tell], when you leave it), and a
 * widget reads what it was told. An app on screen still asks ([ReviewCount.others]) and keeps the answer.
 */
object OthersDue {
    private const val PREFS = "obsi-others-due"
    private const val SENT = "sent"
    /** The share door's call() method that takes another app's number. */
    const val METHOD = "dueCount"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(context: Context, from: ObsiApp): Int = prefs(context).getInt(from.name, 0)

    /** Keeps [count] for [from]. True when it is a new number. */
    fun put(context: Context, from: ObsiApp, count: Int): Boolean {
        val p = prefs(context)
        if (p.contains(from.name) && p.getInt(from.name, 0) == count) return false
        p.edit().putInt(from.name, count.coerceAtLeast(0)).apply()
        return true
    }

    /** True when [count] should be sent: it differs from what was sent last. Pure, for the tests. */
    fun shouldSend(lastSent: Int?, count: Int): Boolean = lastSent == null || lastSent != count

    /**
     * Tells the other Obsi apps on the phone this app's number, when it changed since the last time. Only
     * then: each one that is not running is started for a moment to take it. Call when the app is left.
     */
    fun tell(context: Context) {
        val ctx = context.applicationContext
        scope.launch {
            // No schedule made yet in this app: its number is not known, so nothing is sent.
            if (app.obsi.core.data.ReviewCards.current == null) return@launch
            val count = runCatching { SharedReview.picked().size }.getOrNull() ?: return@launch
            val p = prefs(ctx)
            val last = if (p.contains(SENT)) p.getInt(SENT, 0) else null
            if (!shouldSend(last, count)) return@launch
            var allOk = true
            Brand.others.filter { it.installed(ctx) }.forEach { other ->
                val ok = runCatching {
                    val uri = android.net.Uri.parse("content://${SharedHighlights.authority(other)}")
                    ctx.contentResolver.call(uri, METHOD, Brand.app.name, android.os.Bundle().apply { putInt("count", count) })
                }.isSuccess
                if (!ok) allOk = false
            }
            // An app that could not be told hears it next time, because the number is sent again.
            if (allOk) p.edit().putInt(SENT, count).apply()
        }
    }

    /** Another app told us its number ([METHOD]). The widgets that show it are drawn again, with no asking. */
    internal fun told(context: Context, fromName: String?, count: Int) {
        val from = ObsiApp.entries.firstOrNull { it.name == fromName } ?: return
        if (from == Brand.app || !put(context, from, count)) return
        val ctx = context.applicationContext
        scope.launch {
            runCatching { ReviewWidget.refresh(ctx) }
            runCatching { HighlightWidget.refresh(ctx, live = false) }
        }
    }
}
