package app.obsi.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Work that runs when the app comes to the front, at most once per gap, and never in the background.
 *
 * It takes the place of loops that woke every hour for as long as the process lived (with the screen off,
 * while music played, after the app was left). Background work that nobody is waiting for is the battery
 * cost people notice; doing it when the app is opened costs nothing extra, because the phone is awake then.
 * A process started by a widget or the player, with no screen of the app shown, runs none of it.
 */
object WhenOpened {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(c: Context) = c.getSharedPreferences("obsi-when-opened", Context.MODE_PRIVATE)

    /** True when work last run at [last] may run again at [now]. Pure, for the tests. A clock set back counts as due. */
    fun due(last: Long, now: Long, gapMs: Long): Boolean = last <= 0L || now < last || now - last >= gapMs

    /**
     * Runs [block] each time the app comes to the front, when it last ran [gapMs] or more ago (counted across
     * restarts). Call once, from the app's start; safe from any thread.
     */
    fun every(context: Context, key: String, gapMs: Long, block: suspend () -> Unit) {
        val app = context.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    val p = prefs(app)
                    val now = System.currentTimeMillis()
                    if (!due(p.getLong(key, 0L), now, gapMs)) return
                    p.edit().putLong(key, now).apply()
                    scope.launch { runCatching { block() } }
                }
            })
        }
    }

    /** Runs [block] once, off the main thread, the first time the app comes to the front. */
    fun once(block: suspend () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    life.removeObserver(this)
                    scope.launch { runCatching { block() } }
                }
            })
        }
    }
}
