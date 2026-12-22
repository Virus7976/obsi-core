package app.obsi.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Work that takes a while, shown while it runs: a notification, and a ring round the reader's ⋮, both with how
 * far it is; the notification and the ⋮ menu also say the step it is on. Nothing long runs out of sight.
 *
 * [WorkNotice] posts the notification; this keeps the same jobs for the app ([app.obsi.core.ui.JobsRing]).
 */
object Jobs {
    enum class State { Running, Done, Failed }

    data class Job(
        val tag: String,
        val title: String,
        val step: String,
        val done: Int = 0,
        val total: Int = 0,
        val state: State = State.Running,
        val at: Long = System.currentTimeMillis(),
    ) {
        val fraction: Float? get() = if (total > 0 && done > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    private val _all = MutableStateFlow<List<Job>>(emptyList())
    /** Jobs running now, and ones that ended a few seconds ago. Newest last. */
    val all: StateFlow<List<Job>> = _all.asStateFlow()

    /** Set when a job the person started needs the notification permission. [app.obsi.core.ui.JobsWatch] asks once. */
    val askPermission = MutableStateFlow(false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** How long a finished job stays in [all]. */
    private const val SHOW_DONE_MS = 8_000L

    /**
     * Starts a job and returns the handle that reports on it. [byYou] is true when the person started it: then it
     * shows as a Live Update on Android 16, since they are waiting on it. [open] is the id of the thing it works on,
     * so a tap on its notification opens that.
     */
    fun start(context: Context, tag: String, title: String, step: String = "Starting…", byYou: Boolean = true, icon: Int = 0, open: String? = null): Tracker {
        val app = context.applicationContext
        if (byYou && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askPermission.value = true
        return Tracker(app, tag, title, icon, open, byYou).also { it.step(step) }
    }

    /** Takes a finished job out of [all] now. */
    fun dismiss(tag: String) = _all.update { list -> list.filterNot { it.tag == tag && it.state != State.Running } }

    // ---- kept in step by WorkNotice, so its older callers show in the app too ----

    internal fun put(tag: String, title: String, step: String, done: Int, total: Int, state: State) {
        val job = Job(tag, title, step, done, total, state)
        _all.update { list ->
            val i = list.indexOfFirst { it.tag == tag }
            if (i < 0) list + job else list.toMutableList().also { it[i] = job.copy(at = if (state == State.Running) list[i].at else job.at) }
        }
        if (state != State.Running) scope.launch {
            delay(SHOW_DONE_MS)
            _all.update { list -> list.filterNot { it.tag == tag && it.state == state && it.step == step } }
        }
    }

    internal fun remove(tag: String) = _all.update { list -> list.filterNot { it.tag == tag } }

    class Tracker internal constructor(
        private val context: Context, val tag: String, val title: String, private val icon: Int,
        private val open: String? = null, private val live: Boolean = false,
    ) {
        /** The step it is on, like "Linking highlights 11 to 20 of 42". [total] 0 shows a bar that only moves. */
        fun step(text: String, done: Int = 0, total: Int = 0) = WorkNotice.progress(context, tag, title, text, done, total, icon, open, live)
        /** It worked: [text] says what it did. */
        fun done(text: String) = WorkNotice.done(context, tag, title, text, open)
        /** It stopped: [text] says why. */
        fun failed(text: String) = WorkNotice.failed(context, tag, title, text)
        /** It was stopped on purpose: nothing to say. */
        fun cancel() = WorkNotice.cancel(context, tag)
    }
}
