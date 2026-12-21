package app.obsi.core.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.R
import app.obsi.core.link.Links
import app.obsi.core.player.PlayerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The "Now playing" home-screen widget, one for all the Obsi player apps: what plays in whichever app played
 * last (ObsiTube, ObsiRead, ObsiLearn), or the last one played, which Play goes on with. Its buttons act on
 * that app's player; the title opens that app at what plays.
 *
 * Only one app shows it in the widget list ([NowShare.settle]); every app sends that one what it plays
 * ([NowShare.publishNow]). Three sizes: one row with Play (2x1), one row with Back, Play and Forward (4x1),
 * and the full card with progress and every button (4x2). The look is ObsiTime's widgets: the phone's own
 * colours and font, round buttons, the app's coloured dot.
 *
 * Declare it in each app that plays something; the app's Application is a [WidgetPlayerApp], or a [PlayerApp].
 * No AI.
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        watch(context)
        draw(context, manager, ids)
        // Placed, the phone restarted or the app updated: ask every app what it plays, then draw again.
        val done = goAsync()
        scope.launch(Dispatchers.IO) {
            try { withTimeoutOrNull(8_000L) { NowShare.pullNow(context) } } finally {
                runCatching { draw(context, manager, ids) }
                done.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        draw(context, manager, intArrayOf(id))
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Widgets drawn before the shared widget had their buttons here: they still work until the first redraw.
        if (intent.action in ACTIONS) { PlayerButtons.act(context, intent.action.orEmpty(), goAsync()); return }
        super.onReceive(context, intent)
    }

    companion object {
        private const val PREFIX = "app.obsi.core.widget.player."
        const val ACTION_TOGGLE = PREFIX + "TOGGLE"
        const val ACTION_BACK = PREFIX + "BACK"
        const val ACTION_FORWARD = PREFIX + "FORWARD"
        const val ACTION_NEXT = PREFIX + "NEXT"
        const val ACTION_HIGHLIGHT = PREFIX + "HIGHLIGHT"
        internal val ACTIONS = setOf(ACTION_TOGGLE, ACTION_BACK, ACTION_FORWARD, ACTION_NEXT, ACTION_HIGHLIGHT)

        /**
         * While playing, the app sends where it is this often, so the progress bar moves and the widget knows it
         * still plays. The time itself ticks on its own on the widget. Paused, nothing runs.
         */
        const val TICK_MS = 30_000L

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var watching: Job? = null

        /** True while the screen is on. No one sees a widget with the screen off, so it stops sending then. */
        private val screenOn = kotlinx.coroutines.flow.MutableStateFlow(true)
        private var screenWatch: BroadcastReceiver? = null

        /** Follows the screen going on and off. Sends again the moment it comes on, so the widget is right. */
        private fun watchScreen(app: Context) {
            if (screenWatch != null) return
            screenOn.value = runCatching { app.getSystemService(android.os.PowerManager::class.java)?.isInteractive }.getOrNull() ?: true
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.action) {
                        Intent.ACTION_SCREEN_OFF -> screenOn.value = false
                        Intent.ACTION_SCREEN_ON -> { screenOn.value = true; NowShare.publishNow(app) }
                    }
                }
            }
            val filter = android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            // Screen on/off are system broadcasts: they reach a not-exported receiver too.
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
                else app.registerReceiver(r, filter)
                screenWatch = r
            }
        }
        private val cache = HashMap<String, WidgetPlayer>()

        /**
         * The app's player for the widget, or null when the app has none. In an app that plays videos it also
         * shows a movie you follow (see [MovieWidgetPlayer]), so the widget is never stuck on an old video.
         */
        fun playerOf(context: Context): WidgetPlayer? {
            val app = context.applicationContext
            val own = (app as? WidgetPlayerApp)?.widgetPlayer
                ?: (app as? PlayerApp)?.let { media -> cache.getOrPut("media") { MediaWidgetPlayer(media) } }
                ?: return null
            if (!Brand.app.timed) return own
            return cache.getOrPut("movie") { MovieWidgetPlayer(app, own) }
        }

        private fun ids(context: Context): IntArray = runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))
        }.getOrDefault(IntArray(0))

        /** What this app plays changed: tells the widget, wherever it is. Safe from any thread. */
        fun refresh(context: Context) = NowShare.publishNow(context)

        /** Draws this app's widgets again from what it was told. Cheap when there are none. */
        internal fun redraw(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) draw(context, AppWidgetManager.getInstance(context), ids)
        }

        /**
         * Keeps the widget in step with this app's player for as long as the app runs: sent on play, pause and a
         * new title, and every [TICK_MS] while playing. Safe to call many times. The player services call it when
         * they start, and so does every widget tap.
         */
        fun watch(context: Context) {
            if (watching?.isActive == true) return
            val app = context.applicationContext
            val p = playerOf(app) ?: return
            watchScreen(app)
            watching = scope.launch {
                p.changes().collectLatest {
                    NowShare.publishNow(app)
                    while (p.now().playing) {
                        delay(TICK_MS)
                        // Screen off: wait for it to come on (that sends) instead of sending for no one.
                        if (!screenOn.value) { screenOn.first { it }; continue }
                        NowShare.publishNow(app)
                    }
                }
            }
        }

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun button(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(context, code, Intent(context, PlayerButtons::class.java).setAction(action), FLAGS)

        /**
         * The buttons for [a], made by this app so a tap on any app's widget runs here, as this app. [openIntent]
         * is the player's own "open at what plays", or null for this app opened at [a]'s item.
         */
        internal fun buttons(context: Context, a: AppNow, openIntent: Intent?): NowShare.Buttons {
            val live = a.kind == AppNow.Kind.Live
            val i = openIntent ?: context.packageManager.getLaunchIntentForPackage(context.packageName)?.also {
                it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (a.id.isNotBlank()) it.putExtra(Links.EXTRA_OPEN_ID, a.id)
            }
            val open = i?.let { PendingIntent.getActivity(context, 20, it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS) }
            return NowShare.Buttons(
                play = button(context, ACTION_TOGGLE, 21),
                back = if (live) button(context, ACTION_BACK, 22) else null,
                forward = if (live) button(context, ACTION_FORWARD, 23) else null,
                next = if (live && a.hasNext) button(context, ACTION_NEXT, 25) else null,
                highlight = if (live && a.canHighlight) button(context, ACTION_HIGHLIGHT, 24) else null,
                open = open,
            )
        }

        /** Opens [a]'s app at its item (this app with nothing to show) when the host has no buttons from it. */
        private fun openApp(context: Context, a: AppNow?): PendingIntent? {
            val pkg = a?.app?.pkg ?: context.packageName
            val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (a != null && a.kind == AppNow.Kind.Last && a.id.isNotBlank()) i.putExtra(Links.EXTRA_OPEN_ID, a.id)
            return PendingIntent.getActivity(context, 30 + NowPick.rank(a?.app ?: Brand.app), i, FLAGS)
        }

        /** Each app's coloured dot. */
        internal fun dotOf(app: ObsiApp?): Int = when (app) {
            ObsiApp.Tube -> R.drawable.obsi_now_dot_tube
            ObsiApp.Read -> R.drawable.obsi_now_dot_read
            ObsiApp.Learn -> R.drawable.obsi_now_dot_learn
            else -> R.drawable.obsi_now_dot_none
        }

        private enum class Size { Small, Row, Full }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val nowMs = System.currentTimeMillis()
            val entries = NowShare.nowEntries(context)
            val picked = NowPick.pick(entries.map { it.now }, nowMs)
            val e = picked?.let { p -> entries.firstOrNull { it.now === p } }
            // Words without buttons: the host was closed since that app sent them. Ask it again.
            if (e != null && e.buttons == null) NowShare.askSoon(context, e.now.app)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android picks the biggest layout that fits the widget's size, and swaps it on resize.
                val v = RemoteViews(
                    mapOf(
                        SizeF(100f, 40f) to views(context, e, nowMs, Size.Small),
                        SizeF(240f, 40f) to views(context, e, nowMs, Size.Row),
                        // A 4x2 cell is about 110dp tall on most launchers: the full card must fit it.
                        SizeF(200f, NowText.FULL_HEIGHT_DP.toFloat()) to views(context, e, nowMs, Size.Full),
                    ),
                )
                runCatching { manager.updateAppWidget(ids, v) }
            } else for (id in ids) {
                val o = manager.getAppWidgetOptions(id)
                val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                val size = when (NowText.size(w, h)) { 0 -> Size.Small; 1 -> Size.Row; else -> Size.Full }
                runCatching { manager.updateAppWidget(id, views(context, e, nowMs, size)) }
            }
        }

        private fun views(context: Context, e: NowShare.NowEntry?, nowMs: Long, size: Size): RemoteViews {
            val full = size == Size.Full
            val v = RemoteViews(context.packageName, if (full) R.layout.obsi_player_widget else R.layout.obsi_player_widget_small)
            val a = e?.now?.let { NowPick.shown(it, nowMs) }
            val k = e?.buttons
            val open = k?.open ?: openApp(context, a)
            val live = a?.kind == AppNow.Kind.Live

            v.setTextViewText(R.id.obsi_player_title, NowText.title(a))
            v.setTextViewText(R.id.obsi_player_source, NowText.source(a))
            v.setImageViewResource(R.id.obsi_player_dot, dotOf(a?.app))
            // The dot is bright while it plays.
            v.setInt(R.id.obsi_player_dot, "setImageAlpha", if (a?.playing == true) 255 else 110)
            open?.let { v.setOnClickPendingIntent(R.id.obsi_player_title_box, it); v.setOnClickPendingIntent(android.R.id.background, it) }

            v.setImageViewResource(R.id.obsi_player_play, if (a?.playing == true) androidx.media3.session.R.drawable.media3_icon_pause else androidx.media3.session.R.drawable.media3_icon_play)
            v.setContentDescription(R.id.obsi_player_play, NowText.playLabel(a))
            // Nothing to play, or no buttons yet: Play opens the app, like the rest of the widget.
            (k?.play ?: open)?.let { v.setOnClickPendingIntent(R.id.obsi_player_play, it) }

            // Back and Forward need something in the player, and one that can jump (a movie on a TV the phone
            // cannot reach cannot). Shown only on a live one; dimmed when it cannot jump.
            val skip = live && a?.canSkip == true && k?.back != null
            val showSkip = live && size != Size.Small
            val sentence = a?.sentence == true
            for ((id, pi) in listOf(R.id.obsi_player_back to k?.back, R.id.obsi_player_forward to k?.forward)) {
                v.setViewVisibility(id, if (showSkip) View.VISIBLE else View.GONE)
                if (!showSkip) continue
                v.setInt(id, "setImageAlpha", if (skip) 255 else 90)
                (if (skip) pi else open)?.let { v.setOnClickPendingIntent(id, it) }
            }
            val step = if (sentence) WidgetStep.SENTENCE else WidgetStep.TEN_SECONDS
            v.setImageViewResource(R.id.obsi_player_back, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_back else androidx.media3.session.R.drawable.media3_icon_skip_back_10)
            v.setImageViewResource(R.id.obsi_player_forward, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_forward else androidx.media3.session.R.drawable.media3_icon_skip_forward_10)
            v.setContentDescription(R.id.obsi_player_back, PlayerWidgetText.backLabel(step))
            v.setContentDescription(R.id.obsi_player_forward, PlayerWidgetText.forwardLabel(step))
            if (!full) return v

            val clockNow = SystemClock.elapsedRealtime()
            val pos = a?.let { NowPick.positionAt(it, clockNow) } ?: 0.0
            val bar = NowText.progress(a, pos)
            v.setViewVisibility(R.id.obsi_player_progress, if (bar < 0) View.INVISIBLE else View.VISIBLE)
            if (bar >= 0) v.setProgressBar(R.id.obsi_player_progress, PlayerWidgetText.MAX, bar, false)
            // Playing: a clock ticks the time on the home screen with no redraw. Otherwise the time is plain text:
            // a stopped clock shown again later would count from when it was set.
            val format = NowText.clockFormat(a)
            if (format != null) {
                v.setViewVisibility(R.id.obsi_player_time, View.GONE)
                v.setViewVisibility(R.id.obsi_player_clock, View.VISIBLE)
                v.setChronometer(R.id.obsi_player_clock, clockNow - (pos * 1000).toLong(), format, true)
            } else {
                v.setViewVisibility(R.id.obsi_player_clock, View.GONE)
                val time = NowText.timeLine(a, pos)
                v.setTextViewText(R.id.obsi_player_time, time)
                v.setViewVisibility(R.id.obsi_player_time, if (time.isEmpty()) View.GONE else View.VISIBLE)
            }

            val showHighlight = live && a?.canHighlight == true
            v.setViewVisibility(R.id.obsi_player_highlight, if (showHighlight) View.VISIBLE else View.GONE)
            if (showHighlight) (k?.highlight ?: open)?.let { v.setOnClickPendingIntent(R.id.obsi_player_highlight, it) }
            // Next shows only when something waits in the queue or course.
            val next = live && a?.hasNext == true && k?.next != null
            v.setViewVisibility(R.id.obsi_player_next, if (next) View.VISIBLE else View.GONE)
            if (next) k?.next?.let { v.setOnClickPendingIntent(R.id.obsi_player_next, it) }
            // Nothing in the player: no buttons, and the rest sits in the middle of the card (the root centres it).
            v.setViewVisibility(R.id.obsi_player_buttons, if (live) View.VISIBLE else View.GONE)
            return v
        }
    }
}

