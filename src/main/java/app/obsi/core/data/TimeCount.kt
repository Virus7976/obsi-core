package app.obsi.core.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Counts time while something is busy, with no clock or Android in it, so it can be tested. Each busy
 * thing has a key: the reader on screen, read aloud playing. Two busy at once count once, so listening
 * with the reader open is not counted twice. The time goes to the item that started last.
 */
class TimeCounter(private val add: (sec: Int, item: String) -> Unit) {
    private val busy = LinkedHashMap<Any, String>()
    /** When time was last counted, in ms. Only meaningful while something is busy. */
    private var since = 0L

    val isBusy: Boolean @Synchronized get() = busy.isNotEmpty()

    /** [key] is busy from [now] on, with [item] (a title). Calling it again changes the item. */
    @Synchronized fun begin(key: Any, item: String, now: Long) {
        if (busy.isEmpty()) since = now else count(now)
        busy.remove(key)
        busy[key] = item
    }

    /** [key] is no longer busy. When nothing else is, the time up to [now] is counted. */
    @Synchronized fun end(key: Any, now: Long) {
        if (!busy.containsKey(key)) return
        count(now)
        busy.remove(key)
    }

    /** Counts the time so far. Whole seconds only; the rest waits for the next count. */
    @Synchronized fun count(now: Long) {
        if (busy.isEmpty()) return
        val sec = ((now - since) / 1000).toInt()
        if (sec <= 0) return
        since += sec * 1000L
        add(sec, busy.values.last())
    }
}

/**
 * Time spent for Stats, counted once however many things are busy. The reader screen ([app.obsi.core.ui.CountTime])
 * and read aloud both use it, so read aloud counts with the screen off, and not twice with the reader open.
 */
object TimeCount {
    /**
     * How often the time so far is written while something stays busy. Each write is the whole stats file, so
     * not often: a stop writes at once anyway, and a phone that ends the app loses at most this much.
     */
    private const val EVERY_MS = 5 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var counter: TimeCounter? = null
    private var ticker: Job? = null

    private fun counter(context: Context): TimeCounter = counter ?: synchronized(this) {
        counter ?: run {
            val log = Activity.log(context)
            TimeCounter { sec, item -> log.addTime(sec, item) }.also { counter = it }
        }
    }

    /** [key] is busy now, on [item] (a title). Call [end] with the same key when it stops. */
    fun begin(context: Context, key: Any, item: String = "") {
        val c = counter(context)
        c.begin(key, item, System.currentTimeMillis())
        synchronized(this) {
            if (ticker?.isActive == true) return
            ticker = scope.launch {
                while (isActive && c.isBusy) {
                    delay(EVERY_MS)
                    c.count(System.currentTimeMillis())
                }
            }
        }
    }

    /** [key] stopped. Its time so far is counted. */
    fun end(key: Any) {
        counter?.end(key, System.currentTimeMillis())
    }
}
