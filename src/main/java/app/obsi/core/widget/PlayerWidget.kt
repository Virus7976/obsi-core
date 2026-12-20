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
import app.obsi.core.player.PlayerApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The "Now playing" home-screen widget: title, where it is from, progress and time, and Back,
 * Play or Pause, Forward and Highlight. Tap the title to open the app at what plays. Small (2x1) shows
 * Play and the title only.
 *
 * The buttons are broadcasts to this receiver, so they work with the app closed: Android starts the app,
 * the button acts on the [WidgetPlayer] in it, and the player's own media service comes up as it plays
 * (a widget tap lets an app start a foreground service). No AI.
 *
 * Declare it in each app that plays something; the app's Application is a [WidgetPlayerApp], or a [PlayerApp].
 */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        watch(context)
        draw(context, manager, ids)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        draw(context, manager, intArrayOf(id))
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in ACTIONS) { super.onReceive(context, intent); return }
        val p = playerOf(context) ?: return
        watch(context)
        when (action) {
            ACTION_TOGGLE -> {
                val wasIdle = !p.now().loaded
                p.toggle(context)
                // Starting from nothing takes a few seconds to load. Hold the tap open until it plays, or
                // Android freezes the closed app as soon as this returns and the load never ends.
                if (wasIdle) {
                    val done = goAsync()
                    scope.launch {
                        try {
                            kotlinx.coroutines.withTimeoutOrNull(9_000L) {
                                while (true) {
                                    val n = p.now()
                                    if (n.playing || n.error != null) break
                                    kotlinx.coroutines.delay(200)
                                }
                            }
                        } finally { refresh(context); done.finish() }
                    }
                }
            }
            ACTION_BACK -> p.back()
            ACTION_FORWARD -> p.forward()
            ACTION_NEXT -> p.next()
            ACTION_HIGHLIGHT -> p.highlight(context)
        }
        // Back and Forward move the time without changing play or pause, so draw now.
        refresh(context)
    }

    companion object {
        private const val PREFIX = "app.obsi.core.widget.player."
        const val ACTION_TOGGLE = PREFIX + "TOGGLE"
        const val ACTION_BACK = PREFIX + "BACK"
        const val ACTION_FORWARD = PREFIX + "FORWARD"
        const val ACTION_NEXT = PREFIX + "NEXT"
        const val ACTION_HIGHLIGHT = PREFIX + "HIGHLIGHT"
        private val ACTIONS = setOf(ACTION_TOGGLE, ACTION_BACK, ACTION_FORWARD, ACTION_NEXT, ACTION_HIGHLIGHT)

        /** While playing, progress and time are drawn again this often. Paused, nothing runs. */
        const val TICK_MS = 5_000L

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var watching: Job? = null

        /** True while the screen is on. No one sees a widget with the screen off, so it stops ticking then. */
        private val screenOn = kotlinx.coroutines.flow.MutableStateFlow(true)
        private var screenWatch: android.content.BroadcastReceiver? = null

        /** Follows the screen going on and off. Drawn again the moment it comes on, so the time is right. */
        private fun watchScreen(app: Context) {
            if (screenWatch != null) return
            screenOn.value = runCatching { app.getSystemService(android.os.PowerManager::class.java)?.isInteractive }.getOrNull() ?: true
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.action) {
                        Intent.ACTION_SCREEN_OFF -> screenOn.value = false
                        Intent.ACTION_SCREEN_ON -> { screenOn.value = true; refresh(app) }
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

        /** Draws every widget again. Cheap when there are none. Call it on the main thread. */
        fun refresh(context: Context) {
            val ids = ids(context)
            if (ids.isNotEmpty()) draw(context, AppWidgetManager.getInstance(context), ids)
        }

        /**
         * Keeps the widgets in step with the player for as long as the app runs: drawn again on play,
         * pause and a new title, and every [TICK_MS] while playing. Safe to call many times. The player
         * services call it when they start, and so does every widget tap.
         */
        fun watch(context: Context) {
            if (watching?.isActive == true) return
            val app = context.applicationContext
            val p = playerOf(app) ?: return
            watchScreen(app)
            watching = scope.launch {
                p.changes().collectLatest {
                    // No widget: nothing to draw and no ticking.
                    if (ids(app).isEmpty()) return@collectLatest
                    refresh(app)
                    while (p.now().playing) {
                        delay(TICK_MS)
                        if (ids(app).isEmpty()) break
                        // Screen off: wait for it to come on (that draws) instead of drawing for no one.
                        if (!screenOn.value) { screenOn.first { it }; continue }
                        refresh(app)
                    }
                }
            }
        }

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun button(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(context, code, Intent(context, PlayerWidget::class.java).setAction(action), FLAGS)

        private fun open(context: Context, p: WidgetPlayer?): PendingIntent? {
            val i = p?.openIntent(context)
                ?: context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                ?: return null
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntent.getActivity(context, 20, i, FLAGS)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val p = playerOf(context)
            val n = p?.let { runCatching { it.now() }.getOrNull() } ?: NowPlaying()
            val small = views(context, p, n, small = true)
            val big = views(context, p, n, small = false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Android picks the biggest layout that fits the widget's size, and swaps it on resize.
                val v = RemoteViews(mapOf(SizeF(100f, 40f) to small, SizeF(200f, 96f) to big))
                runCatching { manager.updateAppWidget(ids, v) }
            } else for (id in ids) {
                val o = manager.getAppWidgetOptions(id)
                val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                runCatching { manager.updateAppWidget(id, if (PlayerWidgetText.small(w, h)) small else big) }
            }
        }

        private fun views(context: Context, p: WidgetPlayer?, n: NowPlaying, small: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, if (small) R.layout.obsi_player_widget_small else R.layout.obsi_player_widget)
            val open = open(context, p)
            v.setTextViewText(R.id.obsi_player_title, PlayerWidgetText.title(n))
            v.setTextViewText(R.id.obsi_player_source, PlayerWidgetText.source(n))
            open?.let { v.setOnClickPendingIntent(R.id.obsi_player_title_box, it); v.setOnClickPendingIntent(R.id.obsi_player_root, it) }

            val play = PlayerWidgetText.playLabel(n)
            v.setImageViewResource(R.id.obsi_player_play, if (n.playing) androidx.media3.session.R.drawable.media3_icon_pause else androidx.media3.session.R.drawable.media3_icon_play)
            v.setContentDescription(R.id.obsi_player_play, if (n.empty) PlayerWidgetText.PICK else play)
            // Nothing to play: Play opens the app, like the rest of the widget.
            val playIntent = if (n.empty || p == null) open else button(context, ACTION_TOGGLE, 21)
            playIntent?.let { v.setOnClickPendingIntent(R.id.obsi_player_play, it) }
            if (small) { WidgetLook.paint(context, v, LOOK_SMALL); return v }

            val step = p?.step ?: WidgetStep.TEN_SECONDS
            val time = PlayerWidgetText.timeLine(n)
            v.setTextViewText(R.id.obsi_player_time, time)
            v.setViewVisibility(R.id.obsi_player_time, if (time.isEmpty()) View.GONE else View.VISIBLE)
            v.setProgressBar(R.id.obsi_player_progress, PlayerWidgetText.MAX, PlayerWidgetText.progress(n), false)
            v.setViewVisibility(R.id.obsi_player_progress, if (n.empty) View.INVISIBLE else View.VISIBLE)

            val sentence = step == WidgetStep.SENTENCE
            v.setImageViewResource(R.id.obsi_player_back, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_back else androidx.media3.session.R.drawable.media3_icon_skip_back_10)
            v.setImageViewResource(R.id.obsi_player_forward, if (sentence) androidx.media3.session.R.drawable.media3_icon_skip_forward else androidx.media3.session.R.drawable.media3_icon_skip_forward_10)
            v.setContentDescription(R.id.obsi_player_back, PlayerWidgetText.backLabel(step))
            v.setContentDescription(R.id.obsi_player_forward, PlayerWidgetText.forwardLabel(step))
            v.setContentDescription(R.id.obsi_player_highlight, "Highlight")

            // Back, Forward and Highlight need something in the player. Back and Forward also need a player
            // that can jump: a movie on a TV the phone cannot reach cannot.
            val live = n.loaded && p != null
            val skip = live && n.canSkip
            v.setInt(R.id.obsi_player_highlight, "setImageAlpha", if (live) 255 else 90)
            for (id in intArrayOf(R.id.obsi_player_back, R.id.obsi_player_forward)) v.setInt(id, "setImageAlpha", if (skip) 255 else 90)
            if (live) v.setOnClickPendingIntent(R.id.obsi_player_highlight, button(context, ACTION_HIGHLIGHT, 24))
            else open?.let { v.setOnClickPendingIntent(R.id.obsi_player_highlight, it) }
            if (skip) {
                v.setOnClickPendingIntent(R.id.obsi_player_back, button(context, ACTION_BACK, 22))
                v.setOnClickPendingIntent(R.id.obsi_player_forward, button(context, ACTION_FORWARD, 23))
            } else open?.let { o ->
                for (id in intArrayOf(R.id.obsi_player_back, R.id.obsi_player_forward)) v.setOnClickPendingIntent(id, o)
            }
            v.setViewVisibility(R.id.obsi_player_highlight, if (p?.canHighlight == true) View.VISIBLE else View.GONE)
            // Next shows only when something waits in the queue or course.
            val next = live && n.hasNext
            v.setViewVisibility(R.id.obsi_player_next, if (next) View.VISIBLE else View.GONE)
            if (next) v.setOnClickPendingIntent(R.id.obsi_player_next, button(context, ACTION_NEXT, 25))
            WidgetLook.paint(context, v, LOOK_BIG)
            return v
        }

        /** Which view wears which part of the app's theme. */
        private val LOOK_SMALL = listOf(
            R.id.obsi_player_root to WidgetLook.Part.Surface,
            R.id.obsi_player_play to WidgetLook.Part.PillIcon,
            R.id.obsi_player_title to WidgetLook.Part.Text,
            R.id.obsi_player_source to WidgetLook.Part.Muted,
        )
        private val LOOK_BIG = LOOK_SMALL + listOf(
            R.id.obsi_player_progress to WidgetLook.Part.Bar,
            R.id.obsi_player_time to WidgetLook.Part.Muted,
            R.id.obsi_player_back to WidgetLook.Part.Icon,
            R.id.obsi_player_forward to WidgetLook.Part.Icon,
            R.id.obsi_player_next to WidgetLook.Part.Icon,
            R.id.obsi_player_highlight to WidgetLook.Part.Icon,
        )
    }
}
