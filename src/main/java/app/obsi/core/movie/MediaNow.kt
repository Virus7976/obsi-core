package app.obsi.core.movie

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What another app on this phone is playing, and where it is: the title and place it gives the lock
 * screen and Bluetooth controls. A movie cast from the phone (Web Video Caster, Netflix) shows here
 * too. Reading it needs Notification access for this app; no notification is ever read.
 */
object MediaNow {
    data class Playing(val pkg: String, val appName: String, val title: String, val posSec: Double, val durationSec: Double, val playing: Boolean) {
        /** False for a player that tells no place (many sites and casting apps): it only says playing or paused. */
        val givesPlace: Boolean get() = durationSec > 0 || posSec > 0.5
    }

    /** Apps that play movies and shows, until you pick your own. Anything else counts only when what it plays is long. */
    val videoApps = setOf(
        "com.instantbits.cast.webvideo", "com.instantbits.cast.webvideo.pro", "com.netflix.mediaclient", "com.disney.disneyplus",
        "com.amazon.avod.thirdpartyclient", "com.plexapp.android", "org.videolan.vlc", "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro", "com.wbd.stream", "com.hbo.hbonow", "com.apple.atve.androidtv.appletv", "com.apple.atve.android.appletv",
        "com.google.android.videos", "com.crunchyroll.crunchyroid", "com.hulu.plus", "com.peacocktv.peacockandroid",
        "com.cbs.app", "tv.pluto.android", "com.tubitv", "org.jellyfin.mobile", "com.emby.mobile", "is.xyz.mpv",
        "com.brouken.player", "com.kodi", "org.xbmc.kodi", "com.stremio.one", "com.localcast.app", "com.koushikdutta.cast",
    )
    private val musicApps = setOf(
        "com.spotify.music", "com.google.android.apps.youtube.music", "com.amazon.mp3", "com.apple.android.music",
        "deezer.android.app", "com.soundcloud.android", "com.pandora.android", "com.audible.application",
        "au.com.shiftyjelly.pocketcasts", "com.bambuna.podcastaddict",
    )
    private const val LONG_SEC = 40 * 60

    fun accessGranted(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        return flat.split(':').any { ComponentName.unflattenFromString(it)?.packageName == context.packageName }
    }

    /** Opens the phone's page where you allow Notification access for this app. */
    fun openAccessSettings(context: Context) {
        val cn = ComponentName(context, MediaWatch::class.java)
        val detail = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn.flattenToString()) else null
        val all = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        for (i in listOfNotNull(detail, all)) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return
        }
    }

    private fun controllers(context: Context): List<MediaController> {
        if (!accessGranted(context)) return emptyList()
        val msm = context.getSystemService(MediaSessionManager::class.java) ?: return emptyList()
        return runCatching { msm.getActiveSessions(ComponentName(context, MediaWatch::class.java)) }.getOrDefault(emptyList())
            .filter { it.packageName != context.packageName }
    }

    private fun appName(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    internal fun read(context: Context, c: MediaController): Playing {
        val st = c.playbackState
        val md = c.metadata
        val playing = st?.state == PlaybackState.STATE_PLAYING
        val pos = if (st == null) 0.0 else placeAt(st.position, st.lastPositionUpdateTime, st.playbackSpeed, playing, SystemClock.elapsedRealtime())
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val dur = (md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000.0
        return Playing(c.packageName, appName(context, c.packageName), title, pos, dur, playing)
    }

    /**
     * Where a player is at [nowElapsed] (the phone's elapsed clock), in seconds: the place it last told,
     * [posMs] at [updatedAt], moved on by the time since at its [speed] while it plays. Paused, or with no
     * time told, it is where it said.
     */
    fun placeAt(posMs: Long, updatedAt: Long, speed: Float, playing: Boolean, nowElapsed: Long): Double {
        val base = posMs.coerceAtLeast(0L) / 1000.0
        if (!playing || updatedAt <= 0 || nowElapsed < updatedAt) return base
        return base + (nowElapsed - updatedAt) / 1000.0 * (speed.takeIf { it > 0f } ?: 1f)
    }

    /**
     * Another app playing now: what a movie on a TV is cast from, or the site it plays in. Only one that
     * plays: a player left paused hours ago is not the movie. Music apps and the Obsi apps are left out.
     */
    fun anyPlayer(context: Context): Playing? = controllers(context).map { read(context, it) }
        .filter { it.playing && it.pkg !in musicApps && !it.pkg.startsWith("app.obsi") && it.pkg != "app.marginalia" }
        .sortedByDescending { it.durationSec }
        .firstOrNull()

    /** A movie-like thing another app is playing now: a video app, or anything long that is not music. */
    fun movie(context: Context): Playing? {
        val s = Movies.store(context).settings.value
        val mine = players(s)
        return controllers(context).map { read(context, it) }
            .filter { it.playing && (it.pkg in mine || (s.anyLong && it.pkg !in musicApps && !it.pkg.startsWith("app.obsi") && (it.durationSec >= LONG_SEC || !it.givesPlace))) }
            .maxByOrNull { (if (it.pkg in mine) 1e9 else 0.0) + it.durationSec }
    }

    /** The apps you picked, or the usual video apps when you picked none. */
    fun players(s: MovieSettings): Set<String> = s.players?.toSet() ?: videoApps

    /** Your apps that open from the home screen, name and package, by name. */
    fun launchable(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching { pm.queryIntentActivities(i, 0) }.getOrDefault(emptyList())
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != context.packageName }
            .distinctBy { it.second }.sortedBy { it.first.lowercase() }
    }

    /** Where [pkg] is now, playing or paused. Null when it has no session or gives no place. */
    fun place(context: Context, pkg: String): Playing? = controllers(context).firstOrNull { it.packageName == pkg }?.let { read(context, it) }

    /**
     * The controls of [pkg]'s player: what the lock screen's buttons drive. For a movie cast to a TV, they
     * drive the cast. Null without Notification access, or when it has no player open.
     */
    fun controller(context: Context, pkg: String): MediaController? =
        if (pkg.isBlank()) null else controllers(context).firstOrNull { it.packageName == pkg }

    /** True while [pkg] still has a session, so its movie has not ended. */
    fun alive(context: Context, pkg: String): Boolean = controllers(context).any { it.packageName == pkg }

    private val _sessions = MutableStateFlow<Set<String>?>(null)
    /**
     * The apps with a player open now, as the watcher last saw them, kept up to date by the phone's own
     * calls: nothing asks again and again. Null while the watcher is not running; ask [alive] then.
     */
    val sessions: StateFlow<Set<String>?> = _sessions
    internal fun sessionsNow(pkgs: Set<String>?) { _sessions.value = pkgs }

    /**
     * Brings the watcher back when it was let go (see [MediaWatch]): a movie starts, or the app opens.
     * Asking while it already runs does nothing.
     */
    fun wake(context: Context) {
        if (!accessGranted(context)) return
        runCatching { NotificationListenerService.requestRebind(ComponentName(context, MediaWatch::class.java)) }
    }

    /** The watcher is needed: a movie is on (its pauses and jumps are followed), or Offer Mark quote is on. */
    fun needed(context: Context): Boolean {
        val st = Movies.store(context)
        return st.active != null || st.settings.value.suggest
    }
}

