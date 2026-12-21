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
import app.obsi.core.time.TimeClient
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
 * ([NowShare.publishNow]). Four sizes: one row with Play (2x1), one row with Play and Forward (4x1), the card
 * with the cover, Highlight, Back, a wide Play and Forward (a short 4x2), and the tall card with the time and a
 * bar below too. The look is a Material 3 media card: the phone's own colours and font, the cover each app
 * sends ([NowArt]), a big Play pill with its word, round buttons.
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
                    // Auto track in ObsiTime hears play, pause and a new item from here. Never from the ticks below.
                    runCatching { p.seen() }.getOrNull()?.let { s -> TimeClient.seen(app, s) }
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

        /** Each app's cover when it has no picture: its colour, under a letter. */
        private fun artBgOf(app: ObsiApp?): Int = when (app) {
            ObsiApp.Tube -> R.drawable.obsi_now_art_tube
            ObsiApp.Read -> R.drawable.obsi_now_art_read
            ObsiApp.Learn -> R.drawable.obsi_now_art_learn
            else -> R.drawable.obsi_now_art_none
        }

        /** One row with Play (2x1); one row with Play and Forward (4x1); the card (short 4x2); the tall card. */
        private enum class Size { Small, Row, Card, Tall }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val nowMs = System.currentTimeMillis()
            val entries = NowShare.nowEntries(context)
            val picked = NowPick.pick(entries.map { it.now }, nowMs)
            val e = picked?.let { p -> entries.firstOrNull { it.now === p } }
            // Words without buttons: the host was closed since that app sent them. Ask it again.
            if (e != null && e.buttons == null) NowShare.askSoon(context, e.now.app)
            // One picture for every size: the widget sends it once for all of them.
            val art = e?.let { runCatching { NowArt.bitmap(context, it.now.app, it.now.artKey) }.getOrNull() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android picks, of the layouts that fit, the one whose size is closest to the widget's, and swaps it
                // on resize. Closest is not biggest: a 300x110 widget is closer to the one-row size (240x40) than to
                // a 200x100 card. So each card size is listed at the row's width too, and the one that fits in both
                // directions is always the closest.
                val card = NowText.FULL_HEIGHT_DP.toFloat()
                val tall = NowText.TALL_HEIGHT_DP.toFloat()
                val narrow = NowText.FULL_WIDTH_DP.toFloat()
                val wide = NowText.ROW_WIDTH_DP.toFloat()
                val v = RemoteViews(
                    mapOf(
                        SizeF(100f, 40f) to views(context, e, art, nowMs, Size.Small),
                        SizeF(wide, 40f) to views(context, e, art, nowMs, Size.Row),
                        // A 4x2 cell is about 110dp tall on some launchers: the card without the time row fits it.
                        SizeF(narrow, card) to views(context, e, art, nowMs, Size.Card),
                        SizeF(wide, card) to views(context, e, art, nowMs, Size.Card),
                        SizeF(narrow, tall) to views(context, e, art, nowMs, Size.Tall),
                        SizeF(wide, tall) to views(context, e, art, nowMs, Size.Tall),
                    ),
                )
                runCatching { manager.updateAppWidget(ids, v) }
            } else for (id in ids) {
                val o = manager.getAppWidgetOptions(id)
                val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                val size = when (NowText.size(w, h)) { 0 -> Size.Small; 1 -> Size.Row; 2 -> Size.Card; else -> Size.Tall }
                runCatching { manager.updateAppWidget(id, views(context, e, art, nowMs, size)) }
            }
        }

        private fun views(context: Context, e: NowShare.NowEntry?, art: android.graphics.Bitmap?, nowMs: Long, size: Size): RemoteViews {
            // The card sizes have the Play pill (an icon and a word in a row); the one-row sizes a round Play icon.
            val card = size == Size.Card || size == Size.Tall
            val layout = when (size) {
                Size.Tall -> R.layout.obsi_player_widget
                Size.Card -> R.layout.obsi_player_widget_mid
                else -> R.layout.obsi_player_widget_small
            }
            val v = RemoteViews(context.packageName, layout)
            val a = e?.now?.let { NowPick.shown(it, nowMs) }
            val k = e?.buttons
            val open = k?.open ?: openApp(context, a)
            val live = a?.kind == AppNow.Kind.Live

            v.setTextViewText(R.id.obsi_player_title, NowText.title(a))
            v.setTextViewText(R.id.obsi_player_source, NowText.source(a))
            open?.let { v.setOnClickPendingIntent(R.id.obsi_player_title_box, it); v.setOnClickPendingIntent(android.R.id.background, it) }

            // The cover: the picture the app sent, or its colour with a letter.
            if (art != null) {
                v.setImageViewBitmap(R.id.obsi_player_art, art)
                v.setViewVisibility(R.id.obsi_player_art, View.VISIBLE)
                v.setViewVisibility(R.id.obsi_player_letter, View.INVISIBLE)
            } else {
                v.setViewVisibility(R.id.obsi_player_art, View.GONE)
                v.setViewVisibility(R.id.obsi_player_letter, View.VISIBLE)
                v.setTextViewText(R.id.obsi_player_letter, NowText.artLetter(a))
                v.setInt(R.id.obsi_player_letter, "setBackgroundResource", artBgOf(a?.app))
            }
            open?.let { v.setOnClickPendingIntent(R.id.obsi_player_cover, it) }

            val playIcon = if (a?.playing == true) androidx.media3.session.R.drawable.media3_icon_pause else androidx.media3.session.R.drawable.media3_icon_play
            if (card) {
                v.setImageViewResource(R.id.obsi_player_play_icon, playIcon)
                v.setTextViewText(R.id.obsi_player_play_text, NowText.playLabel(a))
            } else {
                v.setImageViewResource(R.id.obsi_player_play, playIcon)
            }
            v.setContentDescription(R.id.obsi_player_play, NowText.playLabel(a))
            // Nothing to play, or no buttons yet: Play opens the app, like the rest of the widget.
            (k?.play ?: open)?.let { v.setOnClickPendingIntent(R.id.obsi_player_play, it) }

            // Back and Forward need something in the player, and one that can jump (a movie on a TV the phone
            // cannot reach cannot). Shown only on a live one; dimmed when it cannot jump. The one-row sizes have
            // no Back: Forward only, on the wider one.
            val skip = live && a?.canSkip == true && k?.back != null
            val sentence = a?.sentence == true
            val shows = mapOf(R.id.obsi_player_back to (live && card), R.id.obsi_player_forward to (live && size != Size.Small))
            for ((id, pi) in listOf(R.id.obsi_player_back to k?.back, R.id.obsi_player_forward to k?.forward)) {
                val show = shows[id] == true
                v.setViewVisibility(id, if (show) View.VISIBLE else View.GONE)
                if (!show) continue
                v.setInt(id, "setImageAlpha", if (skip) 255 else 90)
                (if (skip) pi else open)?.let { v.setOnClickPendingIntent(id, it) }
            }
            val step = if (sentence) WidgetStep.SENTENCE else WidgetStep.TEN_SECONDS
            v.setImageViewResource(R.id.obsi_player_back, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_back else androidx.media3.session.R.drawable.media3_icon_skip_back_10)
            v.setImageViewResource(R.id.obsi_player_forward, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_forward else androidx.media3.session.R.drawable.media3_icon_skip_forward_10)
            v.setContentDescription(R.id.obsi_player_back, PlayerWidgetText.backLabel(step))
            v.setContentDescription(R.id.obsi_player_forward, PlayerWidgetText.forwardLabel(step))
            if (!card) return v

            // Highlight sits where the reference card has its heart; gone when this item cannot be highlighted,
            // and the title takes the room.
            val showHighlight = live && a?.canHighlight == true
            v.setViewVisibility(R.id.obsi_player_highlight, if (showHighlight) View.VISIBLE else View.GONE)
            if (showHighlight) (k?.highlight ?: open)?.let { v.setOnClickPendingIntent(R.id.obsi_player_highlight, it) }
            // Next shows only when something waits in the queue or course: at the end of the time row on the tall
            // card, after Forward on the short one.
            val next = live && a?.hasNext == true && k?.next != null
            v.setViewVisibility(R.id.obsi_player_next, if (next) View.VISIBLE else View.GONE)
            if (next) k?.next?.let { v.setOnClickPendingIntent(R.id.obsi_player_next, it) }
            if (size != Size.Tall) return v

            val clockNow = SystemClock.elapsedRealtime()
            val pos = a?.let { NowPick.positionAt(it, clockNow) } ?: 0.0
            val bar = NowText.progress(a, pos)
            v.setViewVisibility(R.id.obsi_player_progress, if (bar < 0) View.INVISIBLE else View.VISIBLE)
            if (bar >= 0) v.setProgressBar(R.id.obsi_player_progress, PlayerWidgetText.MAX, bar, false)
            // Playing: a clock ticks the time on the home screen with no redraw. Otherwise the time is plain text:
            // a stopped clock shown again later would count from when it was set.
            val format = NowText.clockFormat(a)
            val start = if (format != null) "" else NowText.startTime(a, pos)
            if (format != null) {
                v.setViewVisibility(R.id.obsi_player_time, View.GONE)
                v.setViewVisibility(R.id.obsi_player_clock, View.VISIBLE)
                v.setChronometer(R.id.obsi_player_clock, clockNow - (pos * 1000).toLong(), format, true)
            } else {
                v.setViewVisibility(R.id.obsi_player_clock, View.GONE)
                v.setChronometer(R.id.obsi_player_clock, clockNow, null, false)
                v.setTextViewText(R.id.obsi_player_time, start)
                v.setViewVisibility(R.id.obsi_player_time, if (start.isEmpty()) View.GONE else View.VISIBLE)
            }
            val end = NowText.endTime(a)
            v.setTextViewText(R.id.obsi_player_length, end)
            v.setViewVisibility(R.id.obsi_player_length, if (end.isEmpty()) View.GONE else View.VISIBLE)
            // Nothing to show in it: no time row, and the rest sits in the middle of the card (the root centres it).
            val anyTime = format != null || start.isNotEmpty() || bar >= 0 || end.isNotEmpty() || next
            v.setViewVisibility(R.id.obsi_player_time_row, if (anyTime) View.VISIBLE else View.GONE)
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
