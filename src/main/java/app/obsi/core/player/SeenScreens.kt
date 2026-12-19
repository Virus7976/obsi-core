package app.obsi.core.player

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Counts the app's screens on show, leaving out the lock screen player. The lock screen is not "the app open":
 * counted as open, it turned the video back on and ran the fast clock while the phone sat locked.
 */
class SeenCount {
    private var open = 0

    /** True while at least one screen that counts is on show. */
    val seen: Boolean get() = open > 0

    /** A screen came on show. Returns [seen] after it. */
    fun started(counts: Boolean): Boolean {
        if (counts) open++
        return seen
    }

    /** A screen went away. Returns [seen] after it. Never goes below none. */
    fun stopped(counts: Boolean): Boolean {
        if (counts && open > 0) open--
        return seen
    }
}

object SeenScreens {
    /** How long the last screen must be gone before the app counts as closed, so turning the phone is not a close. */
    private const val GRACE_MS = 700L

    /**
     * Calls [onSeen] with true when a screen of the app (not the lock screen) comes on show, and false a moment
     * after the last one goes away. Call once, from the Application's onCreate.
     */
    fun watch(app: Application, onSeen: (Boolean) -> Unit) {
        val count = SeenCount()
        val main = Handler(Looper.getMainLooper())
        var told: Boolean? = null
        val gone = Runnable { if (!count.seen && told != false) { told = false; onSeen(false) } }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private fun counts(a: Activity) = a !is LockScreenActivity
            override fun onActivityStarted(activity: Activity) {
                if (!count.started(counts(activity))) return
                main.removeCallbacks(gone)
                if (told != true) { told = true; onSeen(true) }
            }
            override fun onActivityStopped(activity: Activity) {
                if (!count.stopped(counts(activity))) {
                    main.removeCallbacks(gone)
                    main.postDelayed(gone, GRACE_MS)
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