/**
 * Only here so the phone lets the app see what other apps play (see [MediaNow]). It reads no
 * notifications. It watches for a movie starting, to offer Mark quote, and for one ending. With no movie
 * on and Offer Mark quote off it has nothing to watch for, so it lets the phone unbind it: the app's
 * process can then close instead of staying up all day. [MediaNow.wake] brings it back.
 */
class MediaWatch : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private val watched = HashMap<String, MediaController.Callback>()
    private val controllersOf = HashMap<String, MediaController>()

    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> follow(list.orEmpty()) }

    override fun onListenerConnected() {
        val m = getSystemService(MediaSessionManager::class.java) ?: return
        msm = m
        runCatching {
            m.addOnActiveSessionsChangedListener(sessions, ComponentName(this, MediaWatch::class.java), main)
            follow(m.getActiveSessions(ComponentName(this, MediaWatch::class.java)))
        }
        main.postDelayed(rest, 2_000)
    }

    override fun onListenerDisconnected() = stop()
    override fun onDestroy() { stop(); super.onDestroy() }

    private fun stop() {
        main.removeCallbacks(look)
        main.removeCallbacks(rest)
        MediaNow.sessionsNow(null)
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessions) }
        for ((pkg, cb) in watched) runCatching { controllersOf[pkg]?.unregisterCallback(cb) }
        watched.clear(); controllersOf.clear()
    }

    private fun follow(list: List<MediaController>) {
        val now = list.filter { it.packageName != packageName }
        for (pkg in watched.keys - now.map { it.packageName }.toSet()) {
            runCatching { controllersOf[pkg]?.unregisterCallback(watched.getValue(pkg)) }
            controllersOf.remove(pkg)
        }
        watched.keys.retainAll(now.map { it.packageName }.toSet())
        for (c in now) if (c.packageName !in watched) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = changed()
                override fun onMetadataChanged(metadata: MediaMetadata?) = changed()
                override fun onSessionDestroyed() = changed()
            }
            runCatching { c.registerCallback(cb, main) }
            watched[c.packageName] = cb
            controllersOf[c.packageName] = c
        }
        MediaNow.sessionsNow(now.map { it.packageName }.toSet())
        changed()
    }

    // Many changes come at once (a seek sends several). Look once they settle.
    private val look = Runnable {
        runCatching { MovieMarker.playersChanged(this) }
        main.removeCallbacks(rest)
        main.postDelayed(rest, 2_000)
    }

    // Nothing to watch for: let the phone unbind this, so the app is not kept running for it.
    private val rest = Runnable { if (!runCatching { MediaNow.needed(this) }.getOrDefault(true)) runCatching { requestUnbind() } }
    private fun changed() { main.removeCallbacks(look); main.postDelayed(look, 600) }
}