/**
 * The "Now playing" buttons, in each player app, always on (the widget itself may be off in this app, see
 * [NowShare.settle]). The widget's buttons are PendingIntents to this receiver made by the app that plays, so a
 * tap runs in that app and works with it closed: Android starts the app, the button acts on its [WidgetPlayer],
 * and the player's own media service comes up as it plays (a widget tap lets an app start a foreground service).
 */
class PlayerButtons : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in PlayerWidget.ACTIONS) return
        act(context, action, goAsync())
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** Acts on this app's player, then tells the widget. [done] is held until then. */
        internal fun act(context: Context, action: String, done: BroadcastReceiver.PendingResult) {
            val app = context.applicationContext
            val p = PlayerWidget.playerOf(app)
            if (p == null) { done.finish(); return }
            PlayerWidget.watch(app)
            scope.launch {
                try {
                    when (action) {
                        PlayerWidget.ACTION_TOGGLE -> {
                            val wasIdle = !p.now().loaded
                            p.toggle(app)
                            // Starting from nothing takes a few seconds to load. Hold the tap open until it plays, or
                            // Android freezes the closed app as soon as this returns and the load never ends.
                            if (wasIdle) withTimeoutOrNull(8_000L) {
                                while (true) {
                                    val n = p.now()
                                    if (n.playing || n.error != null) break
                                    delay(200)
                                }
                            }
                        }
                        PlayerWidget.ACTION_BACK -> p.back()
                        PlayerWidget.ACTION_FORWARD -> p.forward()
                        PlayerWidget.ACTION_NEXT -> p.next()
                        PlayerWidget.ACTION_HIGHLIGHT -> p.highlight(app)
                    }
                    // Back and Forward move the time without play or pause changing, so the widget is told now.
                    // Held, so a closed app is not frozen before it is told.
                    withTimeoutOrNull(1_500L) { NowShare.sendNowAndWait(app) }
                } finally { done.finish() }
            }
        }
    }
}
